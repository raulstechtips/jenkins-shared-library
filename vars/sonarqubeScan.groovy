import dev.raulstechtips.jenkins.helpers.ShellQuote
import dev.raulstechtips.jenkins.helpers.SourceCheckout

/**
 * Submits a branch or same-repository PR analysis from an isolated checkout of the branch commit or
 * PR head, so build output in the workspace is not analyzed.
 * Resolves the project key separately and does not load repository scanner settings.
 */
def call(Map cfg) {
    if (env.CHANGE_FORK) {
        echo 'SonarQube: skipping fork pull request'
        return
    }

    String head = 'HEAD'
    String targetRef = null
    String baseRefspec = null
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
        String base = revision.base
        if (!(head ==~ /[a-f0-9]{40}/) || !(base ==~ /[a-f0-9]{40}/)) {
            error('SonarQube: missing or invalid PR head or base commit')
        }
        targetRef = "refs/remotes/origin/${target}".toString()
        baseRefspec = base + ':' + targetRef
        analysis = ["-Dsonar.pullrequest.key=${changeId}".toString(),
            "-Dsonar.pullrequest.branch=${branch}".toString(),
            "-Dsonar.pullrequest.base=${target}".toString(), "-Dsonar.scm.revision=${head}".toString()]
    } else if (branch) {
        analysis = ["-Dsonar.branch.name=${branch}".toString()]
    }

    container('sonarqube') {
        if (changeId) {
            sh('git check-ref-format ' + ShellQuote.quote(targetRef))
        }
        boolean importSarif = Boolean.TRUE.equals(cfg.opengrepSarif)
        String scratch = sh(returnStdout: true, script: 'mktemp -d /tmp/jenkins-sonar.XXXXXXXX').trim()
        String sarif = scratch + '/opengrep.sarif'
        String quotedScratch = ShellQuote.quote(scratch)
        try {
            String prepare = 'set -eu\n' +
                ': > ' + quotedScratch + '/scanner.properties\n'
            if (importSarif) {
                // The producer's report is in the original workspace, not the isolated checkout.
                prepare += 'report=.pipeline/reports/opengrep.sarif\n' +
                    'staged=' + ShellQuote.quote(sarif) + '\n' +
                    'if ! (test ! -L .pipeline && test ! -L .pipeline/reports && test ! -L "$report" &&\n' +
                    '    test -f "$report" && test -r "$report" && test -s "$report" &&\n' +
                    '    cp -P "$report" "$staged" && test ! -L "$staged" &&\n' +
                    '    test -f "$staged" && test -r "$staged" && test -s "$staged"); then\n' +
                    '  echo "SonarQube: cannot stage a readable, nonempty Opengrep report at $report" >&2\n' +
                    '  exit 1\n' +
                    'fi\n'
            }
            String source = scratch + '/source'
            sh(prepare + SourceCheckout.commands(source, head, baseRefspec))

            String key = sonarqubeProjectKey(cfg)
            if (!(key ==~ /[A-Za-z0-9_.:-]*[A-Za-z_.:-][A-Za-z0-9_.:-]*/) || key.length() > 400) {
                error('SonarQube: resolver returned an invalid project key')
            }

            List<String> args = [
                '-Dsonar.host.url=https://sonar.prod.raulstechtips.dev',
                '-Dproject.settings=' + scratch + '/scanner.properties',
                '-Dsonar.working.directory=' + scratch + '/work',
                '-Dsonar.projectKey=' + key,
                '-Dsonar.sources=.',
                '-Dsonar.exclusions=.pipeline/**,.gradle/**',
                '-Dsonar.qualitygate.wait=false'
            ] + analysis
            if (importSarif) {
                args.add('-Dsonar.sarifReportPaths=' + sarif)
            }
            String command = 'set +x\nset -eu\ncd ' + ShellQuote.quote(source) + '\n' +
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
