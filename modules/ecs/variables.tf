variable "name_prefix" { type = string }
variable "tags" { type = map(string) }
variable "aws_region" { type = string }
variable "microservices" {
  type = map(object({
    cpu            = number
    memory         = number
    container_port = number
    desired_count  = number
  }))
}
variable "ecr_repository_urls" { type = map(string) }
variable "private_subnet_ids" { type = list(string) }
variable "ecs_sg_id" { type = string }
variable "target_group_arns" { type = map(string) }
variable "active_color" { type = string }
variable "standby_desired_count" { type = number }
variable "db_host" { type = string }
variable "db_name" { type = string }
variable "db_username" { type = string }
variable "db_secret_arn" { type = string }
variable "ecs_execution_role_arn" { type = string }
variable "ecs_task_role_arn" { type = string }
variable "container_image_tag" { type = string }
variable "app_secret_arn" {
  type    = string
  default = null
}
variable "app_secret_keys" {
  type    = list(string)
  default = []
}
variable "operational_parameter_names" {
  type    = map(string)
  default = {}
}

