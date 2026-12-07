output "s3_bucket_name" {
  description = "Name of the document ingest S3 bucket."
  value       = module.storage.bucket_name
}

output "s3_bucket_arn" {
  description = "ARN of the document ingest S3 bucket."
  value       = module.storage.bucket_arn
}

output "rds_instance_id" {
  description = "Identifier of the PostgreSQL RDS instance."
  value       = module.database.db_instance_id
}

output "rds_endpoint" {
  description = "Connection endpoint for the PostgreSQL RDS instance."
  value       = module.database.db_endpoint
}

output "ecs_cluster_name" {
  description = "Name of the ECS cluster hosting the backend service."
  value       = module.compute.cluster_name
}

output "ecs_cluster_arn" {
  description = "ARN of the ECS cluster."
  value       = module.compute.cluster_arn
}

output "ecs_service_name" {
  description = "Name of the ECS service."
  value       = module.compute.service_name
}

output "ecs_task_definition_arn" {
  description = "ARN of the backend ECS task definition."
  value       = module.compute.task_definition_arn
}

output "lambda_function_name" {
  description = "Name of the S3-triggered document processor Lambda function."
  value       = module.serverless.function_name
}

output "lambda_function_arn" {
  description = "ARN of the document processor Lambda function."
  value       = module.serverless.function_arn
}

output "sns_topic_arn" {
  description = "ARN of the SNS alerting topic."
  value       = module.observability.sns_topic_arn
}

output "alerts_sqs_queue_url" {
  description = "URL of the SQS queue subscribed to SNS alerts."
  value       = module.observability.alerts_sqs_queue_url
}

output "dashboard_name" {
  description = "Name of the CloudWatch dashboard."
  value       = module.observability.dashboard_name
}

output "high_cpu_alarm_name" {
  description = "Name of the high CPU utilization CloudWatch alarm."
  value       = module.observability.high_cpu_alarm_name
}

output "high_5xx_alarm_name" {
  description = "Name of the high 5xx error count CloudWatch alarm."
  value       = module.observability.high_5xx_alarm_name
}
