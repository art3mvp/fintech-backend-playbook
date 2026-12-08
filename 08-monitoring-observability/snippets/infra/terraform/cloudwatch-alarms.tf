# CloudWatch alarms for Acme Invest order flow (AWS provider v5 syntax).
# These complement the Prometheus rules: they watch AWS-managed components (ALB, MSK, Aurora)
# from outside the application, and they still fire when the application's own telemetry is down.
#
# Metric and dimension names below follow the AWS docs for ALB (AWS/ApplicationELB) and MSK
# (AWS/Kafka consumer-lag metrics). Verify them against the current docs for your cluster type
# (MSK Provisioned vs Serverless) before applying.

variable "alb_arn_suffix" {
  description = "ARN suffix of the public ALB, e.g. app/acme-public/0123456789abcdef"
  type        = string
}

variable "order_tg_arn_suffix" {
  description = "ARN suffix of the order-service target group"
  type        = string
}

variable "msk_cluster_name" {
  type    = string
  default = "acme-invest-prod"
}

variable "aurora_cluster_id" {
  type    = string
  default = "acme-orders-prod"
}

# Pager integration: SNS -> (AWS Chatbot / PagerDuty / Opsgenie HTTPS subscription).
resource "aws_sns_topic" "page_trading_core" {
  name = "acme-page-trading-core"
}

resource "aws_sns_topic" "ticket_trading_core" {
  name = "acme-ticket-trading-core"
}

locals {
  runbooks = "https://runbooks.acme-invest.internal/order-service"
}

# ------------------------------------------------------------------------------------------------
# 1. Symptom: 5xx RATIO from the order-service target group, measured at the load balancer.
#    Metric math (errors / requests) instead of a raw 5xx count: a count alarm is either too noisy
#    at peak (market open) or blind at night.
# ------------------------------------------------------------------------------------------------
resource "aws_cloudwatch_metric_alarm" "order_api_5xx_ratio" {
  alarm_name          = "order-service-5xx-ratio-high"
  alarm_description   = "More than 2% of order-service requests return 5xx. Runbook: ${local.runbooks}/high-error-rate"
  comparison_operator = "GreaterThanThreshold"
  threshold           = 2 # percent
  evaluation_periods  = 5
  datapoints_to_alarm = 4 # "4 out of 5 minutes": tolerates one noisy datapoint
  treat_missing_data  = "notBreaching"

  metric_query {
    id          = "error_pct"
    expression  = "IF(requests > 50, 100 * errors / requests, 0)" # ignore tiny traffic
    label       = "5xx percentage"
    return_data = true
  }

  metric_query {
    id = "errors"
    metric {
      namespace   = "AWS/ApplicationELB"
      metric_name = "HTTPCode_Target_5XX_Count"
      period      = 60
      stat        = "Sum"
      dimensions = {
        LoadBalancer = var.alb_arn_suffix
        TargetGroup  = var.order_tg_arn_suffix
      }
    }
  }

  metric_query {
    id = "requests"
    metric {
      namespace   = "AWS/ApplicationELB"
      metric_name = "RequestCount"
      period      = 60
      stat        = "Sum"
      dimensions = {
        LoadBalancer = var.alb_arn_suffix
        TargetGroup  = var.order_tg_arn_suffix
      }
    }
  }

  # No actions here: the composite alarm "acme-order-flow-degraded" (section 5) pages, so one
  # incident produces one page. The child alarm still shows its state on the dashboard.
}

# ------------------------------------------------------------------------------------------------
# 2. Symptom: p99 latency at the load balancer (includes time the app does not see: queueing).
# ------------------------------------------------------------------------------------------------
resource "aws_cloudwatch_metric_alarm" "order_api_p99_latency" {
  alarm_name          = "order-service-p99-latency-high"
  alarm_description   = "p99 TargetResponseTime above 500 ms. Runbook: ${local.runbooks}/latency"
  namespace           = "AWS/ApplicationELB"
  metric_name         = "TargetResponseTime"
  extended_statistic  = "p99"
  period              = 60
  evaluation_periods  = 10
  datapoints_to_alarm = 8
  threshold           = 0.5 # seconds
  comparison_operator = "GreaterThanThreshold"
  treat_missing_data  = "notBreaching"
  dimensions = {
    LoadBalancer = var.alb_arn_suffix
    TargetGroup  = var.order_tg_arn_suffix
  }
  alarm_actions = [aws_sns_topic.ticket_trading_core.arn]
}

# ------------------------------------------------------------------------------------------------
# 3. Async pipeline: MSK consumer lag of order-service on executions.v1, in TIME, not offsets.
#    EstimatedMaxTimeLag answers "how far behind in seconds is the slowest partition", which maps
#    directly to the "fills applied within 5 s" objective. MSK only emits these metrics for
#    consumer groups in STABLE/EMPTY state: a group that keeps rebalancing produces MISSING data,
#    hence treat_missing_data = "breaching".
# ------------------------------------------------------------------------------------------------
resource "aws_cloudwatch_metric_alarm" "order_fills_time_lag" {
  alarm_name          = "order-service-executions-time-lag-high"
  alarm_description   = "order-service is more than 60 s behind on executions.v1. Runbook: ${local.runbooks}/consumer-lag"
  namespace           = "AWS/Kafka"
  metric_name         = "EstimatedMaxTimeLag"
  statistic           = "Maximum"
  period              = 60
  evaluation_periods  = 5
  datapoints_to_alarm = 3
  threshold           = 60
  comparison_operator = "GreaterThanThreshold"
  treat_missing_data  = "breaching"
  dimensions = {
    "Cluster Name"   = var.msk_cluster_name
    "Consumer Group" = "order-service"
    "Topic"          = "executions.v1"
  }
  # Paged through the composite alarm (section 5).
}

# ------------------------------------------------------------------------------------------------
# 4. Cause: Aurora connections close to the limit (pool sizing x pod count drifted upward).
# ------------------------------------------------------------------------------------------------
resource "aws_cloudwatch_metric_alarm" "aurora_connections_high" {
  alarm_name          = "acme-orders-aurora-connections-high"
  alarm_description   = "Aurora connections above 80% of max_connections. Runbook: https://runbooks.acme-invest.internal/common/db-pool-exhaustion"
  namespace           = "AWS/RDS"
  metric_name         = "DatabaseConnections"
  statistic           = "Maximum"
  period              = 60
  evaluation_periods  = 10
  datapoints_to_alarm = 8
  threshold           = 800 # 80% of the configured max_connections (1000 here; depends on instance class/params)
  comparison_operator = "GreaterThanThreshold"
  dimensions = {
    DBClusterIdentifier = var.aurora_cluster_id
  }
  alarm_actions = [aws_sns_topic.ticket_trading_core.arn]
}

# ------------------------------------------------------------------------------------------------
# 5. Composite alarm: page once for "order flow broken", not three times for three symptoms.
# ------------------------------------------------------------------------------------------------
resource "aws_cloudwatch_composite_alarm" "order_flow_degraded" {
  alarm_name        = "acme-order-flow-degraded"
  alarm_description = "Order placement or fill processing is failing. Start with the order-service overview dashboard."
  alarm_rule        = "ALARM(${aws_cloudwatch_metric_alarm.order_api_5xx_ratio.alarm_name}) OR ALARM(${aws_cloudwatch_metric_alarm.order_fills_time_lag.alarm_name})"
  alarm_actions     = [aws_sns_topic.page_trading_core.arn]
  ok_actions        = [aws_sns_topic.page_trading_core.arn] # tell the on-call it recovered
}
