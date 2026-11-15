output "alb_dns_name" {
  description = "ALB DNS name"
  value       = module.alb.alb_dns_name
}

output "alb_domain_name" {
  description = "Custom domain name for the ALB"
  value       = module.alb.domain_name
}

output "ecr_repositories" {
  description = "ECR repository URLs"
  value       = module.ecr.repository_urls
}

output "rds_endpoint" {
  description = "RDS endpoint"
  value       = module.rds.db_address
}

output "db_secret_arn" {
  description = "Secrets Manager ARN for DB credentials"
  value       = module.rds.db_secret_arn
}

output "app_secret_arn" {
  description = "Secrets Manager ARN for application credentials and keys"
  value       = module.app_config.app_secret_arn
}

output "app_operational_parameter_names" {
  description = "SSM Parameter Store names for non-secret operational application values"
  value       = module.app_config.operational_parameter_names
}

output "sns_topic_arn" {
  description = "SNS topic for alarms"
  value       = module.alerts.sns_topic_arn
}

output "alb_5xx_alarm_name" {
  description = "CloudWatch alarm checked during blue/green traffic shifts"
  value       = module.alerts.alb_5xx_alarm_name
}

output "active_deployment_color" {
  description = "Currently active blue/green deployment slot"
  value       = var.active_deployment_color
}

output "account_id" {
  description = "AWS account ID currently used by the provider"
  value       = data.aws_caller_identity.current.account_id
}

output "caller_arn" {
  description = "AWS caller ARN currently used by the provider"
  value       = data.aws_caller_identity.current.arn
}

output "aws_region" {
  description = "AWS region currently used by the provider"
  value       = data.aws_region.current.name
}

output "name_prefix" {
  description = "Global naming prefix generated for this stack"
  value       = module.naming.default_name
}

output "blue_green_target_groups" {
  description = "ALB target groups for blue/green slots"
  value       = module.alb.target_group_arns
}

output "blue_green_listener_rules" {
  description = "ALB listener rules used by blue/green routing"
  value       = module.alb.listener_rule_arns
}

output "blue_green_ecs_services" {
  description = "ECS service names for blue/green slots"
  value       = module.ecs.service_names
}

output "deployment_state_parameter_name" {
  description = "SSM parameter storing the current active blue/green slot"
  value       = module.app_config.active_deployment_color_parameter_name
}
