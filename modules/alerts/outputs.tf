output "sns_topic_arn" { value = aws_sns_topic.ecs_task_failure_sns.arn }
output "alb_5xx_alarm_name" { value = aws_cloudwatch_metric_alarm.alb_5xx.alarm_name }
