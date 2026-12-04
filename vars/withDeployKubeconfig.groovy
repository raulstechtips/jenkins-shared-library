import dev.raulstechtips.jenkins.helpers.KubeconfigCommands

/**
 * Runs body with KUBECONFIG set to the kubeconfig of the cluster that the Helm installs target.
 *
 * It reads the deploy/settings.yaml resource, binds the jenkins-infisical credential only while
 * KubeconfigCommands.fetch reads the kubeconfig from Infisical into /dev/shm, then runs body with
 * KUBECONFIG set. The file is removed when body ends, also when body fails. Call it inside the
 * container that runs the commands, because /dev/shm belongs to that container.
 *
 * @param body the commands that use the kubeconfig
 * @throws error (fails the build) when the login or the secret read fails
 */
def call(Closure body) {
    KubeconfigCommands commands = new KubeconfigCommands(
        readYaml(text: libraryResource('dev/raulstechtips/jenkins/deploy/settings.yaml')))
    String file
    withCredentials([usernamePassword(credentialsId: commands.credentialsId,
        usernameVariable: 'INFISICAL_CLIENT_ID', passwordVariable: 'INFISICAL_CLIENT_SECRET')]) {
        file = sh(script: commands.fetch(), returnStdout: true).trim()
    }
    try {
        withEnv(["KUBECONFIG=${file}".toString()]) {
            body()
        }
    } finally {
        sh commands.remove(file)
    }
}
