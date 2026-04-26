variable "name_prefix" { type = string }
variable "tags" { type = map(string) }
variable "vpc_cidr" { type = string }
variable "public_subnet_cidrs" { type = list(string) }
variable "private_subnet_cidrs" { type = list(string) }
variable "nat_gateway_count" { type = number }
