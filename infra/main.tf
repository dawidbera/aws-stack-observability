module "storage" {
  source = "./modules/storage"

  project_name = var.project_name
  environment  = var.environment
  bucket_name  = var.s3_bucket_name
}

module "database" {
  source = "./modules/database"

  project_name = var.project_name
  environment  = var.environment
  db_username  = var.db_username
  db_password  = var.db_password
}

module "compute" {
  source = "./modules/compute"

  project_name = var.project_name
  environment  = var.environment
}

module "serverless" {
  source = "./modules/serverless"

  project_name   = var.project_name
  environment    = var.environment
  s3_bucket_id   = module.storage.bucket_id
  s3_bucket_arn  = module.storage.bucket_arn
  s3_bucket_name = module.storage.bucket_name
}

module "observability" {
  source = "./modules/observability"

  aws_region            = var.aws_region
  project_name          = var.project_name
  environment           = var.environment
  alert_email           = var.alert_email
  cpu_alarm_threshold   = var.cpu_alarm_threshold
  error_alarm_threshold = var.error_alarm_threshold
  s3_bucket_name        = module.storage.bucket_name
  rds_instance_id       = module.database.db_identifier
  ecs_cluster_name      = module.compute.cluster_name
  ecs_service_name      = module.compute.service_name
  lambda_function_name  = module.serverless.function_name
}
