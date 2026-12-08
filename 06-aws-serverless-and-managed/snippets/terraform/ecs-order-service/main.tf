# Acme Invest - order-service (Spring Boot 3, Java 21) on ECS Fargate behind an ALB.
# Sketch of the service-level resources; VPC, cluster, ALB, Aurora and MSK come from other stacks.

terraform {
  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = ">= 5.0" # check the current major before copying
    }
  }
}

locals {
  name = "acme-${var.stage}-order-service"
  port = 8080
}

data "aws_caller_identity" "current" {}

# ---------------- Logs ----------------
resource "aws_cloudwatch_log_group" "this" {
  name              = "/ecs/${local.name}"
  retention_in_days = 30 # unbounded retention is a silent cost driver
}

# ---------------- IAM: two different roles ----------------
# Execution role = what the ECS AGENT needs to start the task (pull image, write logs, inject secrets).
resource "aws_iam_role" "execution" {
  name               = "${local.name}-execution"
  assume_role_policy = data.aws_iam_policy_document.ecs_tasks_assume.json
}

# Task role = what YOUR CODE can do at runtime (MSK, etc.). Keep the two separate.
resource "aws_iam_role" "task" {
  name               = "${local.name}-task"
  assume_role_policy = data.aws_iam_policy_document.ecs_tasks_assume.json
}

data "aws_iam_policy_document" "ecs_tasks_assume" {
  statement {
    actions = ["sts:AssumeRole"]
    principals {
      type        = "Service"
      identifiers = ["ecs-tasks.amazonaws.com"]
    }
    condition { # confused-deputy guard
      test     = "StringEquals"
      variable = "aws:SourceAccount"
      values   = [data.aws_caller_identity.current.account_id]
    }
  }
}

resource "aws_iam_role_policy_attachment" "execution_managed" {
  role       = aws_iam_role.execution.name
  policy_arn = "arn:aws:iam::aws:policy/service-role/AmazonECSTaskExecutionRolePolicy"
}

resource "aws_iam_role_policy" "execution_secrets" {
  role = aws_iam_role.execution.id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Sid      = "ReadOnlyThisServiceDbSecret"
      Effect   = "Allow"
      Action   = ["secretsmanager:GetSecretValue"]
      Resource = var.db_secret_arn
    }]
  })
}

# MSK with IAM auth: the service may connect, write orders.v1, read executions.v1 with its own consumer group.
resource "aws_iam_role_policy" "task_msk" {
  role = aws_iam_role.task.id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Sid      = "Connect"
        Effect   = "Allow"
        Action   = ["kafka-cluster:Connect", "kafka-cluster:DescribeCluster"]
        Resource = var.msk_cluster_arn
      },
      {
        Sid    = "ProduceOrders"
        Effect = "Allow"
        Action = ["kafka-cluster:DescribeTopic", "kafka-cluster:WriteData"]
        # Topic ARN format: arn:aws:kafka:region:account:topic/cluster-name/cluster-uuid/topic-name
        Resource = "${replace(var.msk_cluster_arn, ":cluster/", ":topic/")}/orders.v1"
      },
      {
        Sid      = "ConsumeExecutions"
        Effect   = "Allow"
        Action   = ["kafka-cluster:DescribeTopic", "kafka-cluster:ReadData"]
        Resource = "${replace(var.msk_cluster_arn, ":cluster/", ":topic/")}/executions.v1"
      },
      {
        Sid      = "OwnConsumerGroup"
        Effect   = "Allow"
        Action   = ["kafka-cluster:AlterGroup", "kafka-cluster:DescribeGroup"]
        Resource = "${replace(var.msk_cluster_arn, ":cluster/", ":group/")}/order-service"
      }
    ]
  })
}

# ---------------- Task definition ----------------
resource "aws_ecs_task_definition" "this" {
  family                   = local.name
  requires_compatibilities = ["FARGATE"]
  network_mode             = "awsvpc" # each task gets its own ENI and security group
  cpu                      = 1024     # 1 vCPU
  memory                   = 2048     # 2 GB; heap is a percentage of this (see JAVA_TOOL_OPTIONS)
  execution_role_arn       = aws_iam_role.execution.arn
  task_role_arn            = aws_iam_role.task.arn

  runtime_platform {
    operating_system_family = "LINUX"
    cpu_architecture        = "ARM64" # Graviton; build a multi-arch or arm64 image
  }

  container_definitions = jsonencode([{
    name      = "app"
    image     = var.image
    essential = true
    portMappings = [{ containerPort = local.port, protocol = "tcp" }]

    environment = [
      { name = "SPRING_PROFILES_ACTIVE", value = var.stage },
      { name = "JAVA_TOOL_OPTIONS", value = "-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError" },
      { name = "SERVER_SHUTDOWN", value = "graceful" }, # drain in-flight requests on SIGTERM
      { name = "SPRING_LIFECYCLE_TIMEOUT_PER_SHUTDOWN_PHASE", value = "25s" }
    ]
    # Injected by the agent at start-up; values never appear in the task definition or the console.
    secrets = [
      { name = "SPRING_DATASOURCE_USERNAME", valueFrom = "${var.db_secret_arn}:username::" },
      { name = "SPRING_DATASOURCE_PASSWORD", valueFrom = "${var.db_secret_arn}:password::" }
    ]

    stopTimeout = 30 # SIGTERM -> SIGKILL window; must exceed Spring's graceful shutdown timeout

    logConfiguration = {
      logDriver = "awslogs"
      options = {
        awslogs-group         = aws_cloudwatch_log_group.this.name
        awslogs-region        = var.region
        awslogs-stream-prefix = "app"
        mode                  = "non-blocking" # never block the app on log back-pressure
      }
    }
    readonlyRootFilesystem = true
    # Tomcat and the JVM still need a writable /tmp when the root filesystem is read-only.
    mountPoints = [{ sourceVolume = "tmp", containerPath = "/tmp", readOnly = false }]
  }])

  volume {
    name = "tmp" # task-scoped ephemeral storage
  }
}

# ---------------- Networking ----------------
resource "aws_security_group" "service" {
  name   = "${local.name}-sg"
  vpc_id = var.vpc_id
}

# Ingress only from the ALB, only on the app port. Security groups reference each other, not CIDRs.
resource "aws_vpc_security_group_ingress_rule" "from_alb" {
  security_group_id            = aws_security_group.service.id
  referenced_security_group_id = var.alb_security_group_id
  from_port                    = local.port
  to_port                      = local.port
  ip_protocol                  = "tcp"
}

resource "aws_vpc_security_group_egress_rule" "to_aurora" {
  security_group_id            = aws_security_group.service.id
  referenced_security_group_id = var.aurora_security_group_id
  from_port                    = 5432
  to_port                      = 5432
  ip_protocol                  = "tcp"
}

resource "aws_vpc_security_group_egress_rule" "to_msk_iam" {
  security_group_id            = aws_security_group.service.id
  referenced_security_group_id = var.msk_security_group_id
  from_port                    = 9098 # MSK IAM-auth listener port; check your cluster's bootstrap brokers
  to_port                      = 9098
  ip_protocol                  = "tcp"
}

resource "aws_vpc_security_group_egress_rule" "https" {
  security_group_id = aws_security_group.service.id
  cidr_ipv4         = "0.0.0.0/0" # AWS APIs via VPC endpoints/NAT; tighten with prefix lists where possible
  from_port         = 443
  to_port           = 443
  ip_protocol       = "tcp"
}

# ---------------- Load balancing ----------------
resource "aws_lb_target_group" "this" {
  name                 = substr(local.name, 0, 32)
  port                 = local.port
  protocol             = "HTTP"
  target_type          = "ip" # required for awsvpc / Fargate
  vpc_id               = var.vpc_id
  deregistration_delay = 30 # aligned with graceful shutdown

  health_check {
    path                = "/actuator/health/readiness" # readiness, not liveness: no traffic until DB/Kafka are ready
    matcher             = "200"
    interval            = 10
    healthy_threshold   = 2
    unhealthy_threshold = 3
  }
}

resource "aws_lb_listener_rule" "orders" {
  listener_arn = var.alb_listener_arn
  priority     = 100

  action {
    type             = "forward"
    target_group_arn = aws_lb_target_group.this.arn
  }

  condition {
    path_pattern {
      values = ["/api/v1/orders*"]
    }
  }
}

# ---------------- Service ----------------
resource "aws_ecs_service" "this" {
  name            = local.name
  cluster         = var.ecs_cluster_arn
  task_definition = aws_ecs_task_definition.this.arn
  desired_count   = var.desired_count
  launch_type     = "FARGATE"

  # Spring Boot needs time to start; don't let the ALB kill tasks that are still booting.
  health_check_grace_period_seconds = 90

  network_configuration {
    subnets          = var.private_app_subnet_ids # spread across AZs
    security_groups  = [aws_security_group.service.id]
    assign_public_ip = false
  }

  load_balancer {
    target_group_arn = aws_lb_target_group.this.arn
    container_name   = "app"
    container_port   = local.port
  }

  # Rolling deployment that never drops below full capacity, with automatic rollback on failed deployments.
  # ECS also offers native blue/green (and CodeDeploy-based blue/green); see the README.
  deployment_minimum_healthy_percent = 100
  deployment_maximum_percent         = 200
  deployment_circuit_breaker {
    enable   = true
    rollback = true
  }

  enable_execute_command = false # turn on deliberately, with audit, if you need shell access
  propagate_tags         = "SERVICE"

  lifecycle {
    ignore_changes = [desired_count] # owned by auto scaling after creation
  }
}

# ---------------- Auto scaling ----------------
resource "aws_appautoscaling_target" "this" {
  service_namespace  = "ecs"
  resource_id        = "service/${element(split("/", var.ecs_cluster_arn), 1)}/${aws_ecs_service.this.name}"
  scalable_dimension = "ecs:service:DesiredCount"
  min_capacity       = var.desired_count
  max_capacity       = var.max_count
}

resource "aws_appautoscaling_policy" "cpu" {
  name               = "${local.name}-cpu"
  policy_type        = "TargetTrackingScaling"
  service_namespace  = aws_appautoscaling_target.this.service_namespace
  resource_id        = aws_appautoscaling_target.this.resource_id
  scalable_dimension = aws_appautoscaling_target.this.scalable_dimension

  target_tracking_scaling_policy_configuration {
    target_value       = 55 # headroom: JVM tasks take a while to start, so scale before saturation
    scale_out_cooldown = 60
    scale_in_cooldown  = 300 # scale in slowly; market open is spiky
    predefined_metric_specification {
      predefined_metric_type = "ECSServiceAverageCPUUtilization"
    }
  }
}

# Optional: scheduled scale-out before market open (ahead of the spike rather than reacting to it).
resource "aws_appautoscaling_scheduled_action" "market_open" {
  name               = "${local.name}-market-open"
  service_namespace  = aws_appautoscaling_target.this.service_namespace
  resource_id        = aws_appautoscaling_target.this.resource_id
  scalable_dimension = aws_appautoscaling_target.this.scalable_dimension
  schedule           = "cron(45 7 ? * MON-FRI *)"
  timezone           = "Europe/Berlin"

  scalable_target_action {
    min_capacity = 6
    max_capacity = var.max_count
  }
}

# ...and the matching action after the close, otherwise the raised floor stays forever.
resource "aws_appautoscaling_scheduled_action" "market_close" {
  name               = "${local.name}-market-close"
  service_namespace  = aws_appautoscaling_target.this.service_namespace
  resource_id        = aws_appautoscaling_target.this.resource_id
  scalable_dimension = aws_appautoscaling_target.this.scalable_dimension
  schedule           = "cron(0 18 ? * MON-FRI *)"
  timezone           = "Europe/Berlin"

  scalable_target_action {
    min_capacity = var.desired_count
    max_capacity = var.max_count
  }
}

output "service_security_group_id" {
  value = aws_security_group.service.id
}
