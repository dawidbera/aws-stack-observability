variable "aws_region" {
  type = string
}

variable "project_name" {
  type = string
}

variable "environment" {
  type = string
}

variable "alert_email" {
  type = string
}

variable "cpu_alarm_threshold" {
  type = number
}

variable "error_alarm_threshold" {
  type = number
}

variable "s3_bucket_name" {
  type = string
}

variable "rds_instance_id" {
  type = string
}

variable "ecs_cluster_name" {
  type = string
}

variable "ecs_service_name" {
  type = string
}

variable "lambda_function_name" {
  type = string
}
