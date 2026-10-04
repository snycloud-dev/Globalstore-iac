variable "org_code" {
  description = "Short organization or business code used in names"
  type        = string
}

variable "platform_code" {
  description = "Short platform or application code used in names"
  type        = string
}

variable "environment_code" {
  description = "Short environment code such as dev, stage, or prod"
  type        = string
}

variable "stack_code" {
  description = "Short code representing the stack or workload grouping"
  type        = string
}

variable "instance_number" {
  description = "Two-digit instance number seed for resource prefixes"
  type        = number
  default     = 1
}

variable "zone" {
  description = "Optional zone or color suffix segment"
  type        = string
  default     = ""
}

variable "suffix" {
  description = "Optional suffix segment"
  type        = string
  default     = ""
}

variable "extra_tags" {
  description = "Additional tags to merge into the naming output"
  type        = map(string)
  default     = {}
}
