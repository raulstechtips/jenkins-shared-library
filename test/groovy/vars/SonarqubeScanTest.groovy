package vars

import com.lesfurets.jenkins.unit.BasePipelineTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

import static org.junit.jupiter.api.Assertions.*

class SonarqubeScanTest extends BasePipelineTest {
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
  printf 'base=%s\\n' "$(git rev-parse -q --verify refs/remotes/origin/main || :)"
  printf 'token=%s\\n' "$SONAR_TOKEN"
  printf 'json=%s\\n' "${SONAR_SCANNER_JSON_PARAMS-unset}"
  printf '%s\\n' "$@"
  for arg in "$@"; do
    case "$arg" in
      -Dproject.settings=*) test ! -s "${arg#*=}" && test -f "${arg#*=}" || exit 21 ;;
    esac
  done
} > "$RECEIPT"
exit "$SCANNER_EXIT"
'''
        assertTrue(scanner.setExecutable(true))

        git('init', '-q', '-b', 'main')
        git('config', 'user.email', 'test@example.invalid')
        git('config', 'user.name', 'Scanner Test')
        git('config', 'commit.gpgsign', 'false')
        commit('source.txt', 'baseline')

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
        helper.registerAllowedMethod('error', [String]) { String message ->
            throw new IllegalArgumentException(message)
        }
        helper.registerAllowedMethod('sh', [Map]) { Map args -> runStep(args.script as String) }
        helper.registerAllowedMethod('sh', [String]) { String command -> runStep(command) }
    }

    @Test
    void branchUsesExactProjectKeyWithoutLoadingRepositoryScannerSettings() {
        String key = 'example_repo_09d9e86f-9b20-4fc0-b49e-87ee4e2b2c76'
        commit('sonar-project.properties', """sonar.projectKey: ${key}
sonar.host.url=https://untrusted.invalid
sonar.scanner.javaExePath=./repository-script
sonar.qualitygate.wait=true
""")
        jenkinsEnv.BRANCH_NAME = 'feature/DEVSECOPS-250'

        scan(['sonar-host-url': 'https://also-untrusted.invalid', 'sonar-credentials-id': 'override'])

        List<String> args = receipt.readLines()
        assertTrue(args.contains("-Dsonar.projectKey=${key}".toString()))
        assertTrue(args.contains('-Dsonar.host.url=https://sonar.prod.raulstechtips.dev'))
        assertTrue(args.contains('-Dsonar.branch.name=feature/DEVSECOPS-250'))
        assertTrue(args.contains('-Dsonar.qualitygate.wait=false'))
        assertTrue(args.contains('token=fixture-token'))
        assertTrue(args.contains('json=unset'))
        assertFalse(args.any { it.contains('untrusted.invalid') || it.startsWith('-Dsonar.pullrequest.') })
        assertEquals(workspace.canonicalPath, scanDirectory().canonicalPath)
        assertFalse(scanSettings().exists())
    }

    @Test
    void prScansActualHeadWithTargetRefAndLeavesSyntheticMergeUntouched() {
        git('checkout', '-q', '-b', 'feature/DEVSECOPS-250')
        commit('sonar-project.properties', 'sonar.projectKey=org:pr-project\n')
        String head = git('rev-parse', 'HEAD')
        git('checkout', '-q', 'main')
        commit('target-only.txt', 'target file')
        String base = git('rev-parse', 'HEAD')
        git('checkout', '-q', '--detach', base)
        git('merge', '-q', '--no-ff', '--no-edit', head)
        String merge = git('rev-parse', 'HEAD')
        new File(workspace, 'other-stage-output').text = 'keep me'
        jenkinsEnv.putAll(BRANCH_NAME: 'PR-42', CHANGE_ID: '42', CHANGE_BRANCH: 'feature/DEVSECOPS-250',
            CHANGE_TARGET: 'main')
        revision = [head: head, base: base]

        scan()

        assertTrue(receipt.readLines().containsAll([
            "head=${head}".toString(), "base=${base}".toString(), '-Dsonar.projectKey=org:pr-project',
            '-Dsonar.pullrequest.key=42', '-Dsonar.pullrequest.branch=feature/DEVSECOPS-250',
            '-Dsonar.pullrequest.base=main', "-Dsonar.scm.revision=${head}".toString()
        ]))
        assertFalse(receipt.readLines().any { it.startsWith('-Dsonar.branch.name=') })
        assertEquals(merge, git('rev-parse', 'HEAD'))
        assertEquals('keep me', new File(workspace, 'other-stage-output').text)
        assertFalse(scanDirectory().exists())
    }

    @Test
    void forkNeverBindsTheGlobalCredentialEvenWithAProjectKey() {
        commit('sonar-project.properties', 'sonar.projectKey=example_imported\n')
        jenkinsEnv.putAll(CHANGE_FORK: 'external-owner', CHANGE_ID: '42')

        scan()

        assertTrue(tokensBound.isEmpty())
        assertFalse(receipt.exists())
    }

    @Test
    void absentProjectKeyFileSkipsWithoutBindingCredential() {
        scan()

        assertTrue(tokensBound.isEmpty())
        assertFalse(receipt.exists())
    }

    @Test
    void invalidProjectKeyFailsBeforeBindingCredential() {
        commit('sonar-project.properties', 'sonar.projectKey=bad;key\n')

        assertThrows(IllegalArgumentException) { scan() }
        assertTrue(tokensBound.isEmpty())
        assertFalse(receipt.exists())
    }

    @Test
    void refCannotInjectScannerPropertyExpansion() {
        commit('sonar-project.properties', 'sonar.projectKey=org:project\n')
        jenkinsEnv.BRANCH_NAME = 'feature/${env.SONAR_TOKEN}'

        assertThrows(IllegalArgumentException) { scan() }
        assertTrue(tokensBound.isEmpty())
        assertFalse(receipt.exists())
    }

    @Test
    void scannerFailurePropagatesAndRemovesScratchFiles() {
        commit('sonar-project.properties', 'sonar.projectKey=org:project\n')
        failScan = true

        assertThrows(IllegalStateException) { scan() }
        assertTrue(receipt.exists())
        assertFalse(scanSettings().exists())
    }

    private void scan(Map cfg = [:]) {
        loadScript('vars/sonarqubeScan.groovy').call(cfg)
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
        execute(new ProcessBuilder(['git'] + args.toList())).trim()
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
