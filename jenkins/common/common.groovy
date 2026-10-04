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

def writeRootBackendFiles(String bucketName, String lockTable) {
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
key            = "globalstore/${params.AVS_ENV}/terraform.tfstate"
region         = "${params.AWS_REGION}"
dynamodb_table = "${lockTable}"
encrypt        = true
"""
  )
}

def validateTfVarsForEnv(String tfVarsFile) {
  if (params.AVS_ENV == 'prod' && tfVarsFile.toLowerCase().contains('dev')) {
    error "TF_VARS_FILE (${tfVarsFile}) does not match AVS_ENV (${params.AVS_ENV})."
  }

  if (params.AVS_ENV == 'dev' && tfVarsFile.toLowerCase().contains('prod')) {
    error "TF_VARS_FILE (${tfVarsFile}) does not match AVS_ENV (${params.AVS_ENV})."
  }
}

return this
