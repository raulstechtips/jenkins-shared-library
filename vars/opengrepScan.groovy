import com.cloudbees.groovy.cps.NonCPS
import dev.raulstechtips.jenkins.helpers.PipelineSteps
import dev.raulstechtips.jenkins.helpers.ShellQuote
import groovy.json.JsonSlurperClassic

/**
 * Runs an opengrep scan with the pinned rules for each language found in the repo.
 *
 * It reads the opengrep-rules.yaml and tools.yaml resources and picks the rule folders whose globs
 * match a file outside .git, .pipeline and chart templates. When none match, it logs that and
 * returns. In the tools container it downloads the pinned opengrep binary, checks its SHA-256, and
 * fetches the rules repo at the pinned commit. In the shell container it scans the repo, excluding
 * charts and .pipeline, into .pipeline/reports/opengrep.sarif. The scan runs with HOME set to
 * .pipeline/home, because the binary unpacks itself into $HOME/.cache and the shell image has no
 * writable home for the agent user. It marks validated SARIF as available to SonarQube.
 * Same-repository PRs with SonarQube enabled scan their exact head in an isolated checkout.
 * Strict mode fails on scanner errors, not findings.
 *
 * @param cfg the loaded pipeline config
 * @throws error (fails the build) when a resource is malformed, the download or checksum fails, the
 *     scan fails
 */
def call(Map cfg) {
    cfg.remove('opengrepSarif')
    Map rules = readYaml(text: libraryResource('dev/raulstechtips/jenkins/opengrep-rules.yaml'))
    Map tools = readYaml(text: libraryResource('dev/raulstechtips/jenkins/tools.yaml'))
    Map pins = validate(rules, tools)

    String source = null
    try {
        if (env.CHANGE_ID && !env.CHANGE_FORK && PipelineSteps.shouldRun(cfg, 'sonarqube')) {
            String head = scmRevision().head
            if (!matches(head, '[0-9a-f]{40}')) {
                error('opengrep: missing or invalid PR head commit')
            }
            container('tools') {
                // Use the shared volume, not a container-local /tmp. Fetch only from the existing
                // checkout so no remote or credentials need to be copied into this repository.
                source = sh(returnStdout: true, script: 'set -eu\n' +
                    'mkdir -p .pipeline\n' +
                    'mktemp -d .pipeline/opengrep-source.XXXXXXXX\n').trim()
                String quotedSource = ShellQuote.quote(source)
                sh('set -eu\n' +
                    'export GIT_CONFIG_NOSYSTEM=1 GIT_CONFIG_GLOBAL=/dev/null\n' +
                    'git init -q ' + quotedSource + '\n' +
                    'git -C ' + quotedSource + ' fetch --quiet --no-tags --no-recurse-submodules "$PWD" ' +
                    ShellQuote.quote(head) + '\n' +
                    'git -C ' + quotedSource + ' -c core.hooksPath=/dev/null checkout --quiet --detach ' +
                    ShellQuote.quote(head) + '\n')
            }
        }

        List folders
        if (source) {
            dir(source) {
                folders = detectFolders((Map) rules.get('languages'))
            }
        } else {
            folders = detectFolders((Map) rules.get('languages'))
        }
        if (folders.isEmpty()) {
            echo 'opengrep: no supported language found, skipping scan'
            return
        }

        runScan(pins, folders, source)
        validateReport(readFile('.pipeline/reports/opengrep.sarif'))
    } finally {
        if (source) {
            container('tools') {
                sh('rm -rf -- ' + ShellQuote.quote(source))
            }
        }
    }
    cfg.opengrepSarif = true
}

private List detectFolders(Map languages) {
    List folders = []
    for (Object folder : languages.keySet()) {
        if (detected((List) languages.get(folder))) {
            folders.add(folder.toString())
        }
    }
    return folders
}

private void runScan(Map pins, List folders, String source) {
    echo "opengrep: scanning rule folders ${folders.join(', ')}".toString()

    String dir = '.pipeline/opengrep-rules'
    String bin = '.pipeline/bin/opengrep'
    String report = '.pipeline/reports/opengrep.sarif'
    container('tools') {
        sh('set -eu\n' +
            'mkdir -p .pipeline/bin .pipeline/reports\n' +
            'curl -fsSL -o ' + ShellQuote.quote(bin) + ' ' + ShellQuote.quote(pins.url) + '\n' +
            'echo ' + ShellQuote.quote(pins.sha256 + '  ' + bin) + ' | sha256sum -c -\n' +
            'chmod +x ' + ShellQuote.quote(bin) + '\n' +
            'rm -rf ' + ShellQuote.quote(dir) + '\n' +
            'git init ' + ShellQuote.quote(dir) + '\n' +
            'git -C ' + ShellQuote.quote(dir) + ' fetch --depth 1 ' + ShellQuote.quote(pins.repo) + ' ' + ShellQuote.quote(pins.commit) + '\n' +
            'git -C ' + ShellQuote.quote(dir) + ' checkout FETCH_HEAD\n')
    }

    String prefix = source ? '"$workspace"/' : ''
    String configs = ''
    for (String folder : folders) {
        configs += ' --config ' + prefix + ShellQuote.quote(dir + '/' + folder)
    }
    container('shell') {
        sh('set -eu\n' +
            'rm -f -- ' + report + '\n' +
            'mkdir -p .pipeline/home\n' +
            (source ? 'workspace="$PWD"\ncd ' + ShellQuote.quote(source) + '\n' : '') +
            'HOME="' + (source ? '$workspace' : '$PWD') + '/.pipeline/home" ' +
            prefix + ShellQuote.quote(bin) + ' scan' + configs +
            ' --strict --no-error --sarif --output ' + prefix + report +
            ' --exclude charts --exclude .pipeline .\n' +
            'test -s ' + prefix + report + '\n')
    }
}

@NonCPS
private void validateReport(String text) {
    Object report = new JsonSlurperClassic().parseText(text)
    if (!(report instanceof Map) || report.version != '2.1.0' ||
        !report.get('$schema', '').toString().toLowerCase().contains('sarif') ||
        !(report.runs instanceof List) || report.runs.isEmpty()) {
        throw new IllegalArgumentException('opengrep did not produce a SARIF 2.1.0 report')
    }
    report.runs.each { run ->
        if (!run.tool?.driver?.name) {
            throw new IllegalArgumentException('opengrep SARIF report has no scanner name')
        }
        run.invocations?.each { invocation ->
            if (invocation.executionSuccessful == false || invocation.toolExecutionNotifications) {
                throw new IllegalArgumentException('opengrep reported scanner errors in SARIF')
            }
        }
    }
}

private boolean detected(List globs) {
    for (Object glob : globs) {
        def found = findFiles(glob: glob.toString(), excludes: '.git/**,.pipeline/**,charts/**/templates/**')
        if (found != null && found.length > 0) {
            return true
        }
    }
    return false
}

// Returns the pinned download and rules values after checking the shape of both resources.
private Map validate(Map rules, Map tools) {
    Object languages = rules == null ? null : rules.get('languages')
    if (!(languages instanceof Map) || ((Map) languages).isEmpty()) {
        error('opengrep-rules.yaml must define a non-empty languages map')
    }
    for (Object folder : ((Map) languages).keySet()) {
        Object globs = ((Map) languages).get(folder)
        if (!(globs instanceof List) || ((List) globs).isEmpty()) {
            error("opengrep-rules.yaml language folder ${folder} must list at least one glob".toString())
        }
    }
    String repo = rules.get('repo')?.toString()
    String commit = rules.get('commit')?.toString()
    if (!repo) {
        error('opengrep-rules.yaml must define repo')
    }
    if (!matches(commit, '[0-9a-f]{40}')) {
        error("opengrep-rules.yaml commit must be a 40-hex SHA, got ${commit}".toString())
    }
    Object og = tools == null ? null : tools.get('opengrep')
    String url = og instanceof Map ? ((Map) og).get('url')?.toString() : null
    String sha = og instanceof Map ? ((Map) og).get('sha256')?.toString() : null
    if (!url) {
        error('tools.yaml must define opengrep.url')
    }
    if (!matches(sha, '[0-9a-f]{64}')) {
        error("tools.yaml opengrep.sha256 must be 64 hex characters, got ${sha}".toString())
    }
    return [repo: repo, commit: commit, url: url, sha256: sha]
}

@NonCPS
private boolean matches(String value, String regex) {
    return value != null && value ==~ regex
}
