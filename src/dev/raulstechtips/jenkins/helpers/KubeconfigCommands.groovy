package dev.raulstechtips.jenkins.helpers

import com.cloudbees.groovy.cps.NonCPS

/**
 * Builds the shell scripts that fetch the deploy kubeconfig from Infisical and remove it. Pure: no steps.
 *
 * The fetch script reads INFISICAL_CLIENT_ID and INFISICAL_CLIENT_SECRET only from the environment.
 * The client secret and the access token go to curl on stdin, never on a command line. The
 * kubeconfig goes to a new mode 600 file in /dev/shm (memory, not disk), and the script prints only
 * the file path.
 */
class KubeconfigCommands implements Serializable {

    final String credentialsId
    private final String apiUrl
    private final String projectId
    private final String environment
    private final String secretPath
    private final String secretName

    /**
     * @param settings the deploy/settings.yaml map
     * @throws IllegalArgumentException when a value is missing
     */
    KubeconfigCommands(Map settings) {
        credentialsId = required(settings, 'infisicalCredentialsId')
        apiUrl = required(settings, 'infisicalApiUrl')
        projectId = required(settings, 'infisicalProjectId')
        environment = required(settings, 'environment')
        secretPath = required(settings, 'secretPath')
        secretName = required(settings, 'secretName')
    }

    /** Writes the kubeconfig to a new file in /dev/shm and prints its path. Run with returnStdout: true. */
    @NonCPS
    String fetch() {
        '#!/bin/sh\n' +
            'set +x\n' +
            'set -eu\n' +
            'api=' + ShellQuote.quote(apiUrl) + '\n' +
            'token="$(jq -n \'{clientId: env.INFISICAL_CLIENT_ID, clientSecret: env.INFISICAL_CLIENT_SECRET}\' | ' +
            'curl -fsS -X POST -H \'Content-Type: application/json\' --data @- "$api/v1/auth/universal-auth/login" | ' +
            'jq -r \'.accessToken // empty\')"\n' +
            'if [ -z "$token" ]; then\n' +
            '  echo "Infisical login returned no token." >&2\n' +
            '  exit 1\n' +
            'fi\n' +
            'umask 077\n' +
            'file="$(mktemp /dev/shm/kubeconfig.XXXXXX)"\n' +
            'printf \'Authorization: Bearer %s\\n\' "$token" | ' +
            'curl -fsS -G -H @- ' +
            '--data-urlencode ' + ShellQuote.quote('workspaceId=' + projectId) + ' ' +
            '--data-urlencode ' + ShellQuote.quote('environment=' + environment) + ' ' +
            '--data-urlencode ' + ShellQuote.quote('secretPath=' + secretPath) + ' ' +
            '"$api/v3/secrets/raw/' + secretName + '" | jq -j \'.secret.secretValue // empty\' >"$file" || true\n' +
            'if [ ! -s "$file" ]; then\n' +
            '  rm -f "$file"\n' +
            '  echo ' + ShellQuote.quote("Could not read ${secretName} from Infisical ${environment}:${secretPath}.".toString()) + ' >&2\n' +
            '  exit 1\n' +
            'fi\n' +
            'echo "$file"\n'
    }

    /** Removes the kubeconfig file that fetch made. */
    @NonCPS
    String remove(String file) {
        'rm -f ' + ShellQuote.quote(file)
    }

    @NonCPS
    private static String required(Map settings, String key) {
        Object value = settings[key]
        if (value == null || value.toString().isEmpty()) {
            throw new IllegalArgumentException("deploy/settings.yaml must define ${key}")
        }
        return value.toString()
    }
}
