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
    string(name: 'AWS_USER', defaultValue: 'aws-jenkins', description: 'Jenkins AWS credentials ID used by AmazonWebServicesCredentialsBinding.')
    choice(name: 'Global_ENV', choices: ['dev', 'prod'], description: 'Terraform workspace and deployment environment.')
    string(name: 'AWS_REGION', defaultValue: 'ap-south-1', description: 'AWS region for Terraform, ECR, ECS, and EventBridge.')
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
  }
}
