variable "aws_region" {
  type    = string
  default = "us-east-1"
}

variable "project_name" {
  type    = string
  default = "globalstore"
}

variable "state_bucket" {
  type    = string
  default = "store-billing-data"
}

variable "lock_table" {
  type    = string
  default = "dev"
}
