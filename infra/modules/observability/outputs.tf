output "sns_topic_arn" {
  value = aws_sns_topic.alerts.arn
}

output "alerts_sqs_queue_url" {
  value = aws_sqs_queue.alerts.url
}

output "alerts_sqs_queue_arn" {
  value = aws_sqs_queue.alerts.arn
}

output "dashboard_name" {
  value = aws_cloudwatch_dashboard.production.dashboard_name
}

output "high_cpu_alarm_name" {
  value = aws_cloudwatch_metric_alarm.high_cpu.alarm_name
}

output "high_5xx_alarm_name" {
  value = aws_cloudwatch_metric_alarm.high_5xx_errors.alarm_name
}
