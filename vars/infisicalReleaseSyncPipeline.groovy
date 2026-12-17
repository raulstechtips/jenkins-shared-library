import dev.raulstechtips.jenkins.helpers.PodSpecBuilder

/**
 * Runs the job that creates the next Infisical release branch.
 *
 * The Jenkinsfile sets the timer and the MODE default. Choosing next for a manual run of an
 * auto job leaves the timer in place. Neither mode waits for the branch build.
 *
 * @param args a map with mode ('next' for manual runs, 'auto' for scheduled runs) and
 *     schedule (a cron spec such as 'TZ=UTC\n0 6 * * *', required for auto)
 * @throws error (fails the build) for an unknown mode or auto without a schedule
 */
def call(Map args = [:]) {
    String mode = args.mode ?: 'next'
    if (!(mode in ['next', 'auto'])) {
        error("infisicalReleaseSyncPipeline mode must be 'next' or 'auto'.")
    }
    String schedule = mode == 'auto' ? args.schedule?.trim() : ''
    if (mode == 'auto' && !schedule) {
        error("infisicalReleaseSyncPipeline mode 'auto' requires a schedule.")
    }
    Map tools = readYaml(text: libraryResource('dev/raulstechtips/jenkins/tools.yaml'))
    String podYaml = new PodSpecBuilder().build([type: 'cluster', chartPresent: false, 'pipeline-steps': [:]], tools)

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
            choice(name: 'MODE', choices: [mode] + (['next', 'auto'] - mode),
                description: 'Both modes create only the next release. The Jenkinsfile controls the auto schedule.')
        }
        stages {
            stage('Create release branches') {
                agent {
                    kubernetes {
                        inheritFrom 'generic'
                        yaml podYaml
                        yamlMergeStrategy merge()
                    }
                }
                steps {
                    script {
                        List<String> created = infisicalReleaseSync(params.MODE)
                        currentBuild.description = created ? 'Created ' + created.join(', ') : 'Nothing to create'
                    }
                }
            }
        }
    }
}
