resource "aws_secretsmanager_secret" "app" {
  name_prefix = "${var.name_prefix}-app-config-"
  description = "Primary application secret store for credentials and keys."

  tags = var.tags
}

resource "aws_secretsmanager_secret_version" "app" {
  secret_id     = aws_secretsmanager_secret.app.id
  secret_string = jsonencode(var.app_secrets)
}

resource "aws_ssm_parameter" "operational" {
  for_each = var.operational_parameters

  name  = "/${var.name_prefix}/app-config/${each.key}"
  type  = "String"
  value = each.value

  tags = var.tags
}

resource "aws_ssm_parameter" "active_deployment_color" {
  name  = "/${var.name_prefix}/deployment/active-color"
  type  = "String"
  value = var.active_deployment_color

  lifecycle {
    ignore_changes = [value]
  }

  tags = var.tags
}
