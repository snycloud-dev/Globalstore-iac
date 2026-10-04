# Jenkins CI/CD

This folder contains the CI/CD files for the Jenkins-based deployment flow.

## Included Files

- `CD.groovy` for blue/green deployments with Jenkins
- `buildspec.yml` retained as a reusable shell-step reference for Jenkins stages

## Security

- TLS certificates are stored and managed in AWS Certificate Manager (ACM)
- Application secrets are stored in AWS Secrets Manager
- The active deployment slot is tracked in AWS Systems Manager Parameter Store
