# acme-trading: single table owned by order-service.
# Written against the current hashicorp/aws provider, where GSIs use `key_schema` blocks
# (the older `hash_key`/`range_key` arguments inside global_secondary_index are deprecated there).
# On an older provider, replace each pair of key_schema blocks with hash_key/range_key.

terraform {
  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = ">= 6.37" # GSI key_schema landed in the 6.2x line; 6.37 includes a fix for removing GSIs declared with it
    }
  }
}

variable "env" {
  type = string
}

variable "max_read_request_units" {
  type    = number
  default = 20000 # cost/blast-radius guard for on-demand: a runaway scan gets throttled instead of billed
}

variable "max_write_request_units" {
  type    = number
  default = 10000
}

resource "aws_kms_key" "trading" {
  description             = "acme-trading table encryption (${var.env})"
  enable_key_rotation     = true
  deletion_window_in_days = 30
}

resource "aws_dynamodb_table" "trading" {
  name         = "acme-trading"
  billing_mode = "PAY_PER_REQUEST" # on-demand: spiky retail traffic (market open, news); revisit with real usage data

  hash_key  = "PK"
  range_key = "SK"

  # Only KEY attributes (table + index keys) are declared. Everything else is schemaless.
  attribute {
    name = "PK"
    type = "S"
  }
  attribute {
    name = "SK"
    type = "S"
  }
  attribute {
    name = "GSI1PK"
    type = "S"
  }
  attribute {
    name = "GSI1SK"
    type = "S"
  }
  attribute {
    name = "GSI2PK"
    type = "S"
  }
  attribute {
    name = "GSI2SK"
    type = "S"
  }
  attribute {
    name = "GSI3PK"
    type = "S"
  }
  attribute {
    name = "GSI3SK"
    type = "S"
  }

  # GSI1 (overloaded): ACCT#a -> ORDER#ts#id | TRADE#ts#id ; INSTR#isin -> ACCT#a
  global_secondary_index {
    name = "GSI1"
    key_schema {
      attribute_name = "GSI1PK"
      key_type       = "HASH"
    }
    key_schema {
      attribute_name = "GSI1SK"
      key_type       = "RANGE"
    }
    projection_type = "ALL" # order history screens need the full item; avoids a GetItem per row
    on_demand_throughput {
      max_read_request_units  = var.max_read_request_units
      max_write_request_units = var.max_write_request_units
    }
  }

  # GSI2 (sparse): only open orders carry GSI2PK/GSI2SK
  global_secondary_index {
    name = "GSI2"
    key_schema {
      attribute_name = "GSI2PK"
      key_type       = "HASH"
    }
    key_schema {
      attribute_name = "GSI2SK"
      key_type       = "RANGE"
    }
    # INCLUDE: only what the open-orders view maps (OrderItem.toDomain needs all of these).
    # Smaller index and cheaper writes than ALL; but adding a field to the view later means
    # rebuilding the index, because a GSI projection cannot be changed in place.
    projection_type = "INCLUDE"
    non_key_attributes = [
      "orderId", "accountId", "isin", "side", "type", "quantity", "filledQuantity",
      "limitPrice", "currency", "status", "createdAt", "version",
    ]
  }

  # GSI3 (sparse, write-sharded): OPEN#<tradeDate>#<0..15> -> orderId ; end-of-day expiry sweep
  global_secondary_index {
    name = "GSI3"
    key_schema {
      attribute_name = "GSI3PK"
      key_type       = "HASH"
    }
    key_schema {
      attribute_name = "GSI3SK"
      key_type       = "RANGE"
    }
    projection_type = "KEYS_ONLY" # the sweep only needs ids; cancellation goes through the normal write path
  }

  # TTL: only IDEMP items set expiresAt (epoch seconds). Deletion is asynchronous (typically within days),
  # so readers must still check expiresAt themselves. Orders and trades never get a TTL (record keeping).
  ttl {
    attribute_name = "expiresAt"
    enabled        = true
  }

  # Change data capture for the orders.v1 publisher. View type cannot be changed later without
  # disabling and re-creating the stream, so choose the richest one you need up front.
  stream_enabled   = true
  stream_view_type = "NEW_AND_OLD_IMAGES"

  point_in_time_recovery {
    enabled                 = true
    recovery_period_in_days = 35 # configurable 1..35; a restore always creates a NEW table
  }

  server_side_encryption {
    enabled     = true
    kms_key_arn = aws_kms_key.trading.arn # customer managed key: key policy + CloudTrail on every use
  }

  on_demand_throughput {
    max_read_request_units  = var.max_read_request_units
    max_write_request_units = var.max_write_request_units
  }

  deletion_protection_enabled = true

  tags = {
    service             = "order-service"
    data-classification = "confidential"
    env                 = var.env
  }
}

# Hot key detection: shows the most accessed and most throttled keys. Has its own cost; enable
# on the tables where you need it, or temporarily during load tests.
resource "aws_dynamodb_contributor_insights" "trading" {
  table_name = aws_dynamodb_table.trading.name
}

output "table_arn" {
  value = aws_dynamodb_table.trading.arn
}

output "stream_arn" {
  value = aws_dynamodb_table.trading.stream_arn
}
