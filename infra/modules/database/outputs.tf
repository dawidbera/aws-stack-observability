output "db_instance_id" {
  value = aws_db_instance.postgres.id
}

output "db_identifier" {
  value = aws_db_instance.postgres.identifier
}

output "db_endpoint" {
  value = aws_db_instance.postgres.endpoint
}

output "db_arn" {
  value = aws_db_instance.postgres.arn
}
