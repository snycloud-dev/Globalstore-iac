variable "name_prefix" { type = string }
variable "tags" { type = map(string) }

variable "app_secrets" {
  type      = map(string)
  sensitive = true
}

variable "operational_parameters" {
  type = map(string)
}

variable "active_deployment_color" { type = string }
