# AWS → Azure resource mapping

Reference for porting the Globalstore Terraform stack (currently AWS:
VPC + ECS Fargate + ALB + RDS + Secrets Manager/SSM + ECR, see
`doc/ARCHITECTURE.md`) to an equivalent Azure workflow. This is a
planning reference, not applied code — nothing in `main.tf` / `modules/`
has been changed.

## 1. Resource-by-resource mapping

| Area | AWS resource (this repo) | Azure equivalent | Notes |
|------|---------------------------|-------------------|-------|
| Networking | `aws_vpc` | Virtual Network (VNet) | 1:1. |
| Networking | `aws_subnet` (public/private) | Subnet | Azure subnets aren't inherently public/private; "public" just means it has a resource with a Public IP attached (LB, NAT GW). |
| Networking | `aws_internet_gateway` | *(none needed)* | Azure has no explicit IGW resource — outbound/inbound internet access comes from attaching a Public IP to a Load Balancer/NAT Gateway/VM directly. |
| Networking | `aws_nat_gateway` + `aws_eip` | NAT Gateway + Public IP (`azurerm_nat_gateway` + `azurerm_public_ip`) | 1:1, associated to a subnet instead of a route table entry. |
| Networking | `aws_route_table` / `aws_route_table_association` | Route Table (`azurerm_route_table` + `azurerm_subnet_route_table_association`) | 1:1; Azure has system routes by default so fewer explicit routes are usually needed. |
| Networking | `aws_security_group` (`modules/security`) | Network Security Group (NSG) | 1:1 concept; Azure NSGs attach to subnets *or* NICs (this repo's per-tier SGs map best to per-subnet NSGs). |
| Compute | `aws_ecs_cluster` (Fargate) | Azure Container Apps Environment, **or** AKS cluster, **or** ACI directly | See §2 — Container Apps is the closest serverless-container analog to Fargate. |
| Compute | `aws_ecs_task_definition` | Container App container spec / revision template | CPU/memory/image/env/secrets map directly. |
| Compute | `aws_ecs_service` (blue/green slots) | Container App **revisions** with traffic weighting | Container Apps has native multi-revision traffic splitting — the blue/green pattern here (2 ECS services + ALB weighted forward) collapses into one Container App with revision-level traffic weights. |
| Compute | `aws_appautoscaling_target` / `_policy` (CPU target tracking) | Container Apps scale rules (KEDA `cpu`/`http` rules) or AKS HPA | Same target-tracking concept, different config surface. |
| Edge | `aws_lb` (ALB) + `aws_lb_target_group` + `aws_lb_listener_rule` (path-based, weighted) | Application Gateway (path-based routing + backend pools + weighted rules via Application Gateway or Front Door) | If moving compute to Container Apps, its built-in ingress + revision traffic-split can replace much of this layer; Application Gateway is still the right choice if you keep a shared edge for multiple compute backends. |
| Edge/TLS | `aws_acm_certificate` + `_validation` | Azure Key Vault certificate + Application Gateway TLS termination, or an Azure managed certificate on Container Apps/App Service | No exact ACM equivalent; Key Vault + App Gateway is the closest managed-cert flow. |
| DNS | Route 53 (`route53_zone_id`, currently commented resources) | Azure DNS (`azurerm_dns_zone` / `azurerm_dns_a_record`) | 1:1. |
| Registry | `aws_ecr_repository` (`modules/ecr`) | Azure Container Registry (ACR) | 1:1; ACR also does vulnerability scanning like ECR's `scan_on_push`. |
| Data | `aws_db_instance` (RDS PostgreSQL, Multi-AZ) | Azure Database for PostgreSQL — Flexible Server (zone-redundant HA) | 1:1 engine; "Multi-AZ" → "zone-redundant HA" flag. |
| Data | `aws_db_subnet_group` | Delegated subnet + Private DNS zone for the Flexible Server | Azure requires a delegated subnet + a private DNS zone link instead of a subnet group resource. |
| Secrets | `aws_secretsmanager_secret` (`modules/app_config`, `modules/rds`) | Azure Key Vault secret | 1:1; Container Apps/AKS both support mounting Key Vault secrets via CSI driver or secret refs. |
| Config | `aws_ssm_parameter` (non-secret operational params) | Azure App Configuration | Closest managed key-value store; Key Vault also works but App Configuration is the non-secret analog. |
| IAM | `aws_iam_role` + `aws_iam_role_policy_attachment` (`modules/iam_ecs`) | Managed Identity (system- or user-assigned) + Azure RBAC role assignment | Concept maps directly: task execution/task role → one managed identity per Container App, with `Key Vault Secrets User` / ACR pull roles assigned via `azurerm_role_assignment`. |
| Observability | CloudWatch Logs (`aws_cloudwatch_log_group`) | Log Analytics workspace | Container Apps/AKS stream logs to Log Analytics by default. |
| Observability | `aws_cloudwatch_metric_alarm` | Azure Monitor **metric alert** (`azurerm_monitor_metric_alert`) | 1:1. |
| Observability | `aws_cloudwatch_event_rule`/`_target` (ECS task-stopped → SNS) | Azure Monitor **activity log alert** or Event Grid system topic → Action Group | Closest 1:1 is an Activity Log alert on the container resource's stop/restart event. |
| Notifications | `aws_sns_topic` + email subscription (`modules/alerts`) | Azure Monitor **Action Group** with an email receiver | 1:1; Action Groups are the alert-action primitive Azure Monitor alerts call into. |
| CI/CD registry auth | `aws ecr get-login-password` (docker/build-and-push scripts) | `az acr login` | Same shape, different CLI. |
| Terraform state | S3 bucket (`bootstrap-backend`, `backend.tf`) | Azure Storage Account + Blob Container (`azurerm` backend) | 1:1. |
| Terraform locking | DynamoDB table (`aws_dynamodb_table.tf_lock`) | *(none needed)* | The `azurerm` backend uses a blob lease on the state blob itself for locking — no separate lock table/resource. |

## 2. Compute platform choice

Three Azure options replace ECS Fargate, in order of closeness to what
this repo already does:

1. **Azure Container Apps (ACA)** — recommended. Serverless containers
   like Fargate, built-in ingress + path/weight-based traffic splitting
   across revisions (replaces the ALB blue/green target-group dance
   almost entirely), KEDA-based autoscaling, native Dapr/Key Vault
   integration. Closest match to "3 small stateless microservices behind
   one edge, deployed blue/green."
2. **AKS (Azure Kubernetes Service)** — if the project later needs full
   Kubernetes primitives (custom controllers, service mesh, etc.). Much
   larger surface area than this repo currently needs.
3. **Azure Container Instances (ACI)** — closest raw primitive to a
   single Fargate task, but no built-in service/ingress/autoscaling
   layer; you'd rebuild what ECS Service + ALB already give you for
   free. Not recommended as the primary compute layer here.

## 3. Suggested Azure module layout (mirrors `modules/`)

```
modules-azure/
  networking/     -> VNet, subnets, NAT Gateway, route tables
  security/       -> NSGs
  acr/             -> Azure Container Registry
  postgres/        -> PostgreSQL Flexible Server + private DNS zone
  app_config/      -> Key Vault (secrets) + App Configuration (params)
  identity/        -> Managed identities + role assignments (replaces iam_ecs)
  container_apps/  -> Container Apps Environment + apps + revisions (replaces ecs)
  gateway/         -> Application Gateway or rely on ACA's built-in ingress (replaces alb)
  alerts/          -> Log Analytics + Monitor metric/activity-log alerts + Action Group
```

Naming, tagging, and the environment-per-workspace pattern already in
this repo (`module.naming`, `globalstore-<env>.tfvars`,
`terraform workspace select <env>`) carry over unchanged — only the
`required_providers`/`provider` block changes to `azurerm`, and the
per-module resources change per the table above.

## 4. Suggested Terraform provider/backend skeleton

```hcl
terraform {
  required_providers {
    azurerm = {
      source  = "hashicorp/azurerm"
      version = "~> 3.0"
    }
  }

  backend "azurerm" {
    # supplied per environment via -backend-config, same pattern as
    # this repo's backend-<env>.hcl files
    # resource_group_name  = "..."
    # storage_account_name = "..."
    # container_name       = "tfstate"
    # key                  = "globalstore/<env>/terraform.tfstate"
  }
}

provider "azurerm" {
  features {}
}
```

## 5. What does *not* change

- Terraform workspace-per-environment + tfvars-per-environment pattern.
- The naming module and tagging convention.
- Jenkins as the CI/CD orchestrator — only the AWS CLI calls
  (`aws ecs update-service`, `aws ecr ...`, `aws ssm ...`) get swapped
  for `az` equivalents (`az containerapp update`, `az acr ...`,
  `az appconfig kv ...`).
- The application containers themselves (nginx-served static
  catalog/cart/checkout services) are unchanged — only where they run.
