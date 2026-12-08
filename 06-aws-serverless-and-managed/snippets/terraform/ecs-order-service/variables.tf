variable "stage" {
  type = string
}

variable "region" {
  type    = string
  default = "eu-central-1"
}

variable "vpc_id" {
  type = string
}

variable "private_app_subnet_ids" {
  description = "Private subnets, one per AZ (at least 2, ideally 3), routed through NAT or VPC endpoints"
  type        = list(string)
}

variable "ecs_cluster_arn" {
  type = string
}

variable "alb_listener_arn" {
  description = "HTTPS listener of the shared internal/public ALB"
  type        = string
}

variable "alb_security_group_id" {
  type = string
}

variable "aurora_security_group_id" {
  type = string
}

variable "msk_security_group_id" {
  type = string
}

variable "msk_cluster_arn" {
  type = string
}

variable "image" {
  description = "Immutable image reference: ECR repo @ digest, never :latest"
  type        = string
}

variable "db_secret_arn" {
  description = "Secrets Manager secret with Aurora credentials (rotated)"
  type        = string
}

variable "desired_count" {
  type    = number
  default = 3 # one task per AZ minimum for an order path
}

variable "max_count" {
  type    = number
  default = 12
}
