# Globalstore — Multi-Tier Microservices Food Ordering Platform (AWS + Terraform)

Globalstore is a small **food ordering** web app split into three
containerised microservices (**catalog**, **cart**, **checkout**) that
run on **AWS ECS Fargate** behind a single **Application Load
Balancer**. This repo provisions the full platform with **Terraform**
and ships the microservice source, Dockerfiles, a local compose stack,
and a build/push helper for **ECR**.

The user flow is: browse the menu on `/catalog/`, review items on
`/cart/`, and pay on `/checkout/`. Cart state is kept in the browser so
the three services stay independently deployable.

See [`doc/ARCHITECTURE.md`](doc/ARCHITECTURE.md) for the architecture
diagram, request flow, and deployment (blue/green) flow.

## What This Deploys

- **Networking**
  - VPC with public and private subnets across **multiple Availability Zones**
  - Internet Gateway and NAT Gateways for outbound private subnet access
  - Route tables and subnet associations
- **Security**
  - Least-privilege Security Groups for ALB, ECS tasks, and RDS
  - IAM roles for ECS tasks and CI/CD
  - Application secrets stored in **AWS Secrets Manager** for secure access by workloads
- **Compute**
  - ECS Fargate cluster and services for containerized microservices
  - Application Load Balancer (ALB) for public ingress
  - Autoscaling for ECS services
  - Blue/green ECS service slots for zero-downtime deployments
- **Storage / Data**
  - RDS PostgreSQL (Multi-AZ)
  - ECR repositories to store container images
- **Observability**
  - CloudWatch Logs for ECS task logs
  - CloudWatch Alarm + SNS notifications for ALB 5xx errors
- **CI/CD**
  - Source code pulled from **GitHub** by **Jenkins**
  - Jenkins builds Docker images, pushes to ECR, deploys to the standby slot, and flips traffic after validation
  - No AWS CodeDeploy, CodeBuild, or CodePipeline services required
- **TLS + DNS**
  - TLS certificates stored and managed in **AWS Certificate Manager (ACM)** with DNS validation
  - Route53 DNS record pointing your domain to the ALB

## Repository Layout

- `backend.tf` - Remote backend configuration (S3 + DynamoDB configured directly for non-interactive `terraform init`)
- `bootstrap-backend/` - Bootstrap Terraform to create the S3 state bucket + DynamoDB lock table
- `versions.tf` - Terraform version and provider constraints
- `variables.tf` - Configurable inputs
- `terraform.tfvars.example` - Example root variables using the Globalstore naming convention
- `globalstore-dev.tfvars` - Example development values
- `globalstore-prod.tfvars` - Example production values
- `deployment-state.tf` - SSM parameter that stores the active blue/green slot
- `main.tf` - Root module wiring
- `outputs.tf` - Outputs
- `modules/` - Terraform modules for networking, security, compute, storage, DNS, and alerting
- `jenkins/` - Jenkins pipeline files for GitHub checkout, ECR image publishing, and ECS deployments
- `docker/services/` - Source (HTML/CSS/JS), nginx config, and Dockerfile for each microservice (`catalog`, `cart`, `checkout`)
- `docker/edge/` - Local reverse proxy config that mirrors ALB path routing for dev
- `docker/docker-compose.yml` - One-command local stack (catalog + cart + checkout + edge)
- `docker/build-and-push.ps1` / `docker/build-and-push.sh` - Build and push all three images to ECR
- `doc/ARCHITECTURE.md` - High-level architecture and request flow

## Remote Backend Setup (S3 + DynamoDB)

First, provision the backend using the bootstrap module:

```bash
cd bootstrap-backend
terraform init
terraform apply -var=\"state_bucket=store-billing-data\" -var=\"lock_table=dev\"
```

The root stack is already configured to use this backend directly:

```hcl
bucket         = "store-billing-data"
key            = "globalstore/terraform.tfstate"
region         = "us-east-1"
dynamodb_table = "dev"
encrypt        = true
```

Then initialize Terraform with:

```bash
terraform init
```

## Prerequisites

- Terraform >= 1.5
- AWS CLI configured with a profile that has permissions to create the above resources
- A Route53 hosted zone for your domain
- A GitHub repository for application source
- A Jenkins server or Jenkins agent with Docker and AWS credentials

## Quick Start

1. Update variables in `variables.tf` or provide a `terraform.tfvars` file.
2. Initialize and apply:

```bash
terraform init
terraform plan
terraform apply
```

## Run the app locally (Docker Compose)

The `docker/` folder ships a compose stack that mirrors the ALB path
routing, so you can test the same URLs you will use in production:

```bash
cd docker
docker compose up --build
```

Then open:

- <http://localhost/catalog/> - menu with **Add to cart**
- <http://localhost/cart/> - quantity edits, totals, **Checkout**
- <http://localhost/checkout/> - mock payment form and confirmation

Each service also runs standalone on its own port (`:8080`, `:8081`,
`:8082`) for targeted testing.

## Build and deploy the app to ECS

After `terraform apply` creates the ECR repositories, ALB, and ECS
services, build and push the three images and tell ECS to roll to the
new tag:

Windows (PowerShell):

```powershell
cd docker
./build-and-push.ps1 -Region ap-south-1 -Tag v1.0.0
cd ..
terraform apply -var container_image_tag=v1.0.0
```

Linux / macOS / Jenkins:

```bash
cd docker
./build-and-push.sh -r ap-south-1 -t v1.0.0
cd ..
terraform apply -var container_image_tag=v1.0.0
```

The script reads the ECR repository URLs from `terraform output
ecr_repositories`, logs in to ECR, then builds and pushes
`catalog`, `cart`, and `checkout` with the tag you pass. In a real
pipeline Jenkins runs the same script and then flips the ALB listener
rule between the blue and green ECS slots.

## Key Variables to Set

- `aws_region` - AWS region to deploy
- `project_name` - Name prefix for all resources
- `org_code` - Short organization code for resource naming
- `platform_code` - Short platform code for resource naming
- `environment_code` - Short environment code used in the generated resource prefix
- `stack_code` - Short stack identifier used in the generated resource prefix
- `name_instance_number` - Two-digit instance seed used in the generated resource prefix
- `vpc_cidr` - Base CIDR for the VPC
- `public_subnet_cidrs` / `private_subnet_cidrs` - Subnet CIDRs
- `github_repo` and `github_branch` - Repo and branch used by Jenkins
- `route53_zone_id` - Hosted zone ID for DNS
- `app_domain_name` - Domain name pointing to the ALB
- `enable_custom_domain` - Enables Route53 + ACM for a real custom domain on the ALB
- `alarm_email` - Email for SNS alarm notifications
- `active_deployment_color` - Initial active slot for blue/green routing
- `standby_desired_count` - Desired task count kept warm on the inactive slot
- `microservices` - Map of service names to container settings

## CI/CD Flow

1. Jenkins pulls source code from GitHub
2. Jenkins builds Docker images for each microservice
3. Jenkins deploys the new version to the inactive color slot in ECS
4. Jenkins waits for the standby slot to become healthy
5. Jenkins shifts the ALB listener rule from the active color to the standby color
6. Jenkins updates the active slot state in SSM Parameter Store

## Naming Convention

This repository now uses a naming pattern inspired by the reference AWS repo, but with Globalstore-specific values:

```text
{org_code}-{platform_code}-{environment_code}-{stack_code}-{instance_number}
```

Example:

```text
gst-glo-dev
gst-glo-prod
```

Terraform uses that generated prefix as the shared base for AWS resources, tags, and outputs.

## Notes

- This setup defaults to **Fargate** for serverless compute.
- RDS uses Multi-AZ for high availability.
- TLS certificates are managed in **ACM**, which is the recommended AWS service for public certificates used by the ALB.
- Set `enable_custom_domain = false` if you do not have a Route53 hosted zone yet. Terraform will still provision the ALB in HTTP mode.
- Application secrets are stored in **AWS Secrets Manager**, which provides secure retrieval and IAM-based access control.
- Blue/green state is stored in **SSM Parameter Store** so Jenkins can safely alternate traffic between slots.
- SNS email subscriptions require confirmation after apply.
- Jenkins CI/CD assets are stored under `jenkins/`.

If you want me to tailor it to a specific region, service count, or additional AWS services, tell me and I will adapt it.
