resource "aws_db_parameter_group" "postgres" {
  name   = "${var.project_name}-pg15-params"
  family = "postgres15"

  tags = {
    Project     = var.project_name
    Environment = var.environment
  }
}

resource "aws_db_instance" "postgres" {
  identifier               = "${var.project_name}-postgres"
  allocated_storage        = 20
  engine                   = "postgres"
  engine_version           = "15.4"
  instance_class           = "db.t3.micro"
  db_name                  = "documents"
  username                 = var.db_username
  password                 = var.db_password
  parameter_group_name     = aws_db_parameter_group.postgres.name
  skip_final_snapshot      = true
  publicly_accessible      = false
  apply_immediately        = true
  delete_automated_backups = true

  tags = {
    Project     = var.project_name
    Environment = var.environment
  }
}
