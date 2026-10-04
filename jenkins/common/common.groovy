import groovy.json.JsonOutput
import groovy.json.JsonSlurperClassic

def terraformBin() {
  def tfPath = params.TERRAFORM_PATH?.trim()
  tfPath ? "${tfPath}/terraform" : "terraform"
}

def terraform(String args, boolean captureOutput = false) {
  def command = "\"${terraformBin()}\" ${args}"
  if (captureOutput) {
    return sh(script: command, returnStdout: true).trim()
  }
  sh command
}

def terraformInitWorkspace(String workspaceName, String backendConfigFile = '') {
  if (!workspaceName?.trim()) {
    error 'terraformInitWorkspace: workspace name is empty.'
  }
  def tf = terraformBin()
  def name = workspaceName.trim()
  def backendArgs = backendConfigFile?.trim() ? "-reconfigure -backend-config=${backendConfigFile.trim()}" : ''

  sh """
    set -e
    "${tf}" -v
    "${tf}" init -input=false ${backendArgs}
    "${tf}" workspace new ${name} || "${tf}" workspace select ${name}
    echo "Active Terraform workspace: \$("${tf}" workspace show)"
  """
}

// Same as the local commands in doc/commands.md. Run terraformInitWorkspace() first.
//   terraform plan -var-file="<tfvars>" -out="<plan>"
//   terraform apply "<plan>"
def terraformBuildWorkloads(String tfVarsFile, String planFile = 'global.tfplan') {
  if (!fileExists(tfVarsFile)) {
    error "terraformBuildWorkloads: var file '${tfVarsFile}' not found in workspace."
  }
  def tf = terraformBin()

  prepareCiProvider()
  sh """
    set -e
    echo "Active Terraform workspace: \$("${tf}" workspace show)"
    "${tf}" plan -input=false -var-file="${tfVarsFile}" -out="${planFile}"
    "${tf}" apply -input=false "${planFile}"
  """
}

// CI uses the injected AWS_ACCESS_KEY_ID/AWS_SECRET_ACCESS_KEY, not a local AWS CLI profile.
def prepareCiProvider() {
  sh '''
    if [ -f local_provider_aws.tf ]; then
      sed -i '/^[[:space:]]*profile[[:space:]]*=/d' local_provider_aws.tf
    fi
  '''
}

// True when the current workspace's state tracks at least one resource.
def terraformHasState() {
  sh(
    script: "[ -n \"\$(\"${terraformBin()}\" state list 2>/dev/null)\" ]",
    returnStatus: true
  ) == 0
}

// Shows what `terraform destroy` would remove, without changing anything.
def terraformDestroyPlan(String tfVarsFile) {
  if (!fileExists(tfVarsFile)) {
    error "terraformDestroyPlan: var file '${tfVarsFile}' not found in workspace."
  }
  def tf = terraformBin()

  prepareCiProvider()
  sh """
    set -e
    echo "Active Terraform workspace: \$("${tf}" workspace show)"
    "${tf}" plan -destroy -input=false -var-file="${tfVarsFile}"
  """
}

// Same as the local command in doc/commands.md:
//   terraform destroy -var-file="<tfvars>"
def terraformDestroyWorkloads(String tfVarsFile) {
  if (!fileExists(tfVarsFile)) {
    error "terraformDestroyWorkloads: var file '${tfVarsFile}' not found in workspace."
  }
  def tf = terraformBin()

  prepareCiProvider()
  sh """
    set -e
    echo "Active Terraform workspace: \$("${tf}" workspace show)"
    "${tf}" destroy -input=false -auto-approve -var-file="${tfVarsFile}"
  """
}

// ECR refuses to delete repositories that still hold images, so empty them before destroy.
def emptyEcrRepositories(String region) {
  def tf = terraformBin()
  sh """
    set -e
    repos=\$("${tf}" output -json ecr_repositories 2>/dev/null | jq -r '.[]' | sed 's#^[^/]*/##')
    if [ -z "\$repos" ]; then
      echo "No ECR repositories in Terraform outputs; nothing to empty."
      exit 0
    fi

    for repo in \$repos; do
      ids=\$(aws ecr list-images --repository-name "\$repo" --region '${region}' --query 'imageIds[*]' --output json 2>/dev/null || echo '[]')
      count=\$(echo "\$ids" | jq 'length')
      if [ "\$count" -gt 0 ]; then
        echo "Deleting \$count image(s) from \$repo"
        # batch-delete-image accepts at most 100 image IDs per call
        echo "\$ids" | jq -c '. as \$all | range(0; length; 100) | \$all[.:(. + 100)]' | while read -r batch; do
          aws ecr batch-delete-image --repository-name "\$repo" --region '${region}' --image-ids "\$batch" --query 'failures' --output text
        done
      else
        echo "\$repo is already empty"
      fi
    done
  """
}

// Reads outputs with terraform/jq in the shell instead of Groovy JSON classes,
// which the Jenkins script sandbox rejects without admin approval.
def terraformOutputRaw(String outputName) {
  terraform("output -raw ${outputName}", true)
}

def terraformOutputMapValue(String outputName, String key) {
  sh(
    script: "\"${terraformBin()}\" output -json ${outputName} | jq -r --arg k '${key}' '.[\$k] // empty'",
    returnStdout: true
  ).trim()
}

// Builds docker/services/<svc> images and pushes them to the ECR repos from terraform output.
def pushImagesToEcr(String region, String imageTag, String services) {
  sh """
    set -e
    docker --version
    jq --version
    chmod +x script/ecr-container-sync.sh
    ./script/ecr-container-sync.sh -r '${region}' -t '${imageTag}' -s '${services}'
  """
}

// Forces ECS to pull the latest image for each service and waits until they are stable.
def deployEcsServices(String clusterName, List serviceNames, String region) {
  if (!serviceNames) {
    error 'deployEcsServices: no ECS services to deploy.'
  }
  serviceNames.each { svc ->
    sh "aws ecs update-service --cluster '${clusterName}' --service '${svc}' --force-new-deployment --region '${region}' --query 'service.serviceName' --output text"
  }
  serviceNames.each { svc ->
    sh "aws ecs wait services-stable --cluster '${clusterName}' --services '${svc}' --region '${region}'"
  }
  echo "ECS services stable: ${serviceNames.join(', ')}"
}

// Writes human-readable build reports into reports/ for archiveArtifacts.
// Best effort: each step is skipped if its input is missing (e.g. an early stage failed).
def collectBuildReports(String imageTag, String reportDir = 'reports') {
  def tf = terraformBin()
  sh """
    set +e
    mkdir -p ${reportDir}
    git log -1 --pretty='%H%n%s' > ${reportDir}/git-commit.txt 2>/dev/null

    if [ ! -d .terraform ]; then
      echo "Terraform not initialised; skipping Terraform reports."
      exit 0
    fi

    "${tf}" workspace show > ${reportDir}/terraform-workspace.txt

    # Allow-list of non-sensitive outputs only. Excluded on purpose: account_id, caller_arn,
    # rds_endpoint, *_secret_arn, SSM parameter names, ECR URLs (contain the account ID).
    "${tf}" output -json 2>/dev/null \
      | jq '{name_prefix, alb_dns_name, aws_region, active_deployment_color}
            | with_entries(select(.value != null and .value.sensitive == false) | .value = .value.value)' \
      > ${reportDir}/terraform-outputs.json

    # Resource dependency graph (PDF only if graphviz is installed)
    "${tf}" graph > ${reportDir}/graph.dot 2>/dev/null
    if command -v dot >/dev/null 2>&1 && [ -s ${reportDir}/graph.dot ]; then
      dot -Tpdf ${reportDir}/graph.dot -o ${reportDir}/graph.pdf
    fi

    # Image digests actually in ECR for this build's tag
    "${tf}" output -json ecr_repositories 2>/dev/null | jq -r '.[]' | while read -r repo_url; do
      aws ecr describe-images \
        --repository-name "\${repo_url#*/}" \
        --image-ids imageTag='${imageTag}' \
        --query 'imageDetails[0].{repository:repositoryName,digest:imageDigest,pushedAt:imagePushedAt,tags:imageTags}' \
        --output json
    done | jq -s '.' > ${reportDir}/ecr-images.json

    # Drop empty files so the archive only shows real reports
    find ${reportDir} -type f -empty -delete
    exit 0
  """
}

// Creates the S3 state bucket + DynamoDB lock table if missing and writes the backend config.
// With createIfMissing=false (destroy), a missing backend fails the build instead.
// Returns the backend config file path for terraform init.
def ensureRemoteBackend(String envName, boolean createIfMissing = true) {
  def accountId = sh(
    script: "aws sts get-caller-identity --query Account --output text --region '${params.AWS_REGION}'",
    returnStdout: true
  ).trim()

  def bucketName = params.TF_STATE_BUCKET?.trim() ?: "${envName}-s3-01-globalstore-tfstate-${accountId}"
  def lockTable = params.TF_LOCK_TABLE?.trim() ?: "${envName}-dynamodb-01-globalstore-tflock"

  if (!createIfMissing) {
    if (!checkBucketExists(bucketName) || !checkLockTableExists(lockTable)) {
      error "Terraform backend not found (bucket=${bucketName}, table=${lockTable}). Nothing was provisioned by the pipeline for '${envName}'."
    }
  }

  if (!checkBucketExists(bucketName)) {
    echo "Creating Terraform state bucket ${bucketName}"
    createStateBucket(bucketName)
  }
  if (!checkLockTableExists(lockTable)) {
    echo "Creating Terraform lock table ${lockTable}"
    createLockTable(lockTable)
  }

  writeRootBackendFiles(bucketName, lockTable, envName)
  echo "Terraform backend ready: bucket=${bucketName}, table=${lockTable}"
  return 'jenkins/generated/backend.hcl'
}

def parseJson(String payload) {
  new JsonSlurperClassic().parseText(payload)
}

def prettyPrintJson(String payload) {
  JsonOutput.prettyPrint(payload)
}

def servicesList(String rawServices) {
  rawServices.split(',').collect { it.trim() }.findAll { it }
}

def awsCredentialsOperation(Closure closure) {
  def accessKeyCredId = params.AWS_ACCESS_KEY_CRED_ID?.trim() ?: 'AWS_ACCESS_KEY_CRED_ID'
  def secretKeyCredId = params.AWS_SECRET_KEY_CRED_ID?.trim() ?: 'AWS_SECRET_KEY_CRED_ID'

  withCredentials([
    string(credentialsId: accessKeyCredId, variable: 'AWS_ACCESS_KEY_ID'),
    string(credentialsId: secretKeyCredId, variable: 'AWS_SECRET_ACCESS_KEY')
  ]) {
    closure.call()
  }
}

def checkBucketExists(String bucketName) {
  sh(
    script: "aws s3api head-bucket --bucket '${bucketName}' >/dev/null 2>&1",
    returnStatus: true
  ) == 0
}

def checkLockTableExists(String tableName) {
  sh(
    script: "aws dynamodb describe-table --table-name '${tableName}' --region '${params.AWS_REGION}' >/dev/null 2>&1",
    returnStatus: true
  ) == 0
}

def createStateBucket(String bucketName) {
  if (params.AWS_REGION == 'us-east-1') {
    sh "aws s3api create-bucket --bucket '${bucketName}'"
  } else {
    sh "aws s3api create-bucket --bucket '${bucketName}' --create-bucket-configuration LocationConstraint=${params.AWS_REGION}"
  }

  sh """
    aws s3api put-bucket-versioning \
      --bucket '${bucketName}' \
      --versioning-configuration Status=Enabled

    aws s3api put-bucket-encryption \
      --bucket '${bucketName}' \
      --server-side-encryption-configuration '{"Rules":[{"ApplyServerSideEncryptionByDefault":{"SSEAlgorithm":"AES256"}}]}'

    aws s3api put-public-access-block \
      --bucket '${bucketName}' \
      --public-access-block-configuration BlockPublicAcls=true,IgnorePublicAcls=true,BlockPublicPolicy=true,RestrictPublicBuckets=true
  """
}

def createLockTable(String tableName) {
  sh """
    aws dynamodb create-table \
      --table-name '${tableName}' \
      --attribute-definitions AttributeName=LockID,AttributeType=S \
      --key-schema AttributeName=LockID,KeyType=HASH \
      --billing-mode PAY_PER_REQUEST \
      --region '${params.AWS_REGION}'

    aws dynamodb wait table-exists \
      --table-name '${tableName}' \
      --region '${params.AWS_REGION}'
  """
}

def writeRootBackendFiles(String bucketName, String lockTable, String envName = '') {
  def stateEnv = envName?.trim() ?: params.AVS_ENV
  sh 'mkdir -p jenkins/generated'

  writeFile(
    file: 'zz_ci_backend.tf',
    text: """terraform {
  backend "s3" {}
}
"""
  )

  writeFile(
    file: 'jenkins/generated/backend.hcl',
    text: """bucket         = "${bucketName}"
key            = "globalstore/${stateEnv}/terraform.tfstate"
region         = "${params.AWS_REGION}"
dynamodb_table = "${lockTable}"
encrypt        = true
"""
  )
}

def validateTfVarsForEnv(String tfVarsFile, String envName = '') {
  def targetEnv = envName?.trim() ?: params.AVS_ENV

  if (targetEnv == 'prod' && tfVarsFile.toLowerCase().contains('dev')) {
    error "TF_VARS_FILE (${tfVarsFile}) does not match environment (${targetEnv})."
  }

  if (targetEnv == 'dev' && tfVarsFile.toLowerCase().contains('prod')) {
    error "TF_VARS_FILE (${tfVarsFile}) does not match environment (${targetEnv})."
  }
}

return this
