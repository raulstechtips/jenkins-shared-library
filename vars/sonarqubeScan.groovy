import com.cloudbees.groovy.cps.NonCPS
import dev.raulstechtips.jenkins.helpers.ShellQuote

/**
 * Submits a branch or same-repository PR analysis from a Jenkins Git checkout.
 * The repository supplies only the project key; it does not configure the scanner.
 */
def call(Map cfg) {
    if (env.CHANGE_FORK) {
        echo 'SonarQube: skipping fork pull request'
        return
    }

    String head = 'HEAD'
    String base = null
    String targetRef = null
    List<String> analysis = []
    String changeId = env.CHANGE_ID
    String branch = changeId ? env.CHANGE_BRANCH : env.BRANCH_NAME
    String target = changeId ? env.CHANGE_TARGET : null
    // The scanner expands ${...} in property values even when the shell argument is quoted.
    if (branch?.contains('${') || target?.contains('${')) {
        error('SonarQube: cannot analyze a ref containing a property placeholder')
    }
    if (changeId) {
        if (!(changeId ==~ /[0-9]+/) || !branch || !target) {
            error('SonarQube: missing or invalid PR metadata')
        }
        Map revision = scmRevision()
        head = revision.head
        base = revision.base
        if (!(head ==~ /[a-f0-9]{40}/) || !(base ==~ /[a-f0-9]{40}/)) {
            error('SonarQube: missing or invalid PR head or base commit')
        }
        targetRef = "refs/remotes/origin/${target}".toString()
        analysis = ["-Dsonar.pullrequest.key=${changeId}".toString(),
            "-Dsonar.pullrequest.branch=${branch}".toString(),
            "-Dsonar.pullrequest.base=${target}".toString(), "-Dsonar.scm.revision=${head}".toString()]
    } else if (branch) {
        analysis = ["-Dsonar.branch.name=${branch}".toString()]
    }

    container('sonarqube') {
        // Read Git data, not a workspace file that a build step or symlink may have replaced.
        String config = ShellQuote.quote(head + ':sonar-project.properties')
        String text = sh(returnStdout: true, script: 'set -eu\n' +
            'git cat-file -e ' + ShellQuote.quote(head + '^{commit}') + '\n' +
            'if git cat-file -e ' + config + ' 2>/dev/null; then\n' +
            '  printf "\\n"\n' +
            '  git cat-file blob ' + config + '\n' +
            'fi\n')
        if (!text) {
            echo 'SonarQube: no sonar-project.properties at the analysis revision; skipping scan'
            return
        }
        String key = projectKey(text)

        String scratch = sh(returnStdout: true, script: 'mktemp -d /tmp/jenkins-sonar.XXXXXXXX').trim()
        String quotedScratch = ShellQuote.quote(scratch)
        try {
            String prepare = 'set -eu\n' +
                ': > ' + quotedScratch + '/scanner.properties\n'
            String enter = ''
            if (changeId) {
                // Use an independent Git directory and the exact SCM revisions. No remote
                // credentials, and no checkout, branch changes, or cleanup in the main workspace.
                String source = quotedScratch + '/source'
                prepare += 'git check-ref-format ' + ShellQuote.quote(targetRef) + '\n' +
                    'git init -q ' + source + '\n' +
                    'git -C ' + source + ' fetch --quiet --no-tags --no-recurse-submodules "$PWD" ' +
                    ShellQuote.quote(head) + ' ' + ShellQuote.quote(base + ':' + targetRef) + '\n' +
                    'git -C ' + source + ' -c core.hooksPath=/dev/null checkout --quiet --detach ' +
                    ShellQuote.quote(head) + '\n'
                enter = 'cd ' + source + '\n'
            }
            sh(prepare)

            List<String> args = [
                '-Dsonar.host.url=https://sonar.prod.raulstechtips.dev',
                '-Dproject.settings=' + scratch + '/scanner.properties',
                '-Dsonar.working.directory=' + scratch + '/work',
                '-Dsonar.projectKey=' + key,
                '-Dsonar.sources=.',
                '-Dsonar.exclusions=.pipeline/**,.gradle/**',
                '-Dsonar.qualitygate.wait=false'
            ] + analysis
            String command = 'set +x\nset -eu\n' + enter +
                'unset SONAR_SCANNER_JSON_PARAMS SONARQUBE_SCANNER_PARAMS\n' +
                'export SONAR_USER_HOME=' + quotedScratch + '/cache\n' +
                'exec sonar-scanner ' + args.collect { ShellQuote.quote(it) }.join(' ') + '\n'
            withCredentials([string(credentialsId: 'jenkins-sonarqube', variable: 'SONAR_TOKEN')]) {
                sh(command)
            }
        } finally {
            sh('rm -rf -- ' + quotedScratch)
        }
    }
}

@NonCPS
private String projectKey(String text) {
    Properties properties = new Properties()
    try {
        properties.load(new StringReader(text))
    } catch (IllegalArgumentException ignored) {
        throw new IllegalArgumentException('SonarQube: malformed sonar-project.properties')
    }
    String key = properties.getProperty('sonar.projectKey')?.trim()
    if (!(key ==~ /[A-Za-z0-9_.:-]*[A-Za-z_.:-][A-Za-z0-9_.:-]*/) || key.length() > 400) {
        throw new IllegalArgumentException('SonarQube: sonar-project.properties must declare a valid sonar.projectKey')
    }
    return key
}
