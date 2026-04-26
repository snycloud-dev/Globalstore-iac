# Globalstore Architecture Without Route 53

This view reflects the current Terraform path when `enable_custom_domain = false`.
Traffic enters through the ALB DNS name directly, so Route 53 and ACM DNS validation
are intentionally left out of this flow.

## Flowchart

```mermaid
flowchart TD
    U[User / Browser<br/>http://ALB-DNS/catalog/] --> ALB[Application Load Balancer<br/>public subnets, HTTP 80]

    ALB -->|/catalog/*| CATTG[catalog target groups<br/>blue / green]
    ALB -->|/cart/*| CARTTG[cart target groups<br/>blue / green]
    ALB -->|/checkout/*| CHKTG[checkout target groups<br/>blue / green]

    CATTG --> CAT[ECS Service: catalog<br/>Fargate task<br/>nginx :8080]
    CARTTG --> CART[ECS Service: cart<br/>Fargate task<br/>nginx :8081]
    CHKTG --> CHK[ECS Service: checkout<br/>Fargate task<br/>nginx :8082]

    U <-->|localStorage| BSTATE[Browser cart state]

    CAT --> CFG[SSM Parameter Store<br/>+ Secrets Manager]
    CART --> CFG
    CHK --> CFG

    CHK -. future backend write .-> RDS[RDS PostgreSQL]

    CAT --> CW[CloudWatch Logs]
    CART --> CW
    CHK --> CW
    ALB --> METRICS[ALB metrics]
    METRICS --> SNS[SNS email alerts]
```

## Request Flow

1. The user opens `http://<alb-dns-name>/catalog/`.
2. The ALB listener on port `80` matches `/catalog/*` and forwards to the active catalog target group.
3. The catalog ECS task returns the static page and the browser stores cart data in `localStorage`.
4. The user opens `/cart/` and the ALB routes the request to the cart service, which reads the same `localStorage` state.
5. The user opens `/checkout/` and the ALB routes the request to the checkout service.
6. The current checkout flow is browser-only and generates a mock confirmation without writing to RDS.
7. ECS logs go to CloudWatch Logs, ALB 5xx alarms go to SNS, and ECS task `STOPPED` events are sent to SNS through EventBridge.

## Notes

- This is the right architecture view for the current dev tfvars, where custom-domain support is disabled.
- Blue/green traffic switching still happens at the ALB listener-rule level.
- RDS is provisioned, but it is not yet part of the live checkout request path until a real backend/API is added.
