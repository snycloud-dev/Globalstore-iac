resource "aws_ecs_cluster" "main" {
  name = "${var.name_prefix}-cluster"

  setting {
    name  = "containerInsights"
    value = "enabled"
  }

  tags = var.tags
}

resource "aws_cloudwatch_log_group" "services" {
  for_each = var.microservices

  name              = "/ecs/${var.name_prefix}/${each.key}"
  retention_in_days = 30

  tags = merge(var.tags, { Service = each.key })
}

resource "aws_ecs_task_definition" "services" {
  for_each = var.microservices

  family                   = "${var.name_prefix}-${each.key}"
  network_mode             = "awsvpc"
  requires_compatibilities = ["FARGATE"]
  cpu                      = tostring(each.value.cpu)
  memory                   = tostring(each.value.memory)
  execution_role_arn       = var.ecs_execution_role_arn
  task_role_arn            = var.ecs_task_role_arn

  container_definitions = jsonencode([
    {
      name      = each.key
      image     = "${var.ecr_repository_urls[each.key]}:${var.container_image_tag}"
      essential = true
      portMappings = [
        {
          containerPort = each.value.container_port
          hostPort      = each.value.container_port
          protocol      = "tcp"
        }
      ]
      environment = [
        { name = "DB_HOST", value = var.db_host },
        { name = "DB_NAME", value = var.db_name },
        { name = "DB_USER", value = var.db_username }
      ]
      secrets = concat(
        [
          { name = "DB_PASSWORD", valueFrom = "${var.db_secret_arn}:password::" }
        ],
        [
          for key, parameter_name in var.operational_parameter_names : {
            name      = upper(replace(key, "-", "_"))
            valueFrom = parameter_name
          }
        ],
        [
          for key in var.app_secret_keys : {
            name      = upper(replace(key, "-", "_"))
            valueFrom = "${var.app_secret_arn}:${key}::"
          }
        ]
      )
      logConfiguration = {
        logDriver = "awslogs"
        options = {
          awslogs-group         = aws_cloudwatch_log_group.services[each.key].name
          awslogs-region        = var.aws_region
          awslogs-stream-prefix = "ecs"
        }
      }
    }
  ])

  tags = merge(var.tags, { Service = each.key })
}

resource "aws_ecs_service" "services" {
  for_each = local.service_slots

  name            = "${var.name_prefix}-${each.value.service_name}-${each.value.slot}"
  cluster         = aws_ecs_cluster.main.id
  task_definition = aws_ecs_task_definition.services[each.value.service_name].arn
  desired_count   = each.value.desired_count
  launch_type     = "FARGATE"

  deployment_circuit_breaker {
    enable   = true
    rollback = true
  }

  network_configuration {
    subnets          = var.private_subnet_ids
    security_groups  = [var.ecs_sg_id]
    assign_public_ip = false
  }

  load_balancer {
    target_group_arn = var.target_group_arns[each.key]
    container_name   = each.value.service_name
    container_port   = each.value.container_port
  }

  # script/ecs-blue-green.sh owns the running revision of each slot, and
  # autoscaling owns its task count.
  lifecycle {
    ignore_changes = [task_definition, desired_count]
  }

  tags = merge(var.tags, {
    Service = each.value.service_name
    Slot    = each.value.slot
  })
}

resource "aws_appautoscaling_target" "ecs" {
  for_each = local.service_slots

  max_capacity       = 6
  min_capacity       = each.value.desired_count
  resource_id        = "service/${aws_ecs_cluster.main.name}/${aws_ecs_service.services[each.key].name}"
  scalable_dimension = "ecs:service:DesiredCount"
  service_namespace  = "ecs"
}

resource "aws_appautoscaling_policy" "cpu" {
  for_each = local.service_slots

  name               = "${var.name_prefix}-${each.key}-cpu"
  policy_type        = "TargetTrackingScaling"
  resource_id        = aws_appautoscaling_target.ecs[each.key].resource_id
  scalable_dimension = aws_appautoscaling_target.ecs[each.key].scalable_dimension
  service_namespace  = aws_appautoscaling_target.ecs[each.key].service_namespace

  target_tracking_scaling_policy_configuration {
    target_value = 60

    predefined_metric_specification {
      predefined_metric_type = "ECSServiceAverageCPUUtilization"
    }

    scale_in_cooldown  = 60
    scale_out_cooldown = 60
  }
}
locals {
  deployment_slots = ["blue", "green"]
  service_slots = merge([
    for service_name, service in var.microservices : {
      for slot in local.deployment_slots : "${service_name}-${slot}" => {
        service_name   = service_name
        slot           = slot
        container_port = service.container_port
        cpu            = service.cpu
        memory         = service.memory
        desired_count  = slot == var.active_color ? service.desired_count : var.standby_desired_count
      }
    }
  ]...)
}
