variable "aws_region" {
  description = "AWS region to deploy to"
  type        = string
  default     = "ap-south-1"
}

variable "project_name" {
  description = "Project name prefix for all resources"
  type        = string
  default     = "Globalstore"
}

variable "current_version" {
  description = "Version tag applied through the AWS provider default tags"
  type        = string
  default     = "1.0.0"
}

variable "org_code" {
  description = "Short organization code for naming"
  type        = string
  default     = "glo"
}

variable "platform_code" {
  description = "Short platform code for naming"
  type        = string
  default     = "shop"
}

variable "environment_code" {
  description = "Short environment code for naming"
  type        = string
  default     = "stage"
}

variable "stack_code" {
  description = "Short stack code for naming"
  type        = string
  default     = "core"
}

variable "name_instance_number" {
  description = "Instance number used in the naming convention"
  type        = number
  default     = 1
}

variable "environment" {
  description = "Environment name"
  type        = string
  default     = "prod"
}

variable "vpc_cidr" {
  description = "VPC CIDR block"
  type        = string
  default     = "10.10.0.0/16"
}

variable "public_subnet_cidrs" {
  description = "CIDR blocks for public subnets"
  type        = list(string)
  default     = ["10.10.0.0/24", "10.10.1.0/24"]
}

variable "private_subnet_cidrs" {
  description = "CIDR blocks for private subnets"
  type        = list(string)
  default     = ["10.10.10.0/24", "10.10.11.0/24"]
}

variable "nat_gateway_count" {
  description = "Number of NAT gateways to create for private subnet egress"
  type        = number
  default     = 2
}

variable "db_instance_class" {
  description = "RDS instance class"
  type        = string
  default     = "db.t3.medium"
}

variable "db_allocated_storage" {
  description = "RDS allocated storage (GB)"
  type        = number
  default     = 50
}

variable "db_multi_az" {
  description = "Whether the RDS instance should use Multi-AZ deployment"
  type        = bool
  default     = true
}

variable "db_backup_retention_period" {
  description = "Number of days to retain automated DB backups"
  type        = number
  default     = 7
}

variable "db_username" {
  description = "RDS master username"
  type        = string
  default     = "globalstore_admin"
}

variable "db_name" {
  description = "RDS database name"
  type        = string
  default     = "globalstore"
}

variable "db_engine_version" {
  description = "RDS PostgreSQL engine version. Use the major version only (e.g. \"15\") so RDS picks a currently supported minor; auto_minor_version_upgrade keeps it current."
  type        = string
  default     = "15"
}

variable "github_connection_arn" {
  description = "CodeStar connection ARN for GitHub"
  type        = string
  default     = ""
}

variable "github_repo" {
  description = "GitHub repo in the form owner/repo"
  type        = string
  default     = ""
}

variable "github_branch" {
  description = "GitHub branch to track"
  type        = string
  default     = "main"
}

variable "microservices" {
  description = "Map of microservice definitions"
  type = map(object({
    container_port = number
    cpu            = number
    memory         = number
    desired_count  = number
  }))

  default = {
    catalog = {
      container_port = 8080
      cpu            = 256
      memory         = 512
      desired_count  = 2
    }
    cart = {
      container_port = 8081
      cpu            = 256
      memory         = 512
      desired_count  = 2
    }
    checkout = {
      container_port = 8082
      cpu            = 256
      memory         = 512
      desired_count  = 2
    }
  }
}

variable "container_image_tag" {
  description = "Image tag in the Terraform-managed task definition revision. Releases replace it with the tag's pinned digest through script/ecs-blue-green.sh."
  type        = string
  default     = "latest"
}

variable "active_deployment_color" {
  description = "Which deployment slot currently serves production traffic. Only used on first creation: after that, pass the SSM value with -var, as Jenkins does, or an apply moves traffic back."
  type        = string
  default     = "blue"

  validation {
    condition     = contains(["blue", "green"], var.active_deployment_color)
    error_message = "active_deployment_color must be either blue or green."
  }
}

variable "standby_desired_count" {
  description = "Desired task count for the inactive blue/green slot"
  type        = number
  default     = 0
}

variable "enable_custom_domain" {
  description = "Enable Route53 alias records and ACM certificate validation for the ALB"
  type        = bool
  default     = false
}

variable "route53_zone_id" {
  description = "Route53 hosted zone ID"
  type        = string
  default     = ""
}

variable "app_domain_name" {
  description = "Fully-qualified domain name for the ALB"
  type        = string
  default     = ""
}

variable "alarm_email" {
  description = "Email address to receive SNS alarm notifications"
  type        = string
}

variable "app_secrets" {
  description = "Sensitive application credentials and keys stored in AWS Secrets Manager as a single JSON secret"
  type        = map(string)
  sensitive   = true
  default     = {}
}

variable "app_operational_parameters" {
  description = "Non-secret operational values stored in AWS SSM Parameter Store"
  type        = map(string)
  default     = {}
}
