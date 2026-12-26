/**
 * Runs Renovate one time on every repository of the Renovate GitHub App that has a renovate.json.
 *
 * It runs in the renovate container. It copies the global Renovate configuration and the changelog
 * script from the library resources to /home/jenkins/agent/renovate, the path that config.json
 * permits. The renovate-github-app credential gives an installation token, which GitHub accepts for
 * one hour.
 *
 * @param dryRunParameter the DRY_RUN parameter. Only false changes GitHub: true, or null when Jenkins
 *     has not registered the parameter yet, only logs the planned branches and PRs
 */
def call(Boolean dryRunParameter) {
    boolean dryRun = dryRunParameter != false
    currentBuild.description = dryRun ? 'Dry run' : 'Live run'
    String directory = '/home/jenkins/agent/renovate'
    container('renovate') {
        ['config.json', 'changelog.sh'].each { String name ->
            writeFile(file: "${directory}/${name}".toString(),
                text: libraryResource("dev/raulstechtips/jenkins/renovate/${name}".toString()))
        }
        withCredentials([usernamePassword(credentialsId: 'renovate-github-app',
            usernameVariable: 'RENOVATE_APP_ID', passwordVariable: 'RENOVATE_TOKEN')]) {
            withEnv(["RENOVATE_CONFIG_FILE=${directory}/config.json".toString()] +
                (dryRun ? ['RENOVATE_DRY_RUN=full'] : [])) {
                sh('renovate')
            }
        }
    }
}
