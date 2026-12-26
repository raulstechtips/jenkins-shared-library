import dev.raulstechtips.jenkins.helpers.PodSpecBuilder

/**
 * Runs the job that opens the dependency update PRs with Renovate.
 *
 * It runs hourly and opens PRs. Select DRY_RUN in a manual run to only log the plan. The first build
 * of a new job is always a dry run, because Jenkins registers the parameters during that build.
 */
def call() {
    Map tools = readYaml(text: libraryResource('dev/raulstechtips/jenkins/tools.yaml'))
    String podYaml = new PodSpecBuilder().build([type: 'renovate', chartPresent: false, 'pipeline-steps': [:]], tools)

    pipeline {
        agent none
        options {
            skipDefaultCheckout()
            disableConcurrentBuilds()
            timeout(time: 60, unit: 'MINUTES')
            buildDiscarder(logRotator(numToKeepStr: '30'))
        }
        triggers {
            cron('H * * * *')
        }
        parameters {
            booleanParam(name: 'DRY_RUN', defaultValue: false,
                description: 'Log the planned branches and PRs without a change on GitHub.')
        }
        stages {
            stage('Renovate') {
                agent {
                    kubernetes {
                        inheritFrom 'generic'
                        yaml podYaml
                        yamlMergeStrategy merge()
                    }
                }
                steps {
                    renovateRun(params.DRY_RUN)
                }
            }
        }
    }
}
