pipeline {
  agent any

  options {
    timestamps()
    disableConcurrentBuilds()
  }

  parameters {
    string(name: 'GIT_REPO', defaultValue: 'https://github.com/snycloud-dev/Globalstore-iac.git', description: 'GitHub repository URL. Leave empty to use the Jenkins job SCM.')
    string(name: 'GIT_BRANCH', defaultValue: 'master', description: 'Git branch to check out.')
    string(name: 'GIT_CREDENTIALS_ID', defaultValue: 'github-snycloud-dev-ID', description: 'Jenkins Username/Password credential (GitHub user + PAT).')
    credentials(name: 'AWS_ACCESS_KEY_CRED_ID', credentialType: 'org.jenkinsci.plugins.plaincredentials.impl.StringCredentialsImpl', defaultValue: 'AWS_ACCESS_KEY_CRED_ID', required: true, description: 'Secret text credential holding the AWS access key ID.')
    credentials(name: 'AWS_SECRET_KEY_CRED_ID', credentialType: 'org.jenkinsci.plugins.plaincredentials.impl.StringCredentialsImpl', defaultValue: 'AWS_SECRET_KEY_CRED_ID', required: true, description: 'Secret text credential holding the AWS secret access key.')
    choice(name: 'Global_ENV', choices: ['dev', 'prod'], description: 'Terraform workspace / environment to DESTROY.')
    string(name: 'AWS_REGION', defaultValue: 'ap-south-1', description: 'AWS region of the environment.')
    string(name: 'TERRAFORM_PATH', defaultValue: '', description: 'Optional directory containing the terraform binary. Leave empty to use terraform from PATH.')
    string(name: 'TF_VARS_FILE', defaultValue: '', description: 'Terraform var file. Leave empty to use globalstore-<Global_ENV>.tfvars.')
    string(name: 'TF_STATE_BUCKET', defaultValue: '', description: 'Optional override for the Terraform state S3 bucket name.')
    string(name: 'TF_LOCK_TABLE', defaultValue: '', description: 'Optional override for the Terraform lock DynamoDB table name.')
  }

  environment {
    AWS_DEFAULT_REGION = "${params.AWS_REGION}"
    AWS_DEFAULT_OUTPUT = 'json'
  }

  stages {
    stage('Pull') {
      steps {
        script {
          currentBuild.displayName = "#${env.BUILD_NUMBER} | DESTROY | ${params.Global_ENV}"

          if (params.GIT_REPO?.trim()) {
            def branch = params.GIT_BRANCH?.trim() ?: 'master'
            def remoteConfig = [url: params.GIT_REPO.trim()]
            if (params.GIT_CREDENTIALS_ID?.trim()) {
              remoteConfig.credentialsId = params.GIT_CREDENTIALS_ID.trim()
            }

            checkout([
              $class: 'GitSCM',
              branches: [[name: "*/${branch}"]],
              extensions: [[$class: 'CleanBeforeCheckout']],
              userRemoteConfigs: [remoteConfig]
            ])
          } else {
            checkout scm
          }

          sh 'git log -1 --pretty="Checked out %h: %s"'
        }
      }
    }

    stage('Check Cloud env Reachable') {
      steps {
        script {
          def common = load 'jenkins/common/common.groovy'
          echo 'Checking AWS reachable'
          common.awsCredentialsOperation {
            sh 'aws sts get-caller-identity'
          }
        }
      }
    }

    stage('Terraform Init & Workspace') {
      steps {
        script {
          def common = load 'jenkins/common/common.groovy'
          common.awsCredentialsOperation {
            // Reuse the existing backend only; never create one just to destroy
            def backendConfig = common.ensureRemoteBackend(params.Global_ENV, false)
            common.terraformInitWorkspace(params.Global_ENV, backendConfig)

            env.HAS_STATE = common.terraformHasState() ? 'true' : 'false'
            if (env.HAS_STATE != 'true') {
              echo "Workspace '${params.Global_ENV}' has no resources in state. Nothing to destroy."
            }
          }
        }
      }
    }

    stage('Terraform Destroy Plan') {
      when {
        expression { env.HAS_STATE == 'true' }
      }
      steps {
        script {
          def common = load 'jenkins/common/common.groovy'
          def tfVarsFile = params.TF_VARS_FILE?.trim() ?: "globalstore-${params.Global_ENV}.tfvars"

          common.validateTfVarsForEnv(tfVarsFile, params.Global_ENV)
          common.awsCredentialsOperation {
            common.terraformDestroyPlan(tfVarsFile)
          }
        }
      }
    }

    stage('Approve Destroy') {
      when {
        expression { env.HAS_STATE == 'true' }
      }
      steps {
        script {
          def confirmation = ''
          timeout(time: 30, unit: 'MINUTES') {
            confirmation = input(
              message: "Destroy ALL Globalstore resources in '${params.Global_ENV}' (${params.AWS_REGION})? Review the destroy plan above first.",
              ok: 'Destroy',
              parameters: [
                string(name: 'CONFIRM_DESTROY', defaultValue: '', description: "Type '${params.Global_ENV}' to confirm.")
              ]
            )
          }

          if (confirmation?.trim() != params.Global_ENV) {
            error "Destroy cancelled: confirmation '${confirmation}' does not match '${params.Global_ENV}'."
          }
          echo "Destroy of '${params.Global_ENV}' confirmed."
        }
      }
    }

    stage('Empty ECR Repositories') {
      when {
        expression { env.HAS_STATE == 'true' }
      }
      steps {
        script {
          def common = load 'jenkins/common/common.groovy'
          common.awsCredentialsOperation {
            common.emptyEcrRepositories(params.AWS_REGION)
          }
        }
      }
    }

    stage('Terraform Destroy Workloads') {
      when {
        expression { env.HAS_STATE == 'true' }
      }
      steps {
        script {
          def common = load 'jenkins/common/common.groovy'
          def tfVarsFile = params.TF_VARS_FILE?.trim() ?: "globalstore-${params.Global_ENV}.tfvars"

          common.awsCredentialsOperation {
            common.terraformDestroyWorkloads(tfVarsFile)

            if (common.terraformHasState()) {
              error 'Terraform state still tracks resources after destroy. Check the log above.'
            }
          }

          sh 'mkdir -p reports'
          writeFile(
            file: 'reports/destroy-summary.txt',
            text: """Build:       ${env.BUILD_TAG}
Environment: ${params.Global_ENV}
Region:      ${params.AWS_REGION}
Var file:    ${tfVarsFile}
Result:      all Terraform-managed resources destroyed
Kept:        Terraform state bucket and lock table (reused by the next build)
"""
          )
        }
      }
    }
  }

  post {
    always {
      script {
        sh '''
          mkdir -p reports
          git log -1 --pretty='%H%n%s' > reports/git-commit.txt 2>/dev/null || true
        '''
        archiveArtifacts artifacts: 'reports/**', allowEmptyArchive: true, fingerprint: true
      }
    }
  }
}
