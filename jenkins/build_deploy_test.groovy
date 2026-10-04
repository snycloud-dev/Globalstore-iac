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
    string(name: 'IMAGE_TAG', defaultValue: 'latest', description: 'Docker image tag to push. ECS task definitions use container_image_tag (latest).')
    string(name: 'SERVICES', defaultValue: 'catalog,cart,checkout', description: 'Comma-separated microservice list.')
  }

  environment {
    AWS_DEFAULT_REGION = "${params.AWS_REGION}"
    AWS_DEFAULT_OUTPUT = 'json'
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

    stage('Terraform Build Workloads') {
      steps {
        script {
          def common = load 'jenkins/common/common.groovy'
          def tfVarsFile = params.TF_VARS_FILE?.trim() ?: "globalstore-${params.Global_ENV}.tfvars"
          def planFile = params.TF_PLAN_FILE?.trim() ?: 'global.tfplan'

          common.validateTfVarsForEnv(tfVarsFile, params.Global_ENV)

          common.awsCredentialsOperation {
            common.terraformBuildWorkloads(tfVarsFile, planFile)
          }
        }
      }
    }

    stage('ECR container image push') {
      steps {
        script {
          def common = load 'jenkins/common/common.groovy'
          common.awsCredentialsOperation {
            common.pushImagesToEcr(params.AWS_REGION, params.IMAGE_TAG, params.SERVICES)
          }
        }
      }
    }

    stage('Deploy ECS Services') {
      steps {
        script {
          def common = load 'jenkins/common/common.groovy'
          common.awsCredentialsOperation {
            def namePrefix = common.terraformOutputRaw('name_prefix')
            def albDnsName = common.terraformOutputRaw('alb_dns_name')
            def clusterName = "${namePrefix}-cluster"
            def services = common.servicesList(params.SERVICES)

            def ecsServices = []
            services.each { svc ->
              ['blue', 'green'].each { color ->
                def name = common.terraformOutputMapValue('blue_green_ecs_services', "${svc}-${color}")
                if (!name) {
                  error "No ECS service output found for ${svc}-${color}"
                }
                ecsServices << name
              }
            }

            common.deployEcsServices(clusterName, ecsServices, params.AWS_REGION)
            echo "Site: http://${albDnsName}/  (paths: ${services.collect { "/${it}/" }.join(', ')})"

            sh 'mkdir -p reports'
            writeFile(
              file: 'reports/deployment-summary.txt',
              text: """Build:        ${env.BUILD_TAG}
Environment:  ${params.Global_ENV}
Region:       ${params.AWS_REGION}
Image tag:    ${params.IMAGE_TAG}
ECS cluster:  ${clusterName}
ECS services: ${ecsServices.join(', ')}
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
            common.collectBuildReports(params.IMAGE_TAG)
          }
        } catch (err) {
          echo "Report collection skipped: ${err}"
        }

        // Only readable reports. Never the binary plan, state or .terraform/ (they hold secrets).
        archiveArtifacts artifacts: 'reports/**', allowEmptyArchive: true, fingerprint: true
      }
    }
  }
}
