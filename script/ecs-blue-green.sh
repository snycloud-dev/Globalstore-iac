#!/usr/bin/env bash
# Blue/green release steps for the Globalstore ECS services.
# Used by jenkins/build_deploy_test.groovy and jenkins/build_rollback.groovy.
# Run from anywhere after `terraform init` and workspace selection.
#
# A release only touches the standby slot. The live slot keeps its task
# definition revision, so rollback is a traffic change, not a redeploy.
#
# Usage:
#   ./ecs-blue-green.sh -r ap-south-1 active
#   ./ecs-blue-green.sh -r ap-south-1 status
#   ./ecs-blue-green.sh -r ap-south-1 deploy green latest
#   ./ecs-blue-green.sh -r ap-south-1 smoke green
#   ./ecs-blue-green.sh -r ap-south-1 shift green 10,50,100 60
#   ./ecs-blue-green.sh -r ap-south-1 record green
#   ./ecs-blue-green.sh -r ap-south-1 rollback
#
set -euo pipefail

# Stops Git Bash on Windows rewriting SSM parameter names that start with /.
export MSYS_NO_PATHCONV=1

REGION=""
SERVICES_RAW="catalog,cart,checkout"
TF_BIN="${TF_BIN:-terraform}"
SLOT_HEADER="X-Deployment-Slot"
OUTPUTS=""

usage() {
  cat <<USAGE
Usage: $0 -r <aws-region> [-s <service1,service2,...>] <command>

  active                         Print the active colour (empty before the first deploy)
  status                         Print each slot's task counts and revision
  deploy <colour> <image-tag>    Deploy an image to a slot and scale it to match live
  smoke <colour>                 Test a slot through the ALB, before it takes traffic
  shift <colour> <steps> <soak>  Move traffic in steps such as 10,50,100, soak seconds per step
  record <colour>                Save the active colour in SSM
  rollback                       Return all traffic to the other slot

Set BASE_URL to override http://<alb_dns_name> and TF_BIN to choose the terraform binary.
USAGE
  exit 1
}

die() {
  echo "ERROR: $*" >&2
  exit 1
}

other_colour() {
  case "$1" in
    blue) echo green ;;
    green) echo blue ;;
    *) die "colour must be blue or green, got '$1'" ;;
  esac
}

tf_value() {
  echo "$OUTPUTS" | jq -r --arg o "$1" '.[$o].value // empty'
}

tf_map_value() {
  echo "$OUTPUTS" | jq -r --arg o "$1" --arg k "$2" '.[$o].value[$k] // empty'
}

require() {
  [ -n "$2" ] || die "no terraform output for $1"
  echo "$2"
}

ecs_service() {
  require "$1-$2" "$(tf_map_value blue_green_ecs_services "$1-$2")"
}

cluster_name() {
  local prefix
  prefix=$(require name_prefix "$(tf_value name_prefix)")
  echo "${prefix}-cluster"
}

service_field() {
  aws ecs describe-services --cluster "$(cluster_name)" --services "$1" --region "$REGION" \
    --query "services[0].$2" --output text
}

read_active() {
  local parameter
  parameter=$(tf_value deployment_state_parameter_name)
  [ -n "$parameter" ] || return 0
  aws ssm get-parameter --name "$parameter" --region "$REGION" \
    --query 'Parameter.Value' --output text
}

require_active() {
  local active
  active=$(read_active)
  [ -n "$active" ] || die "no active slot found. Has this environment been deployed?"
  echo "$active"
}

# True when every service in the slot has at least one running task.
slot_running() {
  local svc running
  for svc in "${SERVICES[@]}"; do
    running=$(service_field "$(ecs_service "$svc" "$1")" runningCount)
    [ "$running" -gt 0 ] || return 1
  done
}

# Matches the other slot's task count, so the slot can carry full traffic.
target_count() {
  local svc="$1" colour="$2" own reference
  own=$(service_field "$(ecs_service "$svc" "$colour")" desiredCount)
  reference=$(service_field "$(ecs_service "$svc" "$(other_colour "$colour")")" desiredCount)
  [ "$reference" -gt "$own" ] && own="$reference"
  [ "$own" -gt 0 ] || own=1
  echo "$own"
}

# Raises the autoscaling floor as well, or scale-in would undo the new count.
set_capacity() {
  local service="$1" count="$2"
  aws application-autoscaling register-scalable-target \
    --service-namespace ecs \
    --scalable-dimension ecs:service:DesiredCount \
    --resource-id "service/$(cluster_name)/${service}" \
    --min-capacity "$count" \
    --region "$REGION" >/dev/null
}

# New revision from the family's latest, so Terraform's config changes carry over.
register_revision() {
  local family="$1" image="$2" definition
  definition=$(aws ecs describe-task-definition --task-definition "$family" --region "$REGION" \
    --query taskDefinition --output json \
    | jq -c --arg image "$image" '{
        family, taskRoleArn, executionRoleArn, networkMode,
        requiresCompatibilities, cpu, memory,
        containerDefinitions: (.containerDefinitions | map(.image = $image))
      }')
  aws ecs register-task-definition --cli-input-json "$definition" --region "$REGION" \
    --query 'taskDefinition.taskDefinitionArn' --output text
}

cmd_active() {
  read_active
}

cmd_status() {
  local svc colour service
  for svc in "${SERVICES[@]}"; do
    for colour in blue green; do
      service=$(ecs_service "$svc" "$colour")
      printf '%s desired=%s running=%s revision=%s\n' "$service" \
        "$(service_field "$service" desiredCount)" \
        "$(service_field "$service" runningCount)" \
        "$(service_field "$service" taskDefinition | sed 's#.*/##')"
    done
  done
}

cmd_deploy() {
  local colour="$1" tag="$2" cluster prefix svc repo digest service revision count
  other_colour "$colour" >/dev/null
  cluster=$(cluster_name)
  prefix=$(tf_value name_prefix)
  declare -A REVISIONS

  for svc in "${SERVICES[@]}"; do
    repo=$(require "ecr_repositories[$svc]" "$(tf_map_value ecr_repositories "$svc")")
    # Pin the digest, so a later push to the same tag cannot change this slot.
    digest=$(aws ecr describe-images --repository-name "${repo#*/}" --image-ids imageTag="$tag" \
      --region "$REGION" --query 'imageDetails[0].imageDigest' --output text 2>/dev/null) \
      || die "image ${repo}:${tag} does not exist"
    [[ "$digest" == sha256:* ]] || die "image ${repo}:${tag} does not exist"

    service=$(ecs_service "$svc" "$colour")
    count=$(target_count "$svc" "$colour")
    revision=$(register_revision "${prefix}-${svc}" "${repo}@${digest}")
    REVISIONS[$svc]="$revision"

    echo "===== [$svc] deploying ${tag} (${digest}) to ${service}, ${count} task(s) ====="
    set_capacity "$service" "$count"
    aws ecs update-service --cluster "$cluster" --service "$service" \
      --task-definition "$revision" --desired-count "$count" \
      --region "$REGION" --query 'service.serviceName' --output text
  done

  for svc in "${SERVICES[@]}"; do
    service=$(ecs_service "$svc" "$colour")
    aws ecs wait services-stable --cluster "$cluster" --services "$service" --region "$REGION"

    # The wait also succeeds after the circuit breaker rolls back, so check what is running.
    local primary state
    read -r primary state < <(aws ecs describe-services --cluster "$cluster" --services "$service" \
      --region "$REGION" --output text \
      --query 'services[0].deployments[?status==`PRIMARY`]|[0].[taskDefinition,rolloutState]')
    if [ "$primary" != "${REVISIONS[$svc]}" ] || [ "$state" = "FAILED" ]; then
      die "${service} did not stay on ${REVISIONS[$svc]}. The deployment failed or was rolled back."
    fi
  done
  echo "Slot ${colour} is stable on ${tag}."
}

base_url() {
  local alb
  if [ -z "${BASE_URL:-}" ]; then
    alb=$(require alb_dns_name "$(tf_value alb_dns_name)")
    BASE_URL="http://${alb}"
  fi
  echo "$BASE_URL"
}

http_code() {
  curl -s -o /dev/null -w '%{http_code}' --max-time 5 "$@" || true
}

cmd_smoke() {
  local colour="$1" url svc attempt code
  other_colour "$colour" >/dev/null
  url=$(base_url)
  for svc in "${SERVICES[@]}"; do
    for attempt in 1 2 3 4 5 6 7 8 9 10 11 12; do
      code=$(http_code -H "${SLOT_HEADER}: ${colour}" "${url}/${svc}/")
      [ "$code" = "200" ] && break
      echo "[$svc] ${colour} returned ${code}, attempt ${attempt} of 12"
      [ "$attempt" = "12" ] && die "smoke test failed for ${svc} on slot ${colour}"
      sleep 5
    done
    echo "[$svc] ${colour} OK"
  done
}

set_traffic() {
  local target="$1" weight="$2" blue_weight green_weight svc rule blue_tg green_tg
  if [ "$target" = "blue" ]; then
    blue_weight="$weight"; green_weight=$((100 - weight))
  else
    green_weight="$weight"; blue_weight=$((100 - weight))
  fi

  for svc in "${SERVICES[@]}"; do
    rule=$(require "rule $svc" "$(tf_map_value blue_green_listener_rules "$svc")")
    blue_tg=$(require "$svc-blue" "$(tf_map_value blue_green_target_groups "$svc-blue")")
    green_tg=$(require "$svc-green" "$(tf_map_value blue_green_target_groups "$svc-green")")
    aws elbv2 modify-rule --rule-arn "$rule" --region "$REGION" \
      --actions "Type=forward,ForwardConfig={TargetGroups=[{TargetGroupArn=${blue_tg},Weight=${blue_weight}},{TargetGroupArn=${green_tg},Weight=${green_weight}}]}" \
      --query 'Rules[0].RuleArn' --output text >/dev/null
  done
  echo "Traffic: blue ${blue_weight}, green ${green_weight}"
}

alarm_state() {
  local name
  name=$(tf_value alb_5xx_alarm_name)
  [ -n "$name" ] || return 0
  aws cloudwatch describe-alarms --alarm-names "$name" --region "$REGION" \
    --query 'MetricAlarms[0].StateValue' --output text
}

# Checks the public paths and, unless it was already firing, the 5xx alarm.
traffic_healthy() {
  local check_alarm="$1" url svc code
  url=$(base_url)
  for svc in "${SERVICES[@]}"; do
    code=$(http_code "${url}/${svc}/")
    if [ "$code" != "200" ]; then
      echo "[$svc] public path returned ${code}"
      return 1
    fi
  done
  if [ "$check_alarm" = "true" ] && [ "$(alarm_state)" = "ALARM" ]; then
    echo "The ALB 5xx alarm is firing"
    return 1
  fi
}

cmd_shift() {
  local target="$1" steps="$2" soak="$3" source check_alarm weight active
  source=$(other_colour "$target")
  active=$(require_active)
  [ "$target" != "$active" ] || die "${target} is already the active slot"
  [[ "$soak" =~ ^[0-9]+$ ]] || die "soak must be a number of seconds, got '$soak'"
  [[ "$steps" =~ ^([0-9]+,)*100$ ]] || die "steps must be a comma list ending in 100, got '$steps'"

  # Nothing to protect on a first deploy, and a gradual shift would fail its checks.
  if ! slot_running "$source"; then
    echo "Slot ${source} has no running tasks, so moving all traffic at once."
    steps=100
  fi

  check_alarm=true
  if [ "$(alarm_state)" = "ALARM" ]; then
    echo "WARN: the 5xx alarm was already firing, so it is not used for this shift."
    check_alarm=false
  fi

  IFS=',' read -r -a WEIGHTS <<< "$steps"
  for weight in "${WEIGHTS[@]}"; do
    [ "$weight" -le 100 ] || die "weight ${weight} is over 100"
    set_traffic "$target" "$weight"
    [ "$soak" -gt 0 ] || continue
    sleep "$soak"
    if ! traffic_healthy "$check_alarm"; then
      set_traffic "$source" 100
      die "health check failed at ${weight}%. Traffic was returned to ${source}."
    fi
  done
}

cmd_record() {
  local colour="$1" parameter
  other_colour "$colour" >/dev/null
  parameter=$(require deployment_state_parameter_name "$(tf_value deployment_state_parameter_name)")
  aws ssm put-parameter --name "$parameter" --value "$colour" --type String --overwrite \
    --region "$REGION" >/dev/null
  echo "Active slot recorded: ${colour}"
}

cmd_rollback() {
  local active target cluster svc service count
  active=$(require_active)
  target=$(other_colour "$active")
  cluster=$(cluster_name)
  echo "Rolling back from ${active} to ${target}."

  # After a Terraform apply the old slot may be back at its standby size.
  for svc in "${SERVICES[@]}"; do
    service=$(ecs_service "$svc" "$target")
    count=$(target_count "$svc" "$target")
    set_capacity "$service" "$count"
    aws ecs update-service --cluster "$cluster" --service "$service" --desired-count "$count" \
      --region "$REGION" --query 'service.serviceName' --output text
  done
  for svc in "${SERVICES[@]}"; do
    aws ecs wait services-stable --cluster "$cluster" --services "$(ecs_service "$svc" "$target")" \
      --region "$REGION"
  done

  slot_running "$target" || die "slot ${target} has no running tasks, so there is nothing to roll back to"
  cmd_smoke "$target"
  cmd_shift "$target" 100 0
  cmd_record "$target"
}

while getopts "r:s:h" opt; do
  case $opt in
    r) REGION="$OPTARG" ;;
    s) SERVICES_RAW="$OPTARG" ;;
    h|*) usage ;;
  esac
done
shift $((OPTIND - 1))
[ -n "$REGION" ] && [ $# -ge 1 ] || usage

IFS=',' read -r -a SERVICES <<< "$SERVICES_RAW"
SCRIPT_DIR="$( cd "$( dirname "${BASH_SOURCE[0]}" )" && pwd )"
REPO_ROOT="$( cd "$SCRIPT_DIR/.." && pwd )"
OUTPUTS=$(cd "$REPO_ROOT" && "$TF_BIN" output -json)

COMMAND="$1"
shift
case "$COMMAND:$#" in
  active:0) cmd_active ;;
  status:0) cmd_status ;;
  deploy:2) cmd_deploy "$@" ;;
  smoke:1) cmd_smoke "$@" ;;
  shift:3) cmd_shift "$@" ;;
  record:1) cmd_record "$@" ;;
  rollback:0) cmd_rollback ;;
  *) usage ;;
esac
