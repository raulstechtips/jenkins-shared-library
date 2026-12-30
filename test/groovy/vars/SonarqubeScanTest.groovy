package vars

import com.lesfurets.jenkins.unit.BasePipelineTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

import java.nio.file.Files

import static org.junit.jupiter.api.Assertions.*

class SonarqubeScanTest extends BasePipelineTest {
    private static final String REPORT = '.pipeline/reports/opengrep.sarif'
    private static final String SARIF_ARG = '-Dsonar.sarifReportPaths='
    private static final byte[] SARIF = ('{\r\n  "version":"2.1.0","$schema":"sarif",' +
        '"runs":[{"tool":{"driver":{"name":"opengrep–fixture"}},"results":[]}]\r\n}').getBytes('UTF-8')

    @TempDir File root
    private File workspace
    private File bin
    private File receipt
    private Map jenkinsEnv
    private Map revision
    private String activeContainer
    private boolean credentialActive
    private boolean failScan
    private List<String> tokensBound
    private List<Map> resolverCalls = []
    private String resolvedKey = 'org:project'
    private IllegalStateException resolverFailure
    private Map commits

    @Override
    @BeforeEach
    void setUp() throws Exception {
        super.setUp()
        workspace = new File(root, 'build workspace')
        workspace.mkdir()
        bin = new File(root, 'bin')
        bin.mkdir()
        receipt = new File(root, 'scan')
        File scanner = new File(bin, 'sonar-scanner')
        scanner.text = '''#!/bin/sh
set -eu
{
  printf 'pwd=%s\\n' "$PWD"
  printf 'head=%s\\n' "$(git rev-parse HEAD)"
  if test "$HAS_BASE" = true; then
    printf 'base=%s\\n' "$(git rev-parse -q --verify refs/remotes/origin/main)"
  fi
  ls -A | sed 's/^/file=/'
  printf 'token=%s\\n' "$SONAR_TOKEN"
  printf 'json=%s\\n' "${SONAR_SCANNER_JSON_PARAMS-unset}"
  printf '%s\\n' "$@"
  for arg in "$@"; do
    case "$arg" in
      -Dproject.settings=*) test ! -s "${arg#*=}" && test -f "${arg#*=}" || exit 21 ;;
      -Dsonar.sarifReportPaths=*)
        report=${arg#*=}
        test ! -L "$report" && test -f "$report" && test -r "$report" && test -s "$report" || exit 23
        cp "$report" "$RECEIPT.sarif"
        ;;
    esac
  done
} > "$RECEIPT"
exit "$SCANNER_EXIT"
'''
        assertTrue(scanner.setExecutable(true))

        jenkinsEnv = [BRANCH_NAME: 'main']
        binding.setVariable('env', jenkinsEnv)
        tokensBound = []
        helper.registerAllowedMethod('container', [String, Closure]) { String name, Closure body ->
            activeContainer = name
            try {
                body.call()
            } finally {
                activeContainer = null
            }
        }
        helper.registerAllowedMethod('string', [Map]) { Map args -> args }
        helper.registerAllowedMethod('withCredentials', [List, Closure]) { List bindings, Closure body ->
            assertEquals([[credentialsId: 'jenkins-sonarqube', variable: 'SONAR_TOKEN']], bindings)
            tokensBound << bindings[0].credentialsId
            credentialActive = true
            try {
                body.call()
            } finally {
                credentialActive = false
            }
        }
        helper.registerAllowedMethod('scmRevision', []) {
            assertNotNull(revision, 'branch builds must not request a PR revision')
            revision
        }
        helper.registerAllowedMethod('sonarqubeProjectKey', [Map]) { Map cfg ->
            assertTrue(tokensBound.isEmpty(), 'resolve the project key before binding the scanner token')
            resolverCalls << cfg
            if (resolverFailure) {
                throw resolverFailure
            }
            resolvedKey
        }
        helper.registerAllowedMethod('error', [String]) { String message ->
            throw new IllegalArgumentException(message)
        }
        helper.registerAllowedMethod('sh', [Map]) { Map args -> runStep(args.script as String) }
        helper.registerAllowedMethod('sh', [String]) { String command -> runStep(command) }
        commits = new ProcessBuilder('/bin/sh', '-c', 'command -v git').start().waitFor() == 0 ?
            nativeFixture() : portableFixture()
    }

    @Test
    void branchUsesExactProjectKeyWithoutLoadingRepositoryScannerSettings() {
        resolvedKey = 'example_repo_09d9e86f-9b20-4fc0-b49e-87ee4e2b2c76'
        new File(workspace, 'sonar-project.properties').text = '''sonar.projectKey=untrusted-project
sonar.host.url=https://untrusted.invalid
sonar.scanner.javaExePath=./repository-script
sonar.qualitygate.wait=true
'''
        jenkinsEnv.BRANCH_NAME = 'feature/DEVSECOPS-250'
        new File(workspace, '.next').mkdir()
        new File(workspace, '.next/output.js').text = 'build output'
        writeReport()
        Map cfg = ['sonar-host-url': 'https://also-untrusted.invalid', 'sonar-credentials-id': 'override',
            opengrepSarif: false]

        scan(cfg)

        List<String> args = receipt.readLines()
        assertEquals([cfg], resolverCalls)
        assertEquals(["-Dsonar.projectKey=${resolvedKey}".toString()], args.findAll { it.startsWith('-Dsonar.projectKey=') })
        assertTrue(args.contains('-Dsonar.host.url=https://sonar.prod.raulstechtips.dev'))
        assertTrue(args.contains('-Dsonar.branch.name=feature/DEVSECOPS-250'))
        assertTrue(args.contains('-Dsonar.qualitygate.wait=false'))
        assertTrue(args.contains('token=fixture-token'))
        assertTrue(args.contains('json=unset'))
        assertFalse(args.any { it.contains('untrusted.invalid') || it.startsWith('-Dsonar.pullrequest.') })
        assertTrue(args.contains("head=${commits.merge}".toString()))
        assertEquals(['head-only.txt', 'source.txt', 'target-only.txt'], scannedFiles())
        assertFalse(scanDirectory().exists())
        assertFalse(scanSettings().exists())
        assertTrue(sarifArgs().isEmpty(), 'disabled import ignores a stale workspace report')
    }

    @Test
    void branchImportsOnlyTheFixedWorkspaceReportFromScratch() {
        writeReport()

        scan([opengrepSarif: true, 'sonar.sarifReportPaths': 'untrusted.sarif'])

        assertStagedReport()
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    void prScansActualHeadAndImportsOnlyWhenOpengrepProducedAReport(boolean produced) {
        new File(workspace, 'other-stage-output').text = 'keep me'
        writeReport()
        jenkinsEnv.putAll(BRANCH_NAME: 'PR-42', CHANGE_ID: '42', CHANGE_BRANCH: 'feature/DEVSECOPS-250',
            CHANGE_TARGET: 'main')
        revision = [head: commits.head, base: commits.base]
        resolvedKey = 'org:pr-project'

        scan(produced ? [opengrepSarif: true] : [:])

        assertTrue(receipt.readLines().containsAll([
            "head=${commits.head}".toString(), "base=${commits.base}".toString(), '-Dsonar.projectKey=org:pr-project',
            '-Dsonar.pullrequest.key=42', '-Dsonar.pullrequest.branch=feature/DEVSECOPS-250',
            '-Dsonar.pullrequest.base=main', "-Dsonar.scm.revision=${commits.head}".toString()
        ]))
        assertEquals(['head-only.txt', 'source.txt'], scannedFiles())
        assertFalse(receipt.readLines().any { it.startsWith('-Dsonar.branch.name=') })
        assertEquals(commits.merge, git('rev-parse', 'HEAD'))
        assertEquals('keep me', new File(workspace, 'other-stage-output').text)
        assertFalse(scanDirectory().exists())
        if (produced) {
            assertStagedReport()
        } else {
            assertTrue(sarifArgs().isEmpty(), 'skipped Opengrep ignores a stale workspace report')
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ['missing', 'empty', '.pipeline', '.pipeline/reports', '.pipeline/reports/opengrep.sarif'])
    void enabledImportRejectsMissingEmptyOrSymlinkedReportBeforeCredentials(String invalid) {
        File report = new File(workspace, REPORT)
        if (invalid == 'empty') {
            report.parentFile.mkdirs()
            assertTrue(report.createNewFile())
        } else if (invalid != 'missing') {
            File link = new File(workspace, invalid)
            File backing = new File(root, 'outside')
            File elsewhere = new File(backing, REPORT)
            elsewhere.parentFile.mkdirs()
            elsewhere.bytes = SARIF
            link.parentFile.mkdirs()
            Files.createSymbolicLink(link.toPath(), new File(backing, invalid).toPath())
        }

        assertThrows(IllegalStateException) { scan([opengrepSarif: true]) }
        assertNotResolvedOrScanned()
    }

    @Test
    void forkSkipsProjectResolutionAndNeverBindsTheGlobalCredential() {
        jenkinsEnv.putAll(CHANGE_FORK: 'external-owner', CHANGE_ID: '42')

        scan([opengrepSarif: true])

        assertNotResolvedOrScanned()
    }

    @Test
    void scansWithoutRepositoryProperties() {
        scan()

        assertTrue(receipt.readLines().contains('-Dsonar.projectKey=org:project'))
    }

    @Test
    void resolverFailurePropagatesWithoutScanning() {
        resolverFailure = new IllegalStateException('project lookup failed')

        assertSame(resolverFailure, assertThrows(IllegalStateException) { scan() })
        assertTrue(tokensBound.isEmpty())
        assertFalse(receipt.exists())
    }

    @Test
    void invalidProjectKeyFailsBeforeBindingCredential() {
        [null, '123', 'bad;key', 'org:${env.SONAR_TOKEN}', 'a' * 401].each { String key ->
            resolvedKey = key

            assertThrows(IllegalArgumentException) { scan() }
            assertTrue(tokensBound.isEmpty())
            assertFalse(receipt.exists())
        }
    }

    @Test
    void refCannotInjectScannerPropertyExpansion() {
        jenkinsEnv.BRANCH_NAME = 'feature/${env.SONAR_TOKEN}'

        assertThrows(IllegalArgumentException) { scan() }
        assertNotResolvedOrScanned()
    }

    @Test
    void invalidPrRevisionFailsBeforeProjectResolution() {
        jenkinsEnv.putAll(CHANGE_ID: '42', CHANGE_BRANCH: 'feature/example', CHANGE_TARGET: 'main')
        revision = [head: 'bad-head', base: 'a' * 40]

        assertThrows(IllegalArgumentException) { scan() }
        assertNotResolvedOrScanned()
    }

    @Test
    void scannerFailurePropagatesAndRemovesScratchFiles() {
        failScan = true

        assertThrows(IllegalStateException) { scan() }
        assertTrue(receipt.exists())
        assertFalse(scanSettings().exists())
    }

    private void assertNotResolvedOrScanned() {
        assertTrue(resolverCalls.isEmpty())
        assertTrue(tokensBound.isEmpty())
        assertFalse(receipt.exists())
    }

    private void writeReport() {
        File report = new File(workspace, REPORT)
        report.parentFile.mkdirs()
        report.bytes = SARIF
    }

    private List<String> sarifArgs() {
        receipt.readLines().findAll { it.startsWith(SARIF_ARG) }
    }

    private void assertStagedReport() {
        File staged = new File(scanSettings().parentFile, 'opengrep.sarif')
        assertEquals([SARIF_ARG + staged.absolutePath], sarifArgs())
        assertFalse(staged.canonicalFile.toPath().startsWith(scanDirectory().canonicalFile.toPath()))
        assertArrayEquals(SARIF, new File(receipt.path + '.sarif').bytes)
        assertFalse(staged.exists())
    }

    private Map nativeFixture() {
        git('init', '-q', '-b', 'main')
        git('config', 'user.email', 'test@example.invalid')
        git('config', 'user.name', 'Scanner Test')
        git('config', 'commit.gpgsign', 'false')
        commit('source.txt', 'baseline')
        git('checkout', '-q', '-b', 'feature/DEVSECOPS-250')
        commit('head-only.txt', 'PR file')
        String head = git('rev-parse', 'HEAD')
        git('checkout', '-q', 'main')
        commit('target-only.txt', 'target file')
        String base = git('rev-parse', 'HEAD')
        git('checkout', '-q', '--detach', base)
        git('merge', '-q', '--no-ff', '--no-edit', head)
        [head: head, base: base, merge: git('rev-parse', 'HEAD')]
    }

    private Map portableFixture() {
        Map shas = [head: 'a' * 40, base: 'b' * 40, merge: 'c' * 40]
        File gitDir = new File(workspace, '.git')
        [(shas.head): ['source.txt', 'head-only.txt'],
            (shas.merge): ['source.txt', 'head-only.txt', 'target-only.txt']].each { sha, names ->
            File tree = new File(gitDir, 'tree-' + sha)
            tree.mkdirs()
            names.each { String name -> new File(tree, name).text = name }
        }
        new File(gitDir, 'pr-base').text = shas.base + '\n'
        new File(gitDir, 'HEAD').text = shas.merge + '\n'
        // The JDK agent has no Git. Model only the scanner's local fetch and detached checkout.
        File stub = new File(bin, 'git')
        stub.text = '''#!/bin/sh
set -eu
case "$1:$2" in
  check-ref-format:refs/remotes/origin/main) test "$#" = 2 ;;
  init:-q) test "$#" = 3; mkdir -p "$3/.git/refs/remotes/origin" ;;
  -C:*)
    dest=$2; shift 2
    case "$1" in
      fetch)
        test "$2 $3 $4" = '--quiet --no-tags --no-recurse-submodules'
        test "$5" = "$PWD"
        revision=$6
        if test "$revision" = HEAD; then revision=$(cat "$5/.git/HEAD"); fi
        cp -R "$5/.git/tree-$revision" "$dest/.git/tree"
        printf '%s\\n' "$revision" > "$dest/.git/FETCH_HEAD"
        if test "$#" != 6; then
          test "$#" = 7
          test "$7" = "$(cat "$5/.git/pr-base"):refs/remotes/origin/main"
          cp "$5/.git/pr-base" "$dest/.git/refs/remotes/origin/main"
        fi
        ;;
      -c)
        test "$#" = 6
        test "$2 $3 $4 $5" = 'core.hooksPath=/dev/null checkout --quiet --detach'
        test "$6" = FETCH_HEAD
        cp "$dest/.git/tree/"* "$dest/"
        cp "$dest/.git/FETCH_HEAD" "$dest/.git/HEAD"
        ;;
      *) exit 90 ;;
    esac ;;
  rev-parse:HEAD) cat .git/HEAD ;;
  rev-parse:-q) cat ".git/$4" ;;
  *) exit 90 ;;
esac
'''
        assertTrue(stub.setExecutable(true))
        shas
    }

    private void scan(Map cfg = [:]) {
        loadScript('vars/sonarqubeScan.groovy').call(cfg)
    }

    private List<String> scannedFiles() {
        receipt.readLines().findAll { it.startsWith('file=') && it != 'file=.git' }
            .collect { it.substring('file='.length()) }.sort()
    }

    private File scanDirectory() {
        new File(receipt.readLines().find { it.startsWith('pwd=') }.substring('pwd='.length()))
    }

    private File scanSettings() {
        new File(receipt.readLines().find { it.startsWith('-Dproject.settings=') }
            .substring('-Dproject.settings='.length()))
    }

    private String runStep(String script) {
        assertEquals('sonarqube', activeContainer)
        assertEquals(script.contains('exec sonar-scanner '), credentialActive, 'only scanner runs with token')
        ProcessBuilder builder = new ProcessBuilder('/bin/sh', '-c', script)
        builder.environment().putAll([
            PATH: bin.absolutePath + ':' + System.getenv('PATH'),
            RECEIPT: receipt.absolutePath,
            SCANNER_EXIT: failScan ? '17' : '0',
            HAS_BASE: (jenkinsEnv.CHANGE_ID != null).toString(),
            SONAR_SCANNER_JSON_PARAMS: '{"sonar.host.url":"https://untrusted.invalid"}'
        ])
        if (credentialActive) {
            builder.environment().put('SONAR_TOKEN', 'fixture-token')
        }
        execute(builder)
    }

    private void commit(String path, String contents) {
        new File(workspace, path).text = contents
        git('add', path)
        git('commit', '-qm', 'fixture ' + path)
    }

    private String git(String... args) {
        File stub = new File(bin, 'git')
        execute(new ProcessBuilder([stub.exists() ? stub.absolutePath : 'git'] + args.toList())).trim()
    }

    private String execute(ProcessBuilder builder) {
        Process process = builder.directory(workspace).redirectErrorStream(true).start()
        String output = process.inputStream.getText('UTF-8')
        int status = process.waitFor()
        if (status != 0) {
            throw new IllegalStateException("command exited ${status}: ${output}")
        }
        return output
    }
}
