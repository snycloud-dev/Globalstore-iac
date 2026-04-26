project_name         = "Globalstore"
environment          = "development"
org_code             = "gst"
platform_code        = "glo"
environment_code     = "dev"
stack_code           = "edge"
name_instance_number = 1

aws_region = "ap-south-1"
#app_domain_name      = "store-dev.example.com"
enable_custom_domain = false
#route53_zone_id = "Z123456789EXAMPLE"
alarm_email = "sandhiyacloudwork@gmail.com"

microservices = {
  cart = {
    cpu            = 256
    memory         = 512
    container_port = 8081
    desired_count  = 2
  }
  catalog = {
    cpu            = 256
    memory         = 512
    container_port = 8080
    desired_count  = 2
  }
  checkout = {
    cpu            = 256
    memory         = 512
    container_port = 8082
    desired_count  = 2
  }
}

vpc_cidr = "10.0.0.0/16"

public_subnet_cidrs = [
  "10.0.1.0/24",
  "10.0.2.0/24"
]

private_subnet_cidrs = [
  "10.0.3.0/24",
  "10.0.4.0/24"
]

nat_gateway_count = 1

db_engine_version          = "15.12"
db_instance_class          = "db.t3.micro"
db_allocated_storage       = 20
db_multi_az                = false
db_backup_retention_period = 1

github_repo   = "your-org/globalstore"
github_branch = "develop"

active_deployment_color = "blue"
standby_desired_count   = 1
