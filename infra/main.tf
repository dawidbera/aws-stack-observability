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
