<#
.SYNOPSIS
  Builds the three Globalstore microservice images and pushes them to ECR.

.DESCRIPTION
  This helper reads the ECR repository URLs from Terraform outputs (or from
  the -RepoPrefix argument if you prefer to pass them explicitly) and builds
  + pushes the catalog, cart and checkout images with the given tag.

.EXAMPLE
  ./build-and-push.ps1 -Region ap-south-1 -Tag v1.0.0

.EXAMPLE
  ./build-and-push.ps1 -Region ap-south-1 -Tag latest `
    -RepoPrefix 123456789012.dkr.ecr.ap-south-1.amazonaws.com/gst-glo-dev-edge-01
#>

[CmdletBinding()]
param(
  [Parameter(Mandatory = $true)] [string]$Region,
  [string]$Tag = "latest",
  [string]$RepoPrefix,
  [string[]]$Services = @("catalog", "cart", "checkout")
)

$ErrorActionPreference = "Stop"
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path

function Get-RepoUrls {
  if ($RepoPrefix) {
    $map = @{}
    foreach ($svc in $Services) { $map[$svc] = "$RepoPrefix-$svc" }
    return $map
  }
  Write-Host "Reading ECR repository URLs from Terraform outputs..."
  Push-Location $repoRoot
  try {
    $raw = terraform output -json ecr_repositories
    if (-not $raw) { throw "terraform output ecr_repositories returned nothing. Run 'terraform apply' first or pass -RepoPrefix." }
    return ($raw | ConvertFrom-Json -AsHashtable)
  } finally {
    Pop-Location
  }
}

function Get-AccountId {
  if ($RepoPrefix) { return ($RepoPrefix -split "\.")[0] }
  return (aws sts get-caller-identity --query Account --output text).Trim()
}

$repos = Get-RepoUrls
$account = Get-AccountId
$registry = "$account.dkr.ecr.$Region.amazonaws.com"

Write-Host "Logging in to ECR at $registry..."
aws ecr get-login-password --region $Region |
  docker login --username AWS --password-stdin $registry

foreach ($svc in $Services) {
  if (-not $repos.ContainsKey($svc)) {
    Write-Warning "No repository URL for service '$svc' in Terraform outputs. Skipping."
    continue
  }
  $repoUrl  = $repos[$svc]
  $ctx      = Join-Path $PSScriptRoot "services\$svc"
  $df       = Join-Path $ctx "gst-glo-dev-$svc.Dockerfile"
  $imageTag = "$repoUrl`:$Tag"

  Write-Host ""
  Write-Host "===== [$svc] building $imageTag ====="
  docker build -t $imageTag -f $df $ctx
  if ($LASTEXITCODE -ne 0) { throw "docker build failed for $svc" }

  Write-Host "===== [$svc] pushing $imageTag ====="
  docker push $imageTag
  if ($LASTEXITCODE -ne 0) { throw "docker push failed for $svc" }
}

Write-Host ""
Write-Host "All images pushed with tag '$Tag'."
Write-Host "Next: redeploy ECS services (e.g. 'terraform apply -var container_image_tag=$Tag')"
Write-Host "or let Jenkins flip the blue/green slot."
