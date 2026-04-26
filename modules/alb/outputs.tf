output "alb_dns_name" { value = aws_lb.app.dns_name }
output "alb_arn_suffix" { value = aws_lb.app.arn_suffix }
output "listener_https_arn" { value = local.enable_dns_resources ? aws_lb_listener.https[0].arn : null }
output "target_group_arns" { value = { for k, v in aws_lb_target_group.services : k => v.arn } }
output "domain_name" { value = var.domain_name }
output "listener_rule_arns" { value = { for k, v in aws_lb_listener_rule.services : k => v.arn } }
