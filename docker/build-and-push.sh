#!/usr/bin/env bash
# Build and push the three Globalstore microservice images to ECR.
#
# Usage:
#   ./build-and-push.sh -r ap-south-1 -t v1.0.0
#   ./build-and-push.sh -r ap-south-1 -t latest \
#     -p 123456789012.dkr.ecr.ap-south-1.amazonaws.com/gst-glo-dev-edge-01
#
set -euo pipefail

REGION=""
TAG="latest"
REPO_PREFIX=""
SERVICES=(catalog cart checkout)

usage() {
  cat <<USAGE
Usage: $0 -r <aws-region> [-t <tag>] [-p <repo-prefix>]

  -r REGION       AWS region (required)
  -t TAG          Image tag to build/push (default: latest)
  -p PREFIX       ECR repo URL prefix; if omitted, read from terraform output
USAGE
  exit 1
}

while getopts "r:t:p:h" opt; do
  case $opt in
    r) REGION="$OPTARG" ;;
    t) TAG="$OPTARG" ;;
    p) REPO_PREFIX="$OPTARG" ;;
    h|*) usage ;;
  esac
done
[ -z "$REGION" ] && usage

SCRIPT_DIR="$( cd "$( dirname "${BASH_SOURCE[0]}" )" && pwd )"
REPO_ROOT="$( cd "$SCRIPT_DIR/.." && pwd )"

if [ -n "$REPO_PREFIX" ]; then
  declare -A REPO_URLS
  for svc in "${SERVICES[@]}"; do REPO_URLS[$svc]="${REPO_PREFIX}-${svc}"; done
  ACCOUNT_ID="${REPO_PREFIX%%.*}"
else
  echo "Reading ECR repository URLs from terraform output..."
  pushd "$REPO_ROOT" >/dev/null
  RAW=$(terraform output -json ecr_repositories)
  popd >/dev/null
  declare -A REPO_URLS
  for svc in "${SERVICES[@]}"; do
    REPO_URLS[$svc]=$(echo "$RAW" | jq -r --arg k "$svc" '.[$k]')
  done
  ACCOUNT_ID=$(aws sts get-caller-identity --query Account --output text)
fi

REGISTRY="${ACCOUNT_ID}.dkr.ecr.${REGION}.amazonaws.com"

echo "Logging in to ECR at ${REGISTRY}..."
aws ecr get-login-password --region "$REGION" \
  | docker login --username AWS --password-stdin "$REGISTRY"

for svc in "${SERVICES[@]}"; do
  REPO_URL="${REPO_URLS[$svc]:-}"
  if [ -z "$REPO_URL" ] || [ "$REPO_URL" = "null" ]; then
    echo "WARN: no repository URL for service '$svc', skipping."
    continue
  fi
  CTX="${SCRIPT_DIR}/services/${svc}"
  DF="${CTX}/gst-glo-dev-${svc}.Dockerfile"
  IMAGE="${REPO_URL}:${TAG}"

  echo
  echo "===== [$svc] building $IMAGE ====="
  docker build -t "$IMAGE" -f "$DF" "$CTX"

  echo "===== [$svc] pushing $IMAGE ====="
  docker push "$IMAGE"
done

echo
echo "All images pushed with tag '${TAG}'."
echo "Next: redeploy ECS services, e.g.:"
echo "  terraform apply -var container_image_tag=${TAG}"
