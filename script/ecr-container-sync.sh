#!/usr/bin/env bash
# Build and push Globalstore microservice images to ECR.
# Used by the Jenkins pipeline's "ECR container image push" stage; ECS then
# pulls the new image on the next force-new-deployment (handled separately
# by the blue/green deploy stages).
#
# Usage:
#   ./ecr-container-sync.sh -r ap-south-1 -t latest
#   ./ecr-container-sync.sh -r ap-south-1 -t latest -s catalog,cart
#   ./ecr-container-sync.sh -r ap-south-1 -t latest \
#     -p 123456789012.dkr.ecr.ap-south-1.amazonaws.com/gst-glo-dev
#
set -euo pipefail

REGION=""
TAG="latest"
REPO_PREFIX=""
SERVICES_RAW="catalog,cart,checkout"

usage() {
  cat <<USAGE
Usage: $0 -r <aws-region> [-t <tag>] [-s <service1,service2,...>] [-p <repo-prefix>]

  -r REGION       AWS region (required)
  -t TAG          Image tag to build/push (default: latest)
  -s SERVICES     Comma-separated microservice list (default: catalog,cart,checkout)
  -p PREFIX       ECR repo URL prefix; if omitted, read from terraform output
USAGE
  exit 1
}

while getopts "r:t:s:p:h" opt; do
  case $opt in
    r) REGION="$OPTARG" ;;
    t) TAG="$OPTARG" ;;
    s) SERVICES_RAW="$OPTARG" ;;
    p) REPO_PREFIX="$OPTARG" ;;
    h|*) usage ;;
  esac
done
[ -z "$REGION" ] && usage

IFS=',' read -r -a SERVICES <<< "$SERVICES_RAW"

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
  CTX="${REPO_ROOT}/docker/services/${svc}"
  DF="${CTX}/gst-glo-dev-${svc}.Dockerfile"
  IMAGE="${REPO_URL}:${TAG}"

  echo
  echo "===== [$svc] building $IMAGE ====="
  docker build --platform linux/amd64 -t "$IMAGE" -f "$DF" "$CTX"

  echo "===== [$svc] pushing $IMAGE ====="
  docker push "$IMAGE"
done

echo
echo "All images synced to ECR with tag '${TAG}'."
