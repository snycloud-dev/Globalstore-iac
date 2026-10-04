output "app_secret_arn" { value = aws_secretsmanager_secret.app.arn }
output "app_secret_name" { value = aws_secretsmanager_secret.app.name }
output "app_secret_keys" { value = keys(var.app_secrets) }
output "active_deployment_color_parameter_name" { value = aws_ssm_parameter.active_deployment_color.name }
output "operational_parameter_names" { value = { for k, v in aws_ssm_parameter.operational : k => v.name } }
output "operational_parameter_arns" { value = { for k, v in aws_ssm_parameter.operational : k => v.arn } }
