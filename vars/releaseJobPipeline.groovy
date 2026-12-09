import dev.raulstechtips.jenkins.helpers.JenkinsBot
import dev.raulstechtips.jenkins.helpers.PodSpecBuilder
import dev.raulstechtips.jenkins.helpers.SemVer

/**
 * Runs the platform-operations job Jobs/release, which releases one repository.
 *
 * REPOSITORY is an Active Choices drop-down list. Its Groovy script runs outside the sandbox each
 * time the parameter page opens, so an administrator must approve it one time in In-process Script
 * Approval. It lists the repositories in the raulstechtips organization folder whose main job has a
 * RELEASE_VERSION parameter. Until the script is approved, the list shows one approval message.
 * BUMP is a Major, Minor or Patch radio button (default Patch). RELEASE_NOTES is optional markdown.
 *
 * The Version stage reads the highest X.Y.Z tag of the repository with git ls-remote and the
 * github-app credentials (0.0.0 when there is no release) and bumps the selected part. The Release
 * stage starts raulstechtips/REPOSITORY/main with RELEASE_VERSION and RELEASE_NOTES, waits for it,
 * and takes its result: an unstable release build makes this build unstable. Without REPOSITORY
 * (the first run, which only sets the parameters) the stages are skipped. The build times out
 * after 90 minutes and builds do not run concurrently.
 *
 * @throws error (fails the build) when REPOSITORY is not a repository name or BUMP is not Major,
 *     Minor or Patch, and when git ls-remote or the release build fails
 */
def call() {
    String repository = params.REPOSITORY ?: ''
    String bump = params.BUMP ?: ''
    if (repository) {
        if (!(repository ==~ /^[A-Za-z0-9_.-]+$/)) {
            error("REPOSITORY must be a repository name, got: ${repository}".toString())
        }
        if (!(bump in ['Major', 'Minor', 'Patch'])) {
            error("BUMP must be Major, Minor or Patch, got: ${bump}".toString())
        }
    } else {
        currentBuild.description = 'No REPOSITORY: nothing to release.'
    }
    Map tools = readYaml(text: libraryResource('dev/raulstechtips/jenkins/tools.yaml'))
    String podYaml = new PodSpecBuilder().build([type: 'cluster', chartPresent: false, 'pipeline-steps': [:]], tools)
    String version = ''
    // Lists the repositories that can release. It runs outside the sandbox and needs a one-time approval.
    String repositoryScript = '''def org = jenkins.model.Jenkins.get().getItemByFullName('raulstechtips')
if (org == null) {
    return []
}
def names = []
for (def repo : org.getItems()) {
    def main = repo.getItem('main')
    def property = main?.getProperty(hudson.model.ParametersDefinitionProperty)
    if (property?.getParameterDefinition('RELEASE_VERSION') != null) {
        names.add(repo.getName())
    }
}
return names.sort()
'''
    // Shown when the repository script fails, for example before its approval.
    String repositoryFallback = "return ['Approve the REPOSITORY script in Manage Jenkins > In-process Script Approval']"

    pipeline {
        agent none
        options {
            skipDefaultCheckout()
            disableConcurrentBuilds()
            timeout(time: 90, unit: 'MINUTES')
            buildDiscarder(logRotator(numToKeepStr: '50'))
        }
        parameters {
            activeChoice(name: 'REPOSITORY', choiceType: 'PT_SINGLE_SELECT', filterable: true, filterLength: 1,
                description: 'The repository to release. The list shows the repositories whose main job has RELEASE_VERSION.',
                script: groovyScript(
                    script: [classpath: [], sandbox: false, script: repositoryScript],
                    fallbackScript: [classpath: [], sandbox: true, script: repositoryFallback]))
            activeChoice(name: 'BUMP', choiceType: 'PT_RADIO', filterable: false,
                description: 'The part of X.Y.Z to increase by 1. Major and Minor set the lower parts to 0.',
                script: groovyScript(
                    script: [classpath: [], sandbox: true, script: "return ['Major', 'Minor', 'Patch:selected']"],
                    fallbackScript: [classpath: [], sandbox: true, script: "return ['Patch:selected']"]))
            text(name: 'RELEASE_NOTES', defaultValue: '',
                description: 'Optional markdown. It goes under the release heading in CHANGELOG.md. Use ### or lower headings.')
        }
        stages {
            stage('Version') {
                when {
                    beforeAgent true
                    expression { repository as boolean }
                }
                agent {
                    kubernetes {
                        inheritFrom 'generic'
                        yaml podYaml
                        yamlMergeStrategy merge()
                    }
                }
                steps {
                    script {
                        String tags
                        container('tools') {
                            withEnv(["REPO_URL=https://github.com/raulstechtips/${repository}.git".toString()]) {
                                withCredentials([usernamePassword(credentialsId: 'github-app',
                                    usernameVariable: 'GH_USER', passwordVariable: 'GH_TOKEN')]) {
                                    tags = sh(script: JenkinsBot.GIT_AUTH + 'git ls-remote --tags "$REPO_URL"',
                                        returnStdout: true)
                                }
                            }
                        }
                        String latest = SemVer.highestReleaseTag(tags) ?: '0.0.0'
                        version = SemVer.parse(latest).bump(bump).toString()
                        currentBuild.displayName = "${repository} ${version}".toString()
                        echo "${repository}: ${latest} -> ${version} (${bump})"
                    }
                }
            }
            stage('Release') {
                when {
                    beforeAgent true
                    expression { repository as boolean }
                }
                steps {
                    build(job: "raulstechtips/${repository}/main".toString(), wait: true, propagate: true,
                        parameters: [
                            string(name: 'RELEASE_VERSION', value: version),
                            text(name: 'RELEASE_NOTES', value: (params.RELEASE_NOTES ?: '') as String)
                        ])
                }
            }
        }
    }
}

