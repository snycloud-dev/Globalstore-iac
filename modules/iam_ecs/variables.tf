variable "name_prefix" { type = string }
variable "tags" { type = map(string) }
variable "db_secret_arn" { type = string }
variable "app_secret_arn" {
  type    = string
  default = null
}
variable "ssm_parameter_arns" {
  type    = list(string)
  default = []
}
