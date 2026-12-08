# Least-privilege access to acme-trading.

data "aws_iam_policy_document" "order_service" {
  statement {
    sid = "OrderServiceItemAccess"
    # TransactWriteItems is not an IAM action of its own: each action inside the transaction is
    # authorised as PutItem / UpdateItem / DeleteItem / ConditionCheckItem.
    actions = [
      "dynamodb:GetItem",
      "dynamodb:Query",
      "dynamodb:PutItem",
      "dynamodb:UpdateItem",
      "dynamodb:ConditionCheckItem",
      "dynamodb:BatchWriteItem",
    ]
    resources = [
      aws_dynamodb_table.trading.arn,
      "${aws_dynamodb_table.trading.arn}/index/*", # Query on GSIs needs the index ARN
    ]
  }

  statement {
    sid       = "NoScansNoDeletesFromTheApp"
    effect    = "Deny"
    actions   = ["dynamodb:Scan", "dynamodb:DeleteItem", "dynamodb:DeleteTable"]
    resources = [aws_dynamodb_table.trading.arn, "${aws_dynamodb_table.trading.arn}/index/*"]
  }

  statement {
    sid       = "UseTheTableKey"
    actions   = ["kms:Decrypt", "kms:Encrypt", "kms:GenerateDataKey*", "kms:DescribeKey"]
    resources = [aws_kms_key.trading.arn]
  }
}

# Fine-grained access control: a read-only support tool may only read ACCOUNT partitions
# (never IDEMP#/ORDER# partitions directly) and only a whitelisted set of attributes.
data "aws_iam_policy_document" "support_readonly" {
  statement {
    sid       = "AccountPartitionsOnly"
    actions   = ["dynamodb:GetItem", "dynamodb:Query"]
    resources = [aws_dynamodb_table.trading.arn]

    condition {
      test     = "ForAllValues:StringLike"
      variable = "dynamodb:LeadingKeys" # = the partition key value(s) of the request
      values   = ["ACCT#*"]
    }

    condition {
      test     = "ForAllValues:StringEquals"
      variable = "dynamodb:Attributes"
      values   = ["PK", "SK", "entityType", "currency", "available", "reserved", "isin", "quantity", "availableQuantity"]
    }

    condition {
      # forces the caller to send a ProjectionExpression, otherwise "all attributes" would be requested
      test     = "StringEqualsIfExists"
      variable = "dynamodb:Select"
      values   = ["SPECIFIC_ATTRIBUTES"]
    }
  }

  statement {
    sid       = "DecryptForReads"
    actions   = ["kms:Decrypt", "kms:DescribeKey"]
    resources = [aws_kms_key.trading.arn]
  }
}

resource "aws_iam_policy" "order_service" {
  name   = "order-service-dynamodb"
  policy = data.aws_iam_policy_document.order_service.json
}

resource "aws_iam_policy" "support_readonly" {
  name   = "support-readonly-acme-trading"
  policy = data.aws_iam_policy_document.support_readonly.json
}
