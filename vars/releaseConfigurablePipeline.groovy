/**
 * Runs a release-only declarative pipeline for a repository whose checks run somewhere else.
 *
 * It reads no project-pipeline-config.yaml and runs no build, test or scan. With RELEASE_VERSION
 * set (X.Y.Z, main only, by the platform-operations job Jobs/release; see releaseRequest) the Release stage checks out the repo on a pod with only the tools
 * container and runs releasePipeline.prepare and releasePipeline.publish: it releases CHANGELOG.md,
 * commits "release: X.Y.Z" and pushes main and the tag X.Y.Z. No version file is changed. Without
 * RELEASE_VERSION (every push and pull request build) the Release stage is skipped before an agent
 * starts, so the build ends green and does nothing. The build times out after 15 minutes and builds
 * do not run concurrently.
 *
 * @throws error (fails the build) when RELEASE_VERSION is set on a branch other than main, on a
 *     pull request, or in a build that Jobs/release did not start. releasePipeline raises its own errors.
 */
def call() {
    Map cfg = [type: 'release', chartPresent: false, 'pipeline-steps': [:]]
    Map release = releaseRequest()
    cfg.releaseVersion = release.version
    cfg.releaseNotes = release.notes
    cfg.podYaml = agentPodYaml(cfg)
    if (!cfg.releaseVersion) {
        currentBuild.description = 'No RELEASE_VERSION: nothing to release.'
    }

    pipeline {
        agent none
        options {
            skipDefaultCheckout()
            timeout(time: 15, unit: 'MINUTES')
            disableConcurrentBuilds()
            buildDiscarder(logRotator(numToKeepStr: '20'))
        }
        parameters {
            string(name: 'RELEASE_VERSION', defaultValue: '',
                description: 'X.Y.Z. Set by Jobs/release. Empty = no release.')
            text(name: 'RELEASE_NOTES', defaultValue: '',
                description: 'Markdown for the release section. Set by Jobs/release.')
        }
        stages {
            stage('Release') {
                when {
                    beforeAgent true
                    expression { cfg.releaseVersion as boolean }
                }
                agent {
                    kubernetes {
                        inheritFrom 'generic'
                        yaml cfg.podYaml
                        yamlMergeStrategy merge()
                    }
                }
                steps {
                    script {
                        checkout(scm)
                        currentBuild.displayName = cfg.releaseVersion
                        releasePipeline.prepare(cfg)
                        releasePipeline.publish(cfg)
                    }
                }
            }
        }
    }
}
