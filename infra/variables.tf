variable "aws_region" {
  description = "AWS region targeted by LocalStack."
  type        = string
  default     = "us-east-1"
}

variable "localstack_endpoint" {
  description = "Unified LocalStack/Moto endpoint URL."
  type        = string
  default     = "http://localhost:4566"
}

variable "project_name" {
  description = "Prefix applied to provisioned AWS resources."
  type        = string
  default     = "project5"
}

variable "environment" {
  description = "Deployment environment label."
  type        = string
  default     = "production"
}

variable "s3_bucket_name" {
  description = "Name of the S3 bucket for document ingestion."
  type        = string
  default     = "project5-documents-ingest"
}

variable "alert_email" {
  description = "Simulated email address subscribed to the SNS alerting topic."
  type        = string
  default     = "ops-alerts@example.com"
}

variable "cpu_alarm_threshold" {
  description = "High CPU utilization threshold percentage for CloudWatch alarms."
  type        = number
  default     = 80
}

variable "error_alarm_threshold" {
  description = "5xx error count threshold for CloudWatch alarms."
  type        = number
  default     = 5
}

variable "db_username" {
  description = "Master username for the emulated PostgreSQL RDS instance."
  type        = string
  default     = "appuser"
}

variable "db_password" {
  description = "Master password for the emulated PostgreSQL RDS instance."
  type        = string
  default     = "localstack-dev-password"
  sensitive   = true
}
