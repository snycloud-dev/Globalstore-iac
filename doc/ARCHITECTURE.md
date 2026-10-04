# Globalstore — Simple Architecture:

image.png

Globalstore is a small **food ordering** web app split into three
containerised microservices (`catalog`, `cart`, `checkout`) that run on
**AWS ECS Fargate** behind a single **Application Load Balancer**.
This document describes the high-level architecture and the request
flow, from the browser to the database.

---

## 1. High-level diagram

```text
                                +---------------------------+
                                |          User / Browser   |
                                |  https://store.example.com|
                                +-------------+-------------+
                                              |
                                              v
                                 +------------+------------+
                                 |        Route 53         |   (optional custom domain)
                                 +------------+------------+
                                              |
                                              v
                       +----------------------+----------------------+
                       |         Application Load Balancer           |
                       |   (public subnets, HTTP:80 / HTTPS:443)     |
                       |                                             |
                       |  Path-based rules:                          |
                       |    /catalog/*  -> catalog TG (blue/green)   |
                       |    /cart/*     -> cart TG    (blue/green)   |
                       |    /checkout/* -> checkout TG(blue/green)   |
                       +----+-----------------+-----------------+----+
                            |                 |                 |
                   /catalog/*          /cart/*           /checkout/*
                            |                 |                 |
                            v                 v                 v
                +-----------+---+   +---------+-----+   +-------+-------+
                | ECS Service   |   | ECS Service   |   | ECS Service   |
                | catalog       |   | cart          |   | checkout      |
                | Fargate task  |   | Fargate task  |   | Fargate task  |
                | nginx :8080   |   | nginx :8081   |   | nginx :8082   |
                +-------+-------+   +-------+-------+   +-------+-------+
                        |                   |                   |
                        +---------+---------+---------+---------+
                                  |                   |
                           (reads operational         (payment record
                            params + secrets)         writes)
                                  |                   |
                                  v                   v
                       +----------+---+       +-------+--------+
                       | SSM Parameter|       |   RDS Postgres |
                       | Store + AWS  |       |   (Multi-AZ)   |
                       | Secrets Mgr  |       +----------------+
                       +--------------+
                                  ^
                                  |
                        +---------+---------+
                        |  CloudWatch Logs  |
                        |  + SNS alarms     |
                        +-------------------+

                         CI/CD (outside the runtime path):

           +-----------+     +-----------+     +---------+     +----------------+
           |  GitHub   | --> |  Jenkins  | --> |   ECR   | --> |  ECS standby   |
           |  (source) |     | (build &  |     | (image  |     |  slot, then    |
           |           |     |  push)    |     |  repos) |     |  flip traffic  |
           +-----------+     +-----------+     +---------+     +----------------+
```

## 2. Component responsibilities

| Layer          | AWS service                     | Purpose                                                                 |
|----------------|---------------------------------|-------------------------------------------------------------------------|
| DNS / TLS      | Route 53 + ACM                  | Custom domain + automatic TLS certificate (optional, flag controlled).  |
| Edge           | Application Load Balancer (ALB) | Public ingress, TLS termination, path-based routing, health checks.     |
| Compute        | ECS Fargate                     | Runs each microservice container with blue/green deployment slots.      |
| Registry       | Amazon ECR                      | Stores the Docker images built by CI for each microservice.            |
| Data           | Amazon RDS PostgreSQL (Multi-AZ)| Persistent store for checkout orders and any shared catalog metadata.   |
| Config         | AWS Secrets Manager + SSM       | DB credentials, API keys (Secrets Manager) and non-secret config (SSM). |
| Networking     | VPC (public + private subnets)  | Public subnets hold the ALB; private subnets hold ECS tasks and RDS.    |
| Observability  | CloudWatch Logs + SNS           | Container logs + email alerts on ALB 5xx spikes.                        |
| CI/CD          | GitHub + Jenkins                | Builds images, pushes to ECR, performs blue/green ECS deploys.          |

## 3. Microservices

Each microservice is a small, self-contained Docker image. In this
starter repo they are served by **nginx** and built from a static
front-end (HTML + CSS + vanilla JS), which is enough to demonstrate a
working catalog → cart → checkout flow. They are designed so that
**each one can be replaced independently** by a real API without
changing the platform.

| Service   | Port | Path prefix  | Responsibility                                    |
|-----------|------|--------------|---------------------------------------------------|
| catalog   | 8080 | `/catalog/`  | Show food items, let user add them to the cart.   |
| cart      | 8081 | `/cart/`     | Show current cart, allow quantity edits / removal.|
| checkout  | 8082 | `/checkout/` | Collect payment details (mock) and confirm order. |

Shared cart state is kept in the browser (`localStorage`) so the three
services stay independent of each other at the server layer. Because
all three are served from the **same ALB origin** via different path
prefixes, `localStorage` works as a lightweight shared state channel
in the front-end.

## 4. Request flow (happy path)

1. The user opens `https://store.example.com/catalog/`.
2. Route 53 resolves the domain to the ALB.
3. The ALB terminates TLS and, using the path prefix `/catalog/*`,
   forwards the request to the **catalog** target group (either the
   blue or green slot, whichever is active).
4. The catalog ECS task returns the static catalog page. The user adds
   a food item to the cart — the entry is pushed into `localStorage`.
5. The user navigates to `/cart/`. The ALB routes that to the
   **cart** service. The cart page reads `localStorage` and renders
   the current items, allowing quantity changes or removal.
6. The user clicks **Checkout** and lands on `/checkout/`. The ALB
   routes to the **checkout** service, which shows a mock payment
   form.
7. On submit, the front-end validates the form and records the order
   (in a real deployment this would call a backend API that writes to
   RDS and returns an order ID).
8. ECS task logs stream to CloudWatch; ALB metrics trigger SNS emails
   on 5xx spikes.

## 5. Deployment flow (blue / green)

1. A developer pushes to GitHub.
2. Jenkins pulls the source, builds a Docker image for each changed
   microservice, and pushes them to the corresponding ECR repository.
3. Jenkins updates the **inactive** ECS service slot (blue or green,
   whichever is currently standby) with the new image tag.
4. Jenkins waits for the new tasks to become healthy in their ALB
   target group.
5. Jenkins flips the ALB listener rule weight from the active slot to
   the new slot (100% traffic shift).
6. Jenkins records the new active colour in an SSM parameter so the
   next deploy knows which side is standby.

Because traffic is steered at the ALB listener rule, rollback is a
single weight flip back to the previous slot.

## 6. Security notes

- ECS tasks run in **private subnets**; only the ALB is public.
- Security groups are least-privilege:
  - ALB SG accepts `:80/:443` from the internet.
  - ECS SG accepts traffic **only** from the ALB SG on the container
    ports.
  - RDS SG accepts traffic **only** from the ECS SG on the DB port.
- Secrets (DB credentials, app keys) live in AWS Secrets Manager and
  are injected into ECS tasks via the task execution role; no secrets
  are baked into container images.
- TLS is handled by ACM and terminated at the ALB.
