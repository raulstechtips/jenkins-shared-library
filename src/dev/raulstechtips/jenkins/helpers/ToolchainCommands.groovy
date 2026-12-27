package dev.raulstechtips.jenkins.helpers

import com.cloudbees.groovy.cps.NonCPS

/**
 * Builds the shell script that runs a project build-command or test-command for one pipeline type.
 */
class ToolchainCommands implements Serializable {
    /**
     * Installs Corepack, which Node.js 25 and later do not include, and puts its pnpm shim first on
     * PATH. Corepack runs the pnpm version named in the packageManager field of package.json. Both
     * go under HOME because the agent user cannot write to /usr/local.
     */
    static final String PNPM_SETUP = '''export COREPACK_ENABLE_DOWNLOAD_PROMPT=0 PATH="$HOME/.local/bin:$PATH"
mkdir -p "$HOME/.local/bin"
npm install --global --prefix "$HOME/.local" corepack@0.37.0
corepack enable --install-directory "$HOME/.local/bin" pnpm
'''

    /**
     * Tells whether the commands of a pipeline type need the github-app token as GH_TOKEN.
     *
     * @param type the pipeline type
     * @return true for python and node, whose dependencies can come from private GitHub repos
     */
    @NonCPS
    static boolean usesGitHubToken(String type) {
        type == 'python' || type == 'node'
    }

    /**
     * Returns the script to pass to sh for a project command.
     *
     * For python and node it starts with JenkinsBot.GIT_AUTH, so git rewrites HTTPS and SSH GitHub
     * URLs to use GH_TOKEN in that process only, then turns tracing back on. For node PNPM_SETUP
     * comes next. For any other type it is the command unchanged.
     *
     * @param type the pipeline type
     * @param command the build-command or test-command
     * @return the script
     */
    @NonCPS
    static String script(String type, String command) {
        if (type == 'python') {
            return JenkinsBot.GIT_AUTH + 'set -x\n' + command
        }
        if (type == 'node') {
            return JenkinsBot.GIT_AUTH + 'set -x\n' + PNPM_SETUP + command
        }
        command
    }
}
