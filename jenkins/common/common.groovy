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
// activeColor comes from SSM, so an apply cannot move traffic back to the tfvars colour.
def terraformBuildWorkloads(String tfVarsFile, String planFile = 'global.tfplan', String activeColor = '') {
  if (!fileExists(tfVarsFile)) {
    error "terraformBuildWorkloads: var file '${tfVarsFile}' not found in workspace."
  }
  def tf = terraformBin()
  def colorArg = activeColor?.trim() ? "-var=active_deployment_color=${activeColor.trim()}" : ''

  prepareCiProvider()
  sh """
    set -e
    echo "Active Terraform workspace: \$("${tf}" workspace show)"
    "${tf}" plan -input=false -var-file="${tfVarsFile}" ${colorArg} -out="${planFile}"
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

// Each slot is pinned to the image digest at deploy time, so reusing latest is safe.
def resolveReleaseTag(String imageTag) {
  imageTag?.trim() ?: 'latest'
}

// Runs a script/ecs-blue-green.sh command. See that script for the release steps.
def blueGreen(String command, boolean captureOutput = false) {
  def script = "TF_BIN=\"${terraformBin()}\" bash script/ecs-blue-green.sh -r '${params.AWS_REGION}' ${command}"
  if (captureOutput) {
    return sh(script: script, returnStdout: true).trim()
  }
  sh script
}

def standbyColor(String activeColor) {
  activeColor == 'blue' ? 'green' : 'blue'
}

// Runs the ZAP baseline (passive, safe for prod) scan against each service's ALB URL.
//
// Each service is scanned in a fresh ZAP container, retried once if ZAP itself fails (exit 3+).
// Nothing from the host is mounted: reports are written to /zap/wrk in the container and copied
// to <reportDir> in the workspace with `docker cp`. This also works when Jenkins runs in Docker.
//
// With slot set, every request carries X-Deployment-Slot: <slot>, so the ALB sends the scan
// to that slot only (the standby release, before it takes traffic). Empty slot scans the live path.
//
// Per service, <reportDir> gets:
//   zap-<svc>.conf  default rule config generated for that URL (-g, all rules WARN). Copy one to
//                   .zap/rules.tsv, set rules to FAIL, and commit it to make findings block releases.
//   zap-<svc>.html / .json / .md  the scan report
//   zap-<svc>.log   full ZAP console output, including the reason for any scan error
// plus zap-summary.txt with each service's result and alert counts by risk.
//
// Returns the worst ZAP exit code: 0 pass (warnings allowed by -I), 1 a FAIL-level alert,
// 3 or more the scan itself failed.
def zapBaselineScan(String services, String zapImage, String slot = '', String reportDir = 'reports/zap') {
  def albDnsName = terraformOutputRaw('alb_dns_name')
  def slotName = slot?.trim() ?: ''
  if (slotName && !(slotName in ['blue', 'green'])) {
    error "zapBaselineScan: slot must be blue or green, got '${slotName}'."
  }
  // ZAP replacer rule: add the slot header to every request, including spidered pages
  def slotArgs = slotName ? "-z \"-config replacer.full_list(0).description=deployment-slot" +
    " -config replacer.full_list(0).enabled=true" +
    " -config replacer.full_list(0).matchtype=REQ_HEADER" +
    " -config replacer.full_list(0).matchstr=X-Deployment-Slot" +
    " -config replacer.full_list(0).regex=false" +
    " -config replacer.full_list(0).replacement=${slotName}\"" : ''
  def target = slotName ? "slot ${slotName}" : 'live traffic'
  // Containers are named per build and service, so parallel jobs on the same agent do not collide
  def prefix = "zap-${env.BUILD_TAG ?: 'local'}".replaceAll('[^A-Za-z0-9_.-]', '-')

  return sh(script: """
    set +e
    ZAP_PREFIX='${prefix}'
    cleanup() {
      docker ps -aq --filter "name=^\${ZAP_PREFIX}-" | xargs -r docker rm -f >/dev/null 2>&1
    }
    # Remove the containers even if a scan fails or the build is aborted
    trap cleanup EXIT INT TERM

    rm -rf ${reportDir}
    mkdir -p ${reportDir}
    cleanup

    docker pull -q '${zapImage}' >/dev/null || echo "WARN: could not pull ${zapImage}; using the cached image."

    rules=''
    if [ -f .zap/rules.tsv ]; then
      echo "Using rule config .zap/rules.tsv"
      rules='-c rules.tsv'
    fi

    # One fresh container per scan. Reusing a container made the next ZAP start fail (exit 3)
    # while the previous instance still held its home directory.
    # No host mount: /zap/wrk is created in the container and copied out with docker cp.
    # root, as in the official zaproxy GitHub actions, so ZAP can write to /zap/wrk.
    scan_once() {
      svc="\$1"
      name="\${ZAP_PREFIX}-\${svc}"
      docker rm -f "\${name}" >/dev/null 2>&1
      if ! docker create --name "\${name}" --user root --entrypoint sh '${zapImage}' \\
          -c 'mkdir -p /zap/wrk && if [ -f /zap/rules.tsv ]; then cp /zap/rules.tsv /zap/wrk/; fi && cd /zap/wrk && exec zap-baseline.py "\$@"' zap \\
          -t "http://${albDnsName}/\${svc}/" -I \${rules} ${slotArgs} \\
          -g "zap-\${svc}.conf" \\
          -r "zap-\${svc}.html" -J "zap-\${svc}.json" -w "zap-\${svc}.md" >/dev/null; then
        echo "ERROR: could not create the ZAP container for \${svc}." >> ${reportDir}/zap-\${svc}.log
        return 3
      fi
      if [ -n "\${rules}" ]; then
        docker cp .zap/rules.tsv "\${name}":/zap/rules.tsv >> ${reportDir}/zap-\${svc}.log 2>&1
      fi
      docker start -a "\${name}" >> ${reportDir}/zap-\${svc}.log 2>&1
      rc=\$?
      # docker cp also works on a stopped container
      docker cp "\${name}":/zap/wrk/. ${reportDir}/ >/dev/null 2>&1 \\
        || echo "ERROR: could not copy the reports out of the container." >> ${reportDir}/zap-\${svc}.log
      docker rm -f "\${name}" >/dev/null 2>&1
      return \${rc}
    }

    worst=0
    results=''
    for svc in \$(echo '${services}' | tr ',' ' '); do
      echo "===== ZAP baseline (${target}): http://${albDnsName}/\${svc}/ ====="
      for attempt in 1 2; do
        echo "----- attempt \${attempt} -----" >> ${reportDir}/zap-\${svc}.log
        scan_once "\${svc}"
        rc=\$?
        # 0-2 is a real scan result. 3+ means ZAP itself failed, so try once more.
        [ "\${rc}" -lt 3 ] && break
        [ "\${attempt}" = 1 ] && echo "\${svc}: ZAP exited \${rc}, retrying in 15s" && sleep 15
      done
      cat ${reportDir}/zap-\${svc}.log
      results="\${results} \${svc}=\${rc}"
      [ "\${rc}" -gt "\${worst}" ] && worst=\${rc}
    done

    {
      echo "ZAP baseline scan"
      echo "Target:  ${target} via http://${albDnsName}/"
      echo "Image:   ${zapImage}"
      echo "Rules:   \${rules:-default (all WARN)}"
      echo
      for pair in \${results}; do
        svc=\${pair%=*}
        rc=\${pair#*=}
        case "\${rc}" in
          0) verdict='PASS' ;;
          1) verdict='FAIL (FAIL-level alerts)' ;;
          2) verdict='WARN' ;;
          *) verdict="ERROR (exit \${rc})" ;;
        esac
        alerts='no report'
        if [ -f ${reportDir}/zap-\${svc}.json ]; then
          alerts=\$(jq -r '.site[]?.alerts[]?.riskdesc | split(" ")[0]' ${reportDir}/zap-\${svc}.json \\
            | sort | uniq -c | awk '{ printf "%s=%s ", \$2, \$1 }')
          alerts=\${alerts:-no alerts}
        fi
        echo "\${svc}: \${verdict}  alerts: \${alerts}"
        if [ -f ${reportDir}/zap-\${svc}.html ]; then
          echo "  http://${albDnsName}/\${svc}/  -> zap-\${svc}.html"
        else
          echo "  http://${albDnsName}/\${svc}/  -> no report, see zap-\${svc}.log"
        fi
        if [ "\${rc}" -ge 3 ]; then
          echo "  Last ZAP output:"
          tail -n 15 ${reportDir}/zap-\${svc}.log | sed 's/^/    /'
        fi
      done
    } > ${reportDir}/zap-summary.txt
    cat ${reportDir}/zap-summary.txt

    exit \${worst}
  """, returnStatus: true)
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
