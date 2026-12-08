# DynamoDB Streams -> Lambda (OrderStreamHandler) -> Kafka orders.v1

variable "lambda_artifact" {
  type        = string
  description = "Path to the shaded jar of order-stream-lambda"
}

variable "kafka_bootstrap_servers" {
  type = string
}

resource "aws_sqs_queue" "order_stream_dlq" {
  name                      = "order-stream-failures"
  message_retention_seconds = 1209600 # 14 days, longer than any realistic fix time
  sqs_managed_sse_enabled   = true
}

resource "aws_iam_role" "order_stream_lambda" {
  name = "order-stream-lambda"
  assume_role_policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect    = "Allow"
      Principal = { Service = "lambda.amazonaws.com" }
      Action    = "sts:AssumeRole"
    }]
  })
}

resource "aws_iam_role_policy" "order_stream_lambda" {
  role = aws_iam_role.order_stream_lambda.id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Sid    = "ReadTheStreamOnly"
        Effect = "Allow"
        Action = [
          "dynamodb:DescribeStream",
          "dynamodb:GetRecords",
          "dynamodb:GetShardIterator",
          "dynamodb:ListStreams"
        ]
        Resource = aws_dynamodb_table.trading.stream_arn
      },
      {
        Sid      = "DecryptStreamRecords"
        Effect   = "Allow"
        Action   = ["kms:Decrypt"]
        Resource = aws_kms_key.trading.arn
      },
      {
        Sid      = "OnFailureDestination"
        Effect   = "Allow"
        Action   = ["sqs:SendMessage"]
        Resource = aws_sqs_queue.order_stream_dlq.arn
      },
      {
        Sid      = "Logs"
        Effect   = "Allow"
        Action   = ["logs:CreateLogGroup", "logs:CreateLogStream", "logs:PutLogEvents"]
        Resource = "*"
      }
      # + network permissions (VPC ENIs) and MSK IAM auth (kafka-cluster:*) as your cluster requires
    ]
  })
}

resource "aws_lambda_function" "order_stream" {
  function_name = "order-stream-publisher"
  role          = aws_iam_role.order_stream_lambda.arn
  runtime       = "java21"
  handler       = "com.acme.invest.order.stream.OrderStreamHandler::handleRequest"
  filename      = var.lambda_artifact
  memory_size   = 1024 # more memory = more CPU = faster JVM start and JSON work
  timeout       = 60   # > Kafka delivery.timeout.ms (30s) so a send fails before the invocation does

  environment {
    variables = {
      KAFKA_BOOTSTRAP_SERVERS = var.kafka_bootstrap_servers
    }
  }
}

resource "aws_lambda_event_source_mapping" "order_stream" {
  event_source_arn  = aws_dynamodb_table.trading.stream_arn
  function_name     = aws_lambda_function.order_stream.arn
  starting_position = "TRIM_HORIZON" # do not skip changes written before the mapping became active

  batch_size                         = 100
  maximum_batching_window_in_seconds = 1 # small latency cost for fewer, larger invocations
  parallelization_factor             = 1 # >1 increases throughput per shard; Lambda still keeps per-key order, check docs

  function_response_types        = ["ReportBatchItemFailures"] # partial batch response (StreamsEventResponse)
  bisect_batch_on_function_error = true                        # isolate a poison record by splitting the batch
  maximum_retry_attempts         = 10                          # default is "retry until the record expires" (24h) = a stuck shard
  maximum_record_age_in_seconds  = 3600

  destination_config {
    on_failure {
      # Receives METADATA about the failed batch (shard, sequence numbers), not the records themselves:
      # the replay tool re-reads the current item from the table by key.
      destination_arn = aws_sqs_queue.order_stream_dlq.arn
    }
  }

  # Only order items become orders.v1 events. Filtered-out records never invoke the function.
  # REMOVE records have no NewImage, so TTL deletions of IDEMP items are dropped here too.
  filter_criteria {
    filter {
      pattern = jsonencode({
        dynamodb = {
          NewImage = {
            entityType = { S = ["ORDER"] }
          }
        }
      })
    }
  }
}

# If the function stops making progress, records age towards the 24h retention limit and are then LOST.
resource "aws_cloudwatch_metric_alarm" "order_stream_iterator_age" {
  alarm_name          = "order-stream-iterator-age"
  namespace           = "AWS/Lambda"
  metric_name         = "IteratorAge"
  dimensions          = { FunctionName = aws_lambda_function.order_stream.function_name }
  statistic           = "Maximum"
  period              = 60
  evaluation_periods  = 5
  threshold           = 300000 # 5 minutes behind, in milliseconds
  comparison_operator = "GreaterThanThreshold"
  treat_missing_data  = "notBreaching"
}
