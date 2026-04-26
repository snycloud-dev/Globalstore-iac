project_name         = "Globalstore"
environment          = "production"
org_code             = "gst"
platform_code        = "glo"
environment_code     = "prod"
stack_code           = "edge"
name_instance_number = 1

aws_region           = "ap-south-1"
app_domain_name      = "store.example.com"
enable_custom_domain = false
route53_zone_id      = "Z123456789EXAMPLE"
alarm_email          = "platform-alerts@example.com"

github_repo   = "your-org/globalstore"
github_branch = "main"

active_deployment_color = "blue"
standby_desired_count   = 2
