# Acme Invest - domain event bus, a filtered rule for notification-service, an archive for replay,
# and an EventBridge Scheduler job for end-of-day valuation.
# Sketch: provider/backend config and the notification queue itself live elsewhere.

terraform {
  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = ">= 5.0" # check the current major before copying
    }
  }
}

variable "stage" { type = string }
variable "notification_queue_arn" { type = string }
variable "notification_queue_url" { type = string }
variable "eod_valuation_function_arn" { type = string }

data "aws_caller_identity" "current" {}

# One custom bus per domain ("domain events"), not the default bus: clearer ownership and resource policy.
resource "aws_cloudwatch_event_bus" "domain" {
  name = "acme-invest-domain-events"
}

# Keep every event for replay after a consumer bug (replay goes back through the rules).
resource "aws_cloudwatch_event_archive" "domain" {
  name             = "acme-${var.stage}-domain-events"
  event_source_arn = aws_cloudwatch_event_bus.domain.arn
  retention_days   = 30
}

# Rule: large, fully filled orders -> notification-service queue.
resource "aws_cloudwatch_event_rule" "large_trade_filled" {
  name           = "acme-${var.stage}-large-trade-filled"
  event_bus_name = aws_cloudwatch_event_bus.domain.name
  description    = "Fully filled orders with notional >= 10,000 in EUR/GBP/CHF, excluding internal rebalances"
  event_pattern  = file("${path.module}/../../eventbridge/order-filled-large-trade.pattern.json")
}

resource "aws_cloudwatch_event_target" "large_trade_to_notifications" {
  rule           = aws_cloudwatch_event_rule.large_trade_filled.name
  event_bus_name = aws_cloudwatch_event_bus.domain.name
  target_id      = "notification-service"
  arn            = var.notification_queue_arn

  # Send a small, stable contract instead of the producer's full payload (decouples consumer from producer schema).
  input_transformer {
    input_paths = {
      eventId   = "$.id"
      accountId = "$.detail.accountId"
      orderId   = "$.detail.orderId"
      isin      = "$.detail.isin"
      amount    = "$.detail.notional.amount"
      currency  = "$.detail.notional.currency"
    }
    input_template = <<-EOT
      {"type":"LARGE_TRADE_FILLED","eventId":"<eventId>","accountId":"<accountId>","orderId":"<orderId>","isin":"<isin>","notional":{"amount":<amount>,"currency":"<currency>"}}
    EOT
  }

  retry_policy {
    maximum_retry_attempts       = 185
    maximum_event_age_in_seconds = 86400
  }
}

# The queue must allow THIS rule (and only this rule) to send.
resource "aws_sqs_queue_policy" "notifications_from_eventbridge" {
  queue_url = var.notification_queue_url
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Sid       = "AllowLargeTradeRule"
      Effect    = "Allow"
      Principal = { Service = "events.amazonaws.com" }
      Action    = "sqs:SendMessage"
      Resource  = var.notification_queue_arn
      Condition = { ArnEquals = { "aws:SourceArn" = aws_cloudwatch_event_rule.large_trade_filled.arn } }
    }]
  })
}

# ---------- EventBridge Scheduler: end-of-day valuation, in the exchange's time zone ----------
resource "aws_iam_role" "scheduler" {
  name = "acme-${var.stage}-scheduler-eod"
  assume_role_policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect    = "Allow"
      Principal = { Service = "scheduler.amazonaws.com" }
      Action    = "sts:AssumeRole"
      Condition = { StringEquals = { "aws:SourceAccount" = data.aws_caller_identity.current.account_id } }
    }]
  })
}

resource "aws_iam_role_policy" "scheduler_invoke" {
  role = aws_iam_role.scheduler.id
  policy = jsonencode({
    Version   = "2012-10-17"
    Statement = [{ Effect = "Allow", Action = "lambda:InvokeFunction", Resource = var.eod_valuation_function_arn }]
  })
}

resource "aws_scheduler_schedule" "eod_valuation" {
  name                         = "acme-${var.stage}-eod-valuation"
  schedule_expression          = "cron(45 17 ? * MON-FRI *)"
  schedule_expression_timezone = "Europe/Berlin" # DST handled by Scheduler, unlike a UTC-only cron

  flexible_time_window {
    mode = "OFF"
  }

  target {
    arn      = var.eod_valuation_function_arn
    role_arn = aws_iam_role.scheduler.arn
    input    = jsonencode({ job = "EOD_VALUATION", market = "XETR" })

    retry_policy {
      maximum_retry_attempts = 3
    }
  }
}
