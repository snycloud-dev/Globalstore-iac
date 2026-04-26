resource "aws_cloudwatch_metric_alarm" "alb_5xx" {
  alarm_name          = "${var.name_prefix}-alb-5xx"
  comparison_operator = "GreaterThanOrEqualToThreshold"
  evaluation_periods  = 1
  metric_name         = "HTTPCode_ELB_5XX_Count"
  namespace           = "AWS/ApplicationELB"
  period              = 300
  statistic           = "Sum"
  threshold           = 10

  dimensions = {
    LoadBalancer = var.alb_arn_suffix
  }

  alarm_actions = [aws_sns_topic.ecs_task_failure_sns.arn]
  ok_actions    = [aws_sns_topic.ecs_task_failure_sns.arn]

  tags = var.tags
}

resource "aws_cloudwatch_event_rule" "aci_task_failure" {
  name        = "${var.name_prefix}-ecs-task-failure"
  description = "Publishes an SNS notification when an ECS task stops in the application cluster."

  event_pattern = jsonencode({
    source      = ["aws.ecs"]
    detail-type = ["ECS Task State Change"]
    detail = {
      clusterArn = [var.ecs_cluster_arn]
      lastStatus = ["STOPPED"]
    }
  })

  tags = var.tags
}

resource "aws_cloudwatch_event_target" "send_task_failure_to_sns" {
  rule      = aws_cloudwatch_event_rule.aci_task_failure.name
  target_id = "sns_send"
  arn       = aws_sns_topic.ecs_task_failure_sns.arn

  input_transformer {
    input_paths = {
      REGION            = "$.region"
      EVENT_TIME        = "$.time"
      CLUSTER_ARN       = "$.detail.clusterArn"
      TASK_ARN          = "$.detail.taskArn"
      GROUP             = "$.detail.group"
      LAST_STATUS       = "$.detail.lastStatus"
      DESIRED_STATUS    = "$.detail.desiredStatus"
      STOP_CODE         = "$.detail.stopCode"
      STOPPED_REASON    = "$.detail.stoppedReason"
      LAUNCH_TYPE       = "$.detail.launchType"
      AVAILABILITY_ZONE = "$.detail.availabilityZone"
      CONTAINER_NAME    = "$.detail.containers[0].name"
      EXIT_CODE         = "$.detail.containers[0].exitCode"
      CONTAINER_REASON  = "$.detail.containers[0].reason"
      IMAGE             = "$.detail.containers[0].image"
    }

    input_template = <<EOT
      {
        "Title": "ECS task stopped",
        "Time": "<EVENT_TIME>",
        "Region": "<REGION>",
        "ClusterArn": "<CLUSTER_ARN>",
        "TaskArn": "<TASK_ARN>",
        "Group": "<GROUP>",
        "LaunchType": "<LAUNCH_TYPE>",
        "AvailabilityZone": "<AVAILABILITY_ZONE>",
        "LastStatus": "<LAST_STATUS>",
        "DesiredStatus": "<DESIRED_STATUS>",
        "StopCode": "<STOP_CODE>",
        "StoppedReason": "<STOPPED_REASON>",
        "ContainerName": "<CONTAINER_NAME>",
        "ExitCode": "<EXIT_CODE>",
        "ContainerReason": "<CONTAINER_REASON>",
        "Image": "<IMAGE>"
      }
    EOT
  }
}
