import dev.raulstechtips.jenkins.helpers.PodSpecBuilder

/**
 * Runs the job that opens the dependency update PRs with Renovate.
 *
 * The Jenkinsfile sets the timer and the DRY_RUN default. Without arguments the job has no timer
 * and changes nothing on GitHub.
 *
 * @param args a map with schedule (a cron spec such as 'H * * * *', empty for no timer) and
 *     dryRun (default true)
 */
def call(Map args = [:]) {
    String schedule = args.schedule?.trim() ?: ''
    boolean dryRun = args.dryRun != false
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
            cron(schedule)
        }
        parameters {
            booleanParam(name: 'DRY_RUN', defaultValue: dryRun,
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
                    script {
                        currentBuild.description = params.DRY_RUN ? 'Dry run' : 'Live run'
                        renovateRun(params.DRY_RUN)
                    }
                }
            }
        }
    }
}
