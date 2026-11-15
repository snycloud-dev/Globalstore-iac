resource "aws_lb" "app" {
  name               = "${var.name_prefix}-alb"
  internal           = false
  load_balancer_type = "application"
  security_groups    = [var.alb_sg_id]
  subnets            = var.public_subnet_ids

  tags = merge(var.tags, { Name = "${var.name_prefix}-alb" })
}

resource "aws_acm_certificate" "main" {
  count             = local.enable_dns_resources ? 1 : 0
  domain_name       = var.domain_name
  validation_method = "DNS"

  tags = merge(var.tags, { Name = "${var.name_prefix}-cert" })
}

#resource "aws_route53_record" "cert_validation" {
#  for_each = local.enable_dns_resources ? {
#    for dvo in aws_acm_certificate.main[0].domain_validation_options : dvo.domain_name => {
#      name   = dvo.resource_record_name
#      type   = dvo.resource_record_type
#      record = dvo.resource_record_value
#    }
#  } : {}
#
#  zone_id = var.route53_zone_id
#  name    = each.value.name
#  type    = each.value.type
#  ttl     = 300
#  records = [each.value.record]
#}

resource "aws_acm_certificate_validation" "main" {
  count           = local.enable_dns_resources ? 1 : 0
  certificate_arn = aws_acm_certificate.main[0].arn
  #  validation_record_fqdns = [for record in aws_route53_record.cert_validation : record.fqdn]
}

resource "aws_lb_listener" "http" {
  load_balancer_arn = aws_lb.app.arn
  port              = 80
  protocol          = "HTTP"

  default_action {
    type = local.enable_dns_resources ? "redirect" : "fixed-response"

    dynamic "redirect" {
      for_each = local.enable_dns_resources ? [1] : []
      content {
        port        = "443"
        protocol    = "HTTPS"
        status_code = "HTTP_301"
      }
    }

    dynamic "fixed_response" {
      for_each = local.enable_dns_resources ? [] : [1]
      content {
        content_type = "text/plain"
        message_body = "Globalstore ALB is up. HTTP mode is active because Route53/ACM is not configured."
        status_code  = "200"
      }
    }
  }
}

resource "aws_lb_listener" "https" {
  count             = local.enable_dns_resources ? 1 : 0
  load_balancer_arn = aws_lb.app.arn
  port              = 443
  protocol          = "HTTPS"
  ssl_policy        = "ELBSecurityPolicy-TLS13-1-2-2021-06"
  certificate_arn   = aws_acm_certificate_validation.main[0].certificate_arn

  default_action {
    type = "fixed-response"
    fixed_response {
      content_type = "text/plain"
      message_body = "Globalstore ALB is up. Configure listeners for services."
      status_code  = "200"
    }
  }
}

resource "aws_lb_target_group" "services" {
  for_each = local.service_slots

  name        = "${var.name_prefix}-${lookup(local.service_abbreviations, each.value.service_name, substr(each.value.service_name, 0, 3))}-${each.value.slot}-tg"
  port        = each.value.container_port
  protocol    = "HTTP"
  vpc_id      = var.vpc_id
  target_type = "ip"

  health_check {
    path                = "/health"
    matcher             = "200"
    interval            = 30
    timeout             = 5
    healthy_threshold   = 2
    unhealthy_threshold = 3
  }

  tags = merge(var.tags, {
    Service = each.value.service_name
    Slot    = each.value.slot
  })
}

resource "aws_lb_listener_rule" "services" {
  for_each = var.microservices

  listener_arn = local.active_listener_arn
  priority     = 100 + index(sort(keys(var.microservices)), each.key)

  action {
    type = "forward"

    forward {
      target_group {
        arn    = aws_lb_target_group.services["${each.key}-blue"].arn
        weight = var.active_color == "blue" ? 100 : 0
      }

      target_group {
        arn    = aws_lb_target_group.services["${each.key}-green"].arn
        weight = var.active_color == "green" ? 100 : 0
      }
    }
  }

  condition {
    path_pattern {
      values = ["/${each.key}/*"]
    }
  }
}

# Reaches one slot directly, so a release can be tested before it takes traffic.
# Priorities sit ahead of the weighted rules above.
resource "aws_lb_listener_rule" "slot_test" {
  for_each = local.service_slots

  listener_arn = local.active_listener_arn
  priority     = 10 + index(sort(keys(local.service_slots)), each.key)

  action {
    type             = "forward"
    target_group_arn = aws_lb_target_group.services[each.key].arn
  }

  condition {
    path_pattern {
      values = ["/${each.value.service_name}/*"]
    }
  }

  condition {
    http_header {
      http_header_name = "X-Deployment-Slot"
      values           = [each.value.slot]
    }
  }
}

#resource "aws_route53_record" "alb_alias" {
#  count   = local.enable_dns_resources ? 1 : 0
#  zone_id = var.route53_zone_id
#  name    = var.domain_name
#  type    = "A"
#
#  alias {
#    name                   = aws_lb.app.dns_name
#    zone_id                = aws_lb.app.zone_id
#    evaluate_target_health = true
#  }
#}

locals {
  deployment_slots = ["blue", "green"]
  service_abbreviations = {
    catalog  = "cat"
    cart     = "crt"
    checkout = "chk"
  }
  enable_dns_resources = var.enable_custom_domain && length(trimspace(var.route53_zone_id)) > 0 && length(trimspace(var.domain_name)) > 0
  active_listener_arn  = local.enable_dns_resources ? aws_lb_listener.https[0].arn : aws_lb_listener.http.arn
  service_slots = merge([
    for service_name, service in var.microservices : {
      for slot in local.deployment_slots : "${service_name}-${slot}" => {
        service_name   = service_name
        slot           = slot
        container_port = service.container_port
      }
    }
  ]...)
}
