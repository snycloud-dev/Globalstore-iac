module "naming" {
  source           = "./modules/utilities/aws/naming"
  org_code         = var.org_code
  platform_code    = var.platform_code
  environment_code = var.environment_code
  stack_code       = var.stack_code
  instance_number  = var.name_instance_number
  extra_tags = {
    Project   = var.project_name
    ManagedBy = "terraform"
  }
}

data "aws_caller_identity" "current" {}
data "aws_region" "current" {}

locals {
  name_prefix = module.naming.default_name
  tags = merge(
    module.naming.tags,
    {
      Project     = var.project_name
      Environment = var.environment
    }
  )
}

module "networking" {
  source               = "./modules/networking"
  name_prefix          = local.name_prefix
  tags                 = local.tags
  vpc_cidr             = var.vpc_cidr
  public_subnet_cidrs  = var.public_subnet_cidrs
  private_subnet_cidrs = var.private_subnet_cidrs
  nat_gateway_count    = var.nat_gateway_count
}

module "security" {
  source      = "./modules/security"
  name_prefix = local.name_prefix
  tags        = local.tags
  vpc_id      = module.networking.vpc_id
}

module "ecr" {
  source        = "./modules/ecr"
  name_prefix   = local.name_prefix
  tags          = local.tags
  microservices = var.microservices
}

module "rds" {
  source                     = "./modules/rds"
  name_prefix                = local.name_prefix
  tags                       = local.tags
  private_subnet_ids         = module.networking.private_subnet_ids
  rds_sg_id                  = module.security.rds_sg_id
  db_engine_version          = var.db_engine_version
  db_instance_class          = var.db_instance_class
  db_allocated_storage       = var.db_allocated_storage
  db_multi_az                = var.db_multi_az
  db_backup_retention_period = var.db_backup_retention_period
  db_username                = var.db_username
  db_name                    = var.db_name
}

module "app_config" {
  source                  = "./modules/app_config"
  name_prefix             = local.name_prefix
  tags                    = local.tags
  app_secrets             = var.app_secrets
  active_deployment_color = var.active_deployment_color
  operational_parameters = merge(
    {
      environment         = var.environment
      aws-region          = var.aws_region
      container-image-tag = var.container_image_tag
    },
    var.app_operational_parameters
  )
}

module "iam_ecs" {
  source             = "./modules/iam_ecs"
  name_prefix        = local.name_prefix
  tags               = local.tags
  db_secret_arn      = module.rds.db_secret_arn
  app_secret_arn     = module.app_config.app_secret_arn
  ssm_parameter_arns = values(module.app_config.operational_parameter_arns)
}

module "alb" {
  source               = "./modules/alb"
  name_prefix          = local.name_prefix
  tags                 = local.tags
  vpc_id               = module.networking.vpc_id
  public_subnet_ids    = module.networking.public_subnet_ids
  alb_sg_id            = module.security.alb_sg_id
  microservices        = var.microservices
  active_color         = var.active_deployment_color
  enable_custom_domain = var.enable_custom_domain
  domain_name          = var.app_domain_name
  route53_zone_id      = var.route53_zone_id
}

module "ecs" {
  source                      = "./modules/ecs"
  name_prefix                 = local.name_prefix
  tags                        = local.tags
  aws_region                  = var.aws_region
  microservices               = var.microservices
  ecr_repository_urls         = module.ecr.repository_urls
  private_subnet_ids          = module.networking.private_subnet_ids
  ecs_sg_id                   = module.security.ecs_sg_id
  target_group_arns           = module.alb.target_group_arns
  active_color                = var.active_deployment_color
  standby_desired_count       = var.standby_desired_count
  db_host                     = module.rds.db_address
  db_name                     = var.db_name
  db_username                 = var.db_username
  db_secret_arn               = module.rds.db_secret_arn
  app_secret_arn              = module.app_config.app_secret_arn
  app_secret_keys             = module.app_config.app_secret_keys
  operational_parameter_names = module.app_config.operational_parameter_names
  ecs_execution_role_arn      = module.iam_ecs.ecs_execution_role_arn
  ecs_task_role_arn           = module.iam_ecs.ecs_task_role_arn
  container_image_tag         = var.container_image_tag
}

module "alerts" {
  source          = "./modules/alerts"
  name_prefix     = local.name_prefix
  tags            = local.tags
  alarm_email     = var.alarm_email
  alb_arn_suffix  = module.alb.alb_arn_suffix
  ecs_cluster_arn = module.ecs.cluster_arn
}
