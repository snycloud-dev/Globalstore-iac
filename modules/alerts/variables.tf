variable "name_prefix" { type = string }
variable "tags" { type = map(string) }
variable "alarm_email" { type = string }
variable "alb_arn_suffix" { type = string }
variable "ecs_cluster_arn" { type = string }
