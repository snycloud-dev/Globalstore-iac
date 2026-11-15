pipeline {
  agent any

  options {
    timestamps()
    disableConcurrentBuilds()
  }

  parameters {
    string(name: 'GIT_REPO', defaultValue: 'https://github.com/snycloud-dev/Globalstore-iac.git', description: 'GitHub repository URL. Leave empty to use the Jenkins job SCM.')
    string(name: 'GIT_BRANCH', defaultValue: 'master', description: 'Git branch to build.')
    string(name: 'GIT_CREDENTIALS_ID', defaultValue: 'github-snycloud-dev-ID', description: 'Jenkins Username/Password credential (GitHub user + PAT).')
    credentials(name: 'AWS_ACCESS_KEY_CRED_ID', credentialType: 'org.jenkinsci.plugins.plaincredentials.impl.StringCredentialsImpl', defaultValue: 'AWS_ACCESS_KEY_CRED_ID', required: true, description: 'Secret text credential holding the AWS access key ID.')
    credentials(name: 'AWS_SECRET_KEY_CRED_ID', credentialType: 'org.jenkinsci.plugins.plaincredentials.impl.StringCredentialsImpl', defaultValue: 'AWS_SECRET_KEY_CRED_ID', required: true, description: 'Secret text credential holding the AWS secret access key.')
    choice(name: 'Global_ENV', choices: ['dev', 'prod'], description: 'Terraform workspace and deployment environment.')
    string(name: 'AWS_REGION', defaultValue: 'ap-south-1', description: 'AWS region for Terraform, ECR, ECS, and EventBridge.')
    string(name: 'TERRAFORM_PATH', defaultValue: '', description: 'Optional directory containing the terraform binary. Leave empty to use terraform from PATH.')
    string(name: 'TF_VARS_FILE', defaultValue: '', description: 'Terraform var file. Leave empty to use globalstore-<Global_ENV>.tfvars.')
    string(name: 'TF_PLAN_FILE', defaultValue: 'global.tfplan', description: 'Terraform plan output file.')
    string(name: 'TF_STATE_BUCKET', defaultValue: '', description: 'Optional override for the Terraform state S3 bucket name.')
    string(name: 'TF_LOCK_TABLE', defaultValue: '', description: 'Optional override for the Terraform lock DynamoDB table name.')
    string(name: 'IMAGE_TAG', defaultValue: 'latest', description: 'Image tag to push and release. Each slot runs the digest the tag pointed to at deploy time.')
    string(name: 'TRAFFIC_STEPS', defaultValue: '10,50,100', description: 'Percent of traffic on the new slot at each step. Must end in 100.')
    string(name: 'SOAK_SECONDS', defaultValue: '60', description: 'Seconds to watch health after each traffic step.')
    booleanParam(name: 'SKIP_BUILD_DEPLOY', defaultValue: false, description: 'Skip Terraform apply, image push, standby deploy and smoke test. Starts from the ZAP scan of the standby slot that is already deployed.')
  }

  environment {
    AWS_DEFAULT_REGION = "${params.AWS_REGION}"
    AWS_DEFAULT_OUTPUT = 'json'
    // Traffic moves for all services at once, so a release always includes all of them.
    SERVICES = 'catalog,cart,checkout'
    ZAP_IMAGE = 'ghcr.io/zaproxy/zaproxy:stable'
  }

  stages {
    stage('Pull') {
      steps {
        script {
          currentBuild.displayName = "#${env.BUILD_NUMBER} | ${params.Global_ENV} | ${params.GIT_BRANCH}"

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

          sh 'git log -1 --pretty="Checked out %h (%an): %s"'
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
            def backendConfig = common.ensureRemoteBackend(params.Global_ENV)
            common.terraformInitWorkspace(params.Global_ENV, backendConfig)
          }
        }
      }
    }

    stage('Resolve Active Slot') {
      steps {
        script {
          def common = load 'jenkins/common/common.groovy'
          env.RELEASE_TAG = common.resolveReleaseTag(params.IMAGE_TAG)
          common.awsCredentialsOperation {
            // Empty on a first deploy, before Terraform has created the parameter
            env.ACTIVE_COLOR = common.blueGreen('active', true)

            if (params.SKIP_BUILD_DEPLOY) {
              if (!env.ACTIVE_COLOR?.trim()) {
                error('SKIP_BUILD_DEPLOY needs an existing deployment, but no active slot is recorded yet. Run once without it.')
              }
              // Normally set by Terraform Build Workloads, which is skipped
              env.TARGET_COLOR = common.standbyColor(env.ACTIVE_COLOR)
              echo "SKIP_BUILD_DEPLOY: reusing standby slot ${env.TARGET_COLOR} as deployed. Current slots:\n${common.blueGreen('status', true)}"
            }
          }
          echo "Release ${env.RELEASE_TAG}. Active slot: ${env.ACTIVE_COLOR ?: 'none yet'}"
        }
      }
    }

    stage('Terraform Build Workloads') {
      when { expression { !params.SKIP_BUILD_DEPLOY } }
      steps {
        script {
          def common = load 'jenkins/common/common.groovy'
          def tfVarsFile = params.TF_VARS_FILE?.trim() ?: "globalstore-${params.Global_ENV}.tfvars"
          def planFile = params.TF_PLAN_FILE?.trim() ?: 'global.tfplan'

          common.validateTfVarsForEnv(tfVarsFile, params.Global_ENV)

          common.awsCredentialsOperation {
            common.terraformBuildWorkloads(tfVarsFile, planFile, env.ACTIVE_COLOR)
            env.ACTIVE_COLOR = common.blueGreen('active', true)
          }
          env.TARGET_COLOR = common.standbyColor(env.ACTIVE_COLOR)
        }
      }
    }

    stage('ECR container image push') {
      when { expression { !params.SKIP_BUILD_DEPLOY } }
      steps {
        script {
          def common = load 'jenkins/common/common.groovy'
          common.awsCredentialsOperation {
            common.pushImagesToEcr(params.AWS_REGION, env.RELEASE_TAG, env.SERVICES)
          }
        }
      }
    }

    stage('Deploy Standby Slot') {
      when { expression { !params.SKIP_BUILD_DEPLOY } }
      steps {
        script {
          def common = load 'jenkins/common/common.groovy'
          common.awsCredentialsOperation {
            common.blueGreen("deploy ${env.TARGET_COLOR} '${env.RELEASE_TAG}'")
          }
        }
      }
    }

    stage('Smoke Test Standby') {
      when { expression { !params.SKIP_BUILD_DEPLOY } }
      steps {
        script {
          def common = load 'jenkins/common/common.groovy'
          common.awsCredentialsOperation {
            common.blueGreen("smoke ${env.TARGET_COLOR}")
          }
        }
      }
    }

    // DAST gate: scans the standby slot through the ALB (X-Deployment-Slot header) while it has
    // no live traffic. A finding stops the release here, so nothing has to be rolled back.
    stage('ZAP Baseline Scan') {
      steps {
        script {
          def common = load 'jenkins/common/common.groovy'
          def rc = 0
          // ZAP runs in its own container; reports are copied to reports/zap/ in the workspace
          timeout(time: 30, unit: 'MINUTES') {
            common.awsCredentialsOperation {
              rc = common.zapBaselineScan(env.SERVICES, env.ZAP_IMAGE, env.TARGET_COLOR)
            }
          }
          // Archive now, so the prod approver can read the report before approving
          archiveArtifacts artifacts: 'reports/zap/**', allowEmptyArchive: true
          if (rc == 1) {
            error("ZAP baseline reported FAIL-level alerts on slot ${env.TARGET_COLOR}. Traffic was not moved. See reports/zap/.")
          } else if (rc != 0) {
            // Fail closed: an unscanned release does not go live
            error("ZAP baseline scan did not complete (exit ${rc}). Traffic was not moved. See the console log.")
          }
        }
      }
    }

    stage('Approve Traffic Shift') {
      when {
        expression { params.Global_ENV == 'prod' }
      }
      steps {
        timeout(time: 30, unit: 'MINUTES') {
          input(
            message: "ZAP passed on ${env.TARGET_COLOR}. Move prod traffic from ${env.ACTIVE_COLOR} to ${env.TARGET_COLOR} (${env.RELEASE_TAG})?",
            ok: 'Shift traffic'
          )
        }
      }
    }

    stage('Shift Traffic') {
      steps {
        script {
          def common = load 'jenkins/common/common.groovy'
          common.awsCredentialsOperation {
            // New parameters are empty on the first run after this pipeline changes
            def steps = params.TRAFFIC_STEPS?.trim() ?: '10,50,100'
            def soak = params.SOAK_SECONDS?.trim() ?: '60'
            common.blueGreen("shift ${env.TARGET_COLOR} '${steps}' '${soak}'")
          }
        }
      }
    }

    stage('Record Active Slot') {
      steps {
        script {
          def common = load 'jenkins/common/common.groovy'
          common.awsCredentialsOperation {
            common.blueGreen("record ${env.TARGET_COLOR}")

            def albDnsName = common.terraformOutputRaw('alb_dns_name')
            def services = common.servicesList(env.SERVICES)
            echo "Site: http://${albDnsName}/  (paths: ${services.collect { "/${it}/" }.join(', ')})"

            sh 'mkdir -p reports'
            writeFile(
              file: 'reports/deployment-summary.txt',
              text: """Build:        ${env.BUILD_TAG}
Environment:  ${params.Global_ENV}
Region:       ${params.AWS_REGION}
Image tag:    ${env.RELEASE_TAG}
Live slot:    ${env.TARGET_COLOR}
Rollback to:  ${env.ACTIVE_COLOR}
Slots:
${common.blueGreen('status', true)}
Site URLs:
${services.collect { "  http://${albDnsName}/${it}/" }.join('\n')}
"""
            )
          }
        }
      }
    }
  }

  post {
    always {
      script {
        try {
          def common = load 'jenkins/common/common.groovy'
          common.awsCredentialsOperation {
            common.collectBuildReports(env.RELEASE_TAG ?: '')
          }
        } catch (err) {
          echo "Report collection skipped: ${err}"
        }

        // ZAP result at the end of every build, pass or fail
        if (fileExists('reports/zap/zap-summary.txt')) {
          echo "===== ZAP scan report (full reports: build artifacts > reports/zap/) =====\n${readFile('reports/zap/zap-summary.txt')}"
        } else {
          echo 'ZAP scan report: not produced (the build stopped before the ZAP Baseline Scan stage).'
        }

        // Only readable reports. Never the binary plan, state or .terraform/ (they hold secrets).
        archiveArtifacts artifacts: 'reports/**', allowEmptyArchive: true, fingerprint: true
      }
    }
  }
}
