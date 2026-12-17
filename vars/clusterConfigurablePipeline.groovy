import dev.raulstechtips.jenkins.helpers.JenkinsBot
import dev.raulstechtips.jenkins.helpers.PipelineSteps
import dev.raulstechtips.jenkins.helpers.RegistryCatalog

/**
 * Runs the declarative pipeline for a cluster repository.
 *
 * It loads project-pipeline-config.yaml as type cluster, builds the agent pod with agentPodYaml,
 * and runs the stages that pipeline-steps turns on: checkout and version, chart render, the Trivy
 * secret scan, Helm test, unit test, prepared image context transfer, image build, chart package
 * and upload, opengrep scan, SonarQube scan, Trivy image scan, Trivy chart scan, Helm clean install or Helm install,
 * SecObserve security gate, chart version update, release publication, and Argo deploy. Most stages run on the generic agent merged with the library pod. Image
 * build runs on the builder agent and the Helm installs on the deployer agent. Unit test runs
 * test-command in the shell container. The Helm installs never run on main or in a release run, and
 * Argo deploy runs only on a main push or in a release run. On every main push where
 * charts/Chart.yaml exists, the chart version update commits the build version to
 * charts/Chart.yaml as the Jenkins bot and pushes it to main. It has no pipeline-steps flag. On a non-PR main build with RELEASE_VERSION empty, when the
 * last commit author is the Jenkins bot and the build is not manual, Checkout marks the
 * build NOT_BUILT and skips every stage after Checkout. Files under .pipeline/reports are archived. The build times out after 60 minutes
 * and builds do not run concurrently.
 *
 * The RELEASE_VERSION parameter (X.Y.Z) starts a release run through releasePipeline. Only the
 * platform-operations job Jobs/release may set it, on main (see releaseRequest). RELEASE_NOTES is the
 * markdown that releasePipeline adds under the release heading in CHANGELOG.md.
 *
 * @throws error (fails the build) when RELEASE_VERSION is set on a branch other than main, on a
 *     pull request, or in a build that Jobs/release did not start. Each step raises its own errors.
 */
def call() {
    def cfg = loadProjectConfig(type: 'cluster')
    cfg.podYaml = agentPodYaml(cfg)
    cfg.securityReports = []
    cfg.upstreamImages = []
    Map release = releaseRequest()
    cfg.releaseVersion = release.version
    cfg.releaseNotes = release.notes

    cfg.buildKind = PipelineSteps.buildKind(env.BRANCH_NAME, env.CHANGE_ID, cfg.releaseVersion)
    cfg.nonMainBranch = env.BRANCH_NAME != 'main'

    pipeline {
        agent none
        options {
            skipDefaultCheckout()
            timeout(time: 60, unit: 'MINUTES')
            disableConcurrentBuilds()
            buildDiscarder(logRotator(numToKeepStr: '20', artifactNumToKeepStr: '10'))
        }
        parameters {
            string(name: 'RELEASE_VERSION', defaultValue: '',
                description: 'X.Y.Z. Set by Jobs/release. Empty = normal build.')
            text(name: 'RELEASE_NOTES', defaultValue: '',
                description: 'Markdown for the release section. Set by Jobs/release.')
        }
        stages {
            stage('Pipeline') {
                agent {
                    kubernetes {
                        inheritFrom 'generic'
                        yaml cfg.podYaml
                        yamlMergeStrategy merge()
                    }
                }
                stages {
                    stage('Checkout') {
                        steps {
                            script {
                                Map scmVars = checkout(scm) ?: [:]
                                cfg.gitCommit = scmVars.GIT_COMMIT
                                cfg.gitUrl = scmVars.GIT_URL
                                cfg.skipAll = false
                                currentBuild.description = cfg['project-description']
                                if (!cfg.releaseVersion && env.BRANCH_NAME == 'main' && !env.CHANGE_ID) {
                                    String author = sh(script: 'git log -1 --pretty=%an', returnStdout: true).trim()
                                    if (author == JenkinsBot.NAME &&
                                        currentBuild.getBuildCauses('hudson.model.Cause$UserIdCause').isEmpty()) {
                                        cfg.skipAll = true
                                        currentBuild.result = 'NOT_BUILT'
                                        currentBuild.description = "Commit by ${author}: nothing to build."
                                    }
                                }
                                echo "Steps for this build (${cfg.buildKind}): " + PipelineSteps.plan(cfg, [
                                    'render', 'trivy-secret-scan', 'helm-test',
                                    'unit-test', 'build-docker-image', 'helm-package-upload',
                                    'opengrep-scan', 'sonarqube', 'trivy-image-scan', 'trivy-chart-scan',
                                    'helm-clean-install', 'helm-install', 'release', 'argo-deploy'
                                ]).join(', ')
                                if (!cfg.skipAll) {
                                    cfg.version = computeVersion(cfg)
                                    currentBuild.displayName = cfg.version
                                    if (cfg.releaseVersion) {
                                        releasePipeline.prepare(cfg)
                                    }
                                }
                            }
                        }
                    }
                    stage('Render') {
                        when {
                            expression { PipelineSteps.shouldRun(cfg, 'render') }
                        }
                        steps {
                            renderChart(cfg)
                            script {
                                if (PipelineSteps.shouldRun(cfg, 'trivy-scan')) {
                                    cfg.upstreamImages = trivyImageScan.upstreamImages(cfg)
                                }
                            }
                        }
                    }
                    stage('Trivy secret scan') {
                        when {
                            expression { PipelineSteps.shouldRun(cfg, 'trivy-secret-scan') }
                        }
                        steps {
                            trivySecretScan(cfg)
                        }
                    }
                    stage('Helm test') {
                        when {
                            expression { PipelineSteps.shouldRun(cfg, 'helm-test') }
                        }
                        steps {
                            helmTest(cfg)
                        }
                    }
                    stage('Unit test') {
                        when {
                            expression { PipelineSteps.shouldRun(cfg, 'unit-test') }
                        }
                        steps {
                            runTestCommand(cfg, 'shell')
                        }
                    }
                    stage('Prepare image context') {
                        when {
                            expression { PipelineSteps.shouldRun(cfg, 'build-docker-image') }
                        }
                        steps {
                            stash name: 'image-context', includes: '**/*',
                                excludes: '.git,.git/**,.pipeline/**,.gradle/**', useDefaultExcludes: false
                        }
                    }
                    stage('Build image') {
                        when {
                            beforeAgent true
                            expression { PipelineSteps.shouldRun(cfg, 'build-docker-image') }
                        }
                        agent {
                            kubernetes {
                                inheritFrom 'builder'
                                // Kaniko runs as root: the jenkins chart runs image builds in their own namespace (Pod Security baseline).
                                namespace 'jenkins-builds'
                            }
                        }
                        steps {
                            script {
                                cfg.digest = buildDockerImage(cfg)
                            }
                        }
                    }
                    stage('Package and upload chart') {
                        when {
                            expression { PipelineSteps.shouldRun(cfg, 'helm-package-upload') }
                        }
                        steps {
                            helmPackageUpload(cfg)
                            script {
                                if (PipelineSteps.shouldRun(cfg, 'trivy-scan') && cfg['helm-image-tag-path']) {
                                    renderChart(cfg)
                                    cfg.upstreamImages = trivyImageScan.upstreamImages(cfg)
                                }
                            }
                        }
                    }
                    stage('Opengrep scan') {
                        when {
                            expression { PipelineSteps.shouldRun(cfg, 'opengrep-scan') }
                        }
                        steps {
                            opengrepScan(cfg)
                        }
                    }
                    stage('SonarQube scan') {
                        when {
                            expression { PipelineSteps.shouldRun(cfg, 'sonarqube') }
                        }
                        steps {
                            sonarqubeScan(cfg)
                        }
                    }
                    stage('Trivy image scan') {
                        when {
                            expression { PipelineSteps.shouldRun(cfg, 'trivy-image-scan') }
                        }
                        steps {
                            script {
                                String builtImageRef = null
                                if (cfg.digest) {
                                    Map registries = readYaml(text: libraryResource('dev/raulstechtips/jenkins/registries.yaml'))
                                    Map target = new RegistryCatalog(registries).target(cfg['publish-targets'][0])
                                    builtImageRef = target['image-prefix'] + '/' + cfg['docker-image'].name +
                                        ':' + cfg.version + '@' + cfg.digest
                                }
                                trivyImageScan(cfg, builtImageRef)
                            }
                        }
                    }
                    stage('Trivy chart scan') {
                        when {
                            expression { PipelineSteps.shouldRun(cfg, 'trivy-chart-scan') }
                        }
                        steps {
                            trivyChartScan(cfg)
                        }
                    }
                    stage('Helm clean install') {
                        when {
                            beforeAgent true
                            expression { PipelineSteps.shouldRun(cfg, 'helm-clean-install') }
                        }
                        agent {
                            kubernetes {
                                inheritFrom 'deployer'
                            }
                        }
                        steps {
                            helmCleanInstall(cfg)
                        }
                    }
                    stage('Helm install') {
                        when {
                            beforeAgent true
                            expression { PipelineSteps.shouldRun(cfg, 'helm-install') }
                        }
                        agent {
                            kubernetes {
                                inheritFrom 'deployer'
                            }
                        }
                        steps {
                            helmInstall(cfg)
                        }
                    }
                    stage('SecObserve security gate') {
                        when {
                            expression { !cfg.skipAll && cfg.securityReports }
                        }
                        steps {
                            secobserveGate(cfg)
                        }
                    }
                    stage('Update chart version') {
                        when {
                            expression { !cfg.skipAll && cfg.buildKind == 'main' && cfg.chartPresent }
                        }
                        steps {
                            updateChartVersion(cfg)
                        }
                    }
                    stage('Release') {
                        when {
                            expression { PipelineSteps.shouldRun(cfg, 'release') }
                        }
                        steps {
                            script {
                                releasePipeline.publish(cfg)
                            }
                        }
                    }
                    stage('Argo deploy') {
                        when {
                            expression { PipelineSteps.shouldRun(cfg, 'argo-deploy') }
                        }
                        steps {
                            argoDeploy(cfg)
                        }
                    }
                }
                post {
                    always {
                        archiveArtifacts(artifacts: '.pipeline/reports/**', allowEmptyArchive: true)
                    }
                }
            }
        }
    }
}
