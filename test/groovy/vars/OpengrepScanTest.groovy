package vars

import com.lesfurets.jenkins.unit.BasePipelineTest
import java.util.regex.Matcher
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.yaml.snakeyaml.Yaml

import java.util.regex.Pattern

import static org.junit.jupiter.api.Assertions.*

class OpengrepScanTest extends BasePipelineTest {
    private static final String RULES_PATH = 'dev/raulstechtips/jenkins/opengrep-rules.yaml'
    private static final String TOOLS_PATH = 'dev/raulstechtips/jenkins/tools.yaml'
    private static final String REPORT = '.pipeline/reports/opengrep.sarif'
    private static final String SOURCE = '.pipeline/opengrep-source.test'
    private static final String HEAD = '1234567890abcdef1234567890abcdef12345678'

    private List<String> files
    private List<String> headFiles
    private List<Map> findFilesCalls
    private List<Map> shCalls
    private List<String> libraryResources
    private List<String> readFiles
    private String currentContainer
    private String currentDir
    private Map jenkinsEnv
    private String revisionHead
    private String rulesText
    private String toolsText
    private String reportText
    private Map cfg
    private boolean scannerFailure

    @Override
    @BeforeEach
    void setUp() throws Exception {
        super.setUp()
        files = []
        headFiles = []
        findFilesCalls = []
        shCalls = []
        libraryResources = []
        readFiles = []
        currentContainer = null
        currentDir = null
        jenkinsEnv = [:]
        binding.setVariable('env', jenkinsEnv)
        revisionHead = HEAD
        rulesText = new File('resources/' + RULES_PATH).text
        toolsText = new File('resources/' + TOOLS_PATH).text
        // Native SARIF fields used by SecObserve v1.68's generic SARIF parser.
        reportText = '''{
          "$schema":"https://json.schemastore.org/sarif-2.1.0.json","version":"2.1.0",
          "runs":[{
            "tool":{"driver":{"name":"Opengrep OSS","semanticVersion":"1.32.0","rules":[{
              "id":"bash.demo","name":"bash.demo","defaultConfiguration":{"level":"warning"},
              "shortDescription":{"text":"Example rule"},"properties":{"tags":["CWE-78"]}
            }]}},
            "invocations":[{"executionSuccessful":true,"toolExecutionNotifications":[]}],
            "results":[{"ruleId":"bash.demo","message":{"text":"Example finding"},
              "locations":[{"physicalLocation":{"artifactLocation":{"uri":"a.sh"},
                "region":{"startLine":1,"endLine":1}}}]}]
          }]
        }'''
        cfg = [securityReports: [], 'pipeline-steps': [sonarqube: false]]
        scannerFailure = false

        helper.registerAllowedMethod('libraryResource', [String]) { String path ->
            libraryResources << path
            if (path == RULES_PATH) {
                return rulesText
            }
            if (path == TOOLS_PATH) {
                return toolsText
            }
            throw new IllegalArgumentException('unexpected libraryResource ' + path)
        }
        helper.registerAllowedMethod('readYaml', [Map]) { Map args ->
            new Yaml().load(args.text as String)
        }
        helper.registerAllowedMethod('findFiles', [Map]) { Map args ->
            findFilesCalls << args
            List<Pattern> excludes = splitGlobs(args.excludes as String).collect { globToRegex(it) }
            Pattern include = globToRegex(args.glob as String)
            (currentDir == SOURCE ? headFiles : files).findAll { String f ->
                include.matcher(f).matches() && !excludes.any { it.matcher(f).matches() }
            }.collect { String f -> [path: f, name: f.tokenize('/').last()] } as Object[]
        }
        helper.registerAllowedMethod('dir', [String, Closure]) { String path, Closure body ->
            currentDir = path
            try {
                body.call()
            } finally {
                currentDir = null
            }
        }
        helper.registerAllowedMethod('scmRevision', []) { -> [head: revisionHead, base: 'b' * 40] }
        helper.registerAllowedMethod('sh', [Map]) { Map args ->
            shCalls << [container: currentContainer, script: args.script]
            assertTrue(args.returnStdout)
            SOURCE + '\n'
        }
        helper.registerAllowedMethod('container', [String, Closure]) { String name, Closure body ->
            String previous = currentContainer
            currentContainer = name
            try {
                body.call()
            } finally {
                currentContainer = previous
            }
        }
        helper.registerAllowedMethod('sh', [String]) { String script ->
            shCalls << [container: currentContainer, script: script]
            if (scannerFailure && currentContainer == 'shell') {
                throw new IllegalStateException('scanner unavailable')
            }
            0
        }
        helper.registerAllowedMethod('readFile', [String]) { String path ->
            assertNull(currentDir, 'read the report from the original workspace')
            assertFalse(cfg.opengrepSarif as boolean, 'do not publish before reading and validating SARIF')
            readFiles << path
            reportText
        }
        helper.registerAllowedMethod('error', [String]) { String message ->
            throw new IllegalArgumentException(message)
        }
    }

    private static List<String> splitGlobs(String csv) {
        csv == null ? [] : csv.split(',').collect { it.trim() }.findAll { it }
    }

    // Ant-style glob: '**/' spans zero or more directories, '**' spans anything, '*' stays in one segment.
    private static Pattern globToRegex(String glob) {
        StringBuilder sb = new StringBuilder()
        int i = 0
        while (i < glob.length()) {
            if (glob.startsWith('**/', i)) {
                sb.append('(.*/)?')
                i += 3
            } else if (glob.startsWith('**', i)) {
                sb.append('.*')
                i += 2
            } else if (glob.charAt(i) == (char) '*') {
                sb.append('[^/]*')
                i++
            } else {
                sb.append(Pattern.quote(String.valueOf(glob.charAt(i))))
                i++
            }
        }
        Pattern.compile(sb.toString())
    }

    private def scan(List failOn = []) {
        cfg['opengrep-fail-on'] = failOn
        loadScript('vars/opengrepScan.groovy').call(cfg)
    }

    private List<Map> inContainer(String name) {
        shCalls.findAll { it.container == name }
    }

    private String scanCommand() {
        List<Map> scans = inContainer('shell')
        assertEquals(1, scans.size(), 'expected exactly one sh call in container shell')
        scans[0].script as String
    }

    private List<String> configValues(String command) {
        def m = command =~ /--config\s+'([^']*)'/
        m.collect { it[1] as String }
    }

    private List<String> echoes() {
        helper.callStack.findAll { it.methodName == 'echo' }.collect { it.args[0].toString() }
    }

    @Test
    void bashAndDockerfileSelectOnlyThoseFolders() {
        files = ['scripts/run.sh', 'Dockerfile', 'README.md']

        scan()

        assertEquals(['.pipeline/opengrep-rules/bash', '.pipeline/opengrep-rules/dockerfile'],
            configValues(scanCommand()).sort())
    }

    @Test
    void readsBothLibraryResourcesAndParsesThemWithReadYaml() {
        files = ['a.sh']

        scan()

        assertTrue(libraryResources.containsAll([RULES_PATH, TOOLS_PATH]))
        assertTrue(shCalls.any { it.script.contains('https://github.com/opengrep/opengrep-rules.git') },
            'repo url must come from the parsed rules yaml')
    }

    @Test
    void detectionUsesMapGlobsAndExcludesGitPipelineAndChartTemplates() {
        files = ['a.sh']

        scan()

        assertEquals(['**/*.sh', '**/Dockerfile', '**/*.Dockerfile', '**/Dockerfile.*', '**/*.yaml', '**/*.yml',
            '**/*.py', '**/*.java', '**/*.js', '**/*.ts', '**/*.go'].sort(), findFilesCalls*.glob.sort())
        findFilesCalls.each { Map call ->
            assertEquals(['.git/**', '.pipeline/**', 'charts/**/templates/**'], splitGlobs(call.excludes as String))
        }
    }

    @Test
    void chartTemplatesGitAndPipelineFilesDoNotSelectLanguages() {
        files = ['charts/app/templates/cm.yaml', 'charts/app/templates/_helpers.sh', '.git/hooks/pre.sh',
            '.pipeline/bin/x.py']

        scan()

        assertTrue(shCalls.isEmpty(), 'nothing should run when only excluded files exist')
    }

    @Test
    void yamlOutsideChartTemplatesIsDetected() {
        files = ['charts/app/values.yaml', 'charts/app/templates/cm.yaml']

        scan()

        assertEquals(['.pipeline/opengrep-rules/yaml'], configValues(scanCommand()))
    }

    @Test
    void noLanguageLogsAndReturnsWithoutContainersOrReport() {
        files = ['README.md', 'LICENSE']
        cfg.opengrepSarif = true

        def result = scan(['ERROR'])

        assertTrue(shCalls.isEmpty())
        assertTrue(readFiles.isEmpty())
        assertTrue(cfg.securityReports.empty)
        assertFalse(cfg.opengrepSarif as boolean)
        assertTrue(echoes().any { it.toLowerCase().contains('no ') && it.toLowerCase().contains('language') },
            'a log line explaining the skip is expected: ' + echoes())
        assertNull(result)
    }

    @Test
    void toolsContainerDownloadsVerifiesAndPinsRules() {
        files = ['a.sh']

        scan()

        List<Map> tools = inContainer('tools')
        assertEquals(1, tools.size())
        String script = tools[0].script
        Map toolsYaml = new Yaml().load(toolsText)
        Map rules = new Yaml().load(rulesText)
        String sha = toolsYaml.opengrep.sha256
        assertTrue(script.startsWith('set -eu') || script.startsWith('set -e'), script)
        assertTrue(script.contains("curl -fsSL -o '.pipeline/bin/opengrep' '${toolsYaml.opengrep.url}'".toString()), script)
                assertTrue(script.contains("echo '${sha}  .pipeline/bin/opengrep' | sha256sum -c -".toString()), script)
        assertTrue((script =~ /sha256sum\s+-c/).find(), 'sha256sum -c check expected')
        assertTrue(script.contains("chmod +x '.pipeline/bin/opengrep'"))
        assertTrue(script.indexOf('sha256sum') < script.indexOf('chmod +x'), 'verify before chmod')
        assertTrue(script.contains("git init '.pipeline/opengrep-rules'"))
        assertTrue(script.contains("git -C '.pipeline/opengrep-rules' fetch --depth 1 '${rules.repo}' '${rules.commit}'".toString()), script)
        assertTrue(script.contains("git -C '.pipeline/opengrep-rules' checkout FETCH_HEAD"))
        assertTrue(shCalls.indexOf(tools[0]) < shCalls.indexOf(inContainer('shell')[0]), 'tools runs before shell')
    }

    @Test
    void shellContainerRunsExactScanCommand() {
        files = ['x.sh']

        scan()

        assertTrue(scanCommand().contains("'.pipeline/bin/opengrep' scan --config '.pipeline/opengrep-rules/bash' " +
            '--strict --no-error --sarif --output .pipeline/reports/opengrep.sarif --exclude charts --exclude .pipeline .'), scanCommand())
        assertTrue(scanCommand().contains('mkdir -p .pipeline/home\nHOME="$PWD/.pipeline/home" \'.pipeline/bin/opengrep\' scan'),
            'the scan needs a writable HOME for the self-unpacking binary: ' + scanCommand())
        assertTrue(inContainer('tools').every { !it.script.contains('opengrep scan') })
    }

    @Test
    void neverUsesRegistryRules() {
        files = ['a.sh', 'Dockerfile', 'a.yaml', 'a.py', 'A.java', 'a.js', 'a.ts', 'a.go']

        scan()

        String all = shCalls*.script.join('\n')
        assertFalse((all =~ /--config\s+'?(auto|p\/|r\/|https?:)/).find(), all)
        assertFalse(all.contains('semgrep.dev'))
        List<String> configs = configValues(scanCommand())
        assertEquals(8, configs.size())
        configs.each { assertTrue(it.startsWith('.pipeline/opengrep-rules/'), it) }
    }

    @ParameterizedTest
    @ValueSource(strings = ['ERROR', 'WARNING', 'INFO'])
    void publishesCompatibleSarifForSonarWithoutChangingSecurityReports(String severity) {
        files = ['a.sh']
        cfg.securityReports << [path: 'existing.sarif', service: 'trivy-config:test']

        scan([severity])

        assertEquals([REPORT], readFiles)
        assertEquals(true, cfg.opengrepSarif)
        assertEquals([[path: 'existing.sarif', service: 'trivy-config:test']], cfg.securityReports)
        assertTrue(scanCommand().contains('--strict --no-error'))
    }

    @Test
    void operationalShellErrorsFailWithoutRegisteringReport() {
        files = ['a.sh']
        cfg.opengrepSarif = true
        scannerFailure = true

        assertThrows(IllegalStateException) { scan() }

        assertTrue(cfg.securityReports.empty)
        assertFalse(cfg.opengrepSarif as boolean)
        assertTrue(readFiles.empty)
    }

    @Test
    void sarifScannerErrorsFailEvenIfProcessReturnsSuccess() {
        files = ['a.sh']
        reportText = reportText.replace('"executionSuccessful":true', '"executionSuccessful":false')

        assertThrows(IllegalArgumentException) { scan() }

        assertTrue(cfg.securityReports.empty)
        assertFalse(cfg.opengrepSarif as boolean)
    }

    @Test
    void sarifOperationalNotificationsFailEvenIfExecutionClaimsSuccess() {
        files = ['a.sh']
        reportText = reportText.replace('"toolExecutionNotifications":[]',
            '"toolExecutionNotifications":[{"level":"error","message":{"text":"parse failed"}}]')

        assertThrows(IllegalArgumentException) { scan() }

        assertTrue(cfg.securityReports.empty)
    }

    @Test
    void emptyFindingsStillPublishTheValidatedReport() {
        files = ['a.sh']
        reportText = '{"$schema":"https://json.schemastore.org/sarif-2.1.0.json","version":"2.1.0",' +
            '"runs":[{"tool":{"driver":{"name":"Opengrep OSS","rules":[]}},"results":[]}]}'
        scan()
        assertEquals(true, cfg.opengrepSarif)
        assertTrue(cfg.securityReports.empty)
    }

    @Test
    void emptyReportFailsInsteadOfClaimingSuccess() {
        files = ['a.sh']
        reportText = ''

        assertThrows(IllegalArgumentException) { scan(['ERROR']) }

        assertTrue(cfg.securityReports.empty)
    }

    @ParameterizedTest
    @ValueSource(strings = ['{}', '{"results":[]}', '{"$schema":"sarif","version":"2.1.0","runs":[]}'])
    void incompatibleReportsCannotBeRegistered(String text) {
        files = ['a.sh']
        reportText = text
        assertThrows(IllegalArgumentException) { scan() }
        assertTrue(cfg.securityReports.empty)
        assertFalse(cfg.opengrepSarif as boolean)
    }

    @Test
    void sameRepoPrDetectsAndScansOnlyTheExactHeadWithWorkspaceSarif() {
        jenkinsEnv.CHANGE_ID = '42'
        cfg['pipeline-steps'].sonarqube = true
        files = ['merge-only.py']
        headFiles = ['head-only.sh', 'charts/app/templates/ignored.yaml']

        scan()

        String tools = inContainer('tools')*.script.join('\n')
        assertTrue(tools.contains('mktemp -d .pipeline/opengrep-source.'))
        assertTrue(tools.contains("git -C '${SOURCE}' fetch --quiet --no-tags --no-recurse-submodules \"\$PWD\" '${HEAD}'"))
        assertTrue(tools.contains("checkout --quiet --detach '${HEAD}'"))
        assertFalse(tools.contains("'${'b' * 40}'"))
        String command = scanCommand()
        assertTrue(command.contains("workspace=\"\$PWD\"\ncd '${SOURCE}'\n"))
        assertEquals(['.pipeline/opengrep-rules/bash'],
            configValues(command.replace('"$workspace"/', '')))
        assertTrue(command.contains('--output "$workspace"/' + REPORT + ' --exclude charts --exclude .pipeline .'))
        assertEquals([REPORT], readFiles)
        assertEquals(true, cfg.opengrepSarif)
        assertEquals("rm -rf -- '${SOURCE}'".toString(), shCalls.last().script)
    }

    @Test
    void unsupportedPrHeadSkipsEvenWhenTheMergeContainsSupportedFiles() {
        jenkinsEnv.CHANGE_ID = '42'
        cfg['pipeline-steps'].sonarqube = true
        cfg.opengrepSarif = true
        files = ['merge-only.py']
        headFiles = ['README.md']

        scan()

        assertTrue(inContainer('shell').isEmpty())
        assertFalse(inContainer('tools').any { it.script.contains('curl ') })
        assertTrue(readFiles.isEmpty())
        assertFalse(cfg.opengrepSarif as boolean)
        assertEquals("rm -rf -- '${SOURCE}'".toString(), shCalls.last().script)
    }

    @Test
    void invalidPrHeadFailsBeforeRunningGit() {
        jenkinsEnv.CHANGE_ID = '42'
        cfg['pipeline-steps'].sonarqube = true
        revisionHead = 'HEAD; invalid'

        def failure = assertThrows(IllegalArgumentException) { scan() }

        assertTrue(failure.message.contains('invalid PR head'))
        assertTrue(shCalls.isEmpty())
        assertFalse(cfg.opengrepSarif as boolean)
    }

    @ParameterizedTest
    @ValueSource(strings = ['branch', 'fork', 'sonar-disabled'])
    void scansMainWorkspaceWhenSonarWillNotAnalyzeThePrHead(String build) {
        jenkinsEnv.CHANGE_ID = build == 'branch' ? null : '42'
        jenkinsEnv.CHANGE_FORK = build == 'fork' ? 'external' : null
        cfg['pipeline-steps'].sonarqube = build != 'sonar-disabled'
        files = ['workspace.py']
        revisionHead = 'must not be requested'

        scan()

        assertEquals(['.pipeline/opengrep-rules/python'], configValues(scanCommand()))
        assertEquals(1, inContainer('tools').size())
        assertEquals(true, cfg.opengrepSarif)
    }

    @Test
    void ruleMapWithoutLanguagesFails() {
        rulesText = 'repo: https://github.com/opengrep/opengrep-rules.git\ncommit: f1d2b562b414783763fd02a6ed2736eaed622efa\n'
        files = ['a.sh']

        def failure = assertThrows(IllegalArgumentException) { scan() }

        assertTrue(failure.message.contains('languages'), failure.message)
        assertTrue(shCalls.isEmpty())
    }

    @Test
    void languageFolderWithoutGlobsFailsNamingTheFolder() {
        rulesText = 'repo: https://github.com/opengrep/opengrep-rules.git\n' +
            'commit: f1d2b562b414783763fd02a6ed2736eaed622efa\nlanguages:\n  bash:\n  go:\n    - "**/*.go"\n'
        files = ['a.go']

        def failure = assertThrows(IllegalArgumentException) { scan() }

        assertTrue(failure.message.contains('bash'), failure.message)
        assertTrue(shCalls.isEmpty())
    }

    @Test
    void hostileFolderNameStaysInertInScanCommand() {
        rulesText = 'repo: https://github.com/opengrep/opengrep-rules.git\n' +
            'commit: f1d2b562b414783763fd02a6ed2736eaed622efa\nlanguages:\n  "x y;$(id)\'":\n    - "**/*.sh"\n'
        files = ['a.sh']

        scan()

        assertTrue(scanCommand().contains("--config '.pipeline/opengrep-rules/x y;\$(id)'\\''' --strict"), scanCommand())
    }

    @Test
    void hostileUrlAndRepoStayInertInToolsScript() {
        toolsText = toolsText.replaceFirst(/url: \S+\/opengrep_manylinux_x86/,
            Matcher.quoteReplacement('url: "https://e.com/a b;$(id)"'))
        rulesText = rulesText.replace('repo: https://github.com/opengrep/opengrep-rules.git', 'repo: "https://e.com/r;$(id)\'.git"')
        files = ['a.sh']

        scan()

        String script = inContainer('tools')[0].script
        assertTrue(script.contains("'https://e.com/a b;\$(id)'"), script)
        assertTrue(script.contains("'https://e.com/r;\$(id)'\\''.git'"), script)
    }

    @Test
    void malformedPinsFailBeforeAnyShell() {
        files = ['a.sh']
        toolsText = toolsText.replaceFirst(/(opengrep_manylinux_x86\n  version: \S+\n  sha256: )[0-9a-f]{8}/, '$1zzzzzzzz')

        assertThrows(IllegalArgumentException) { scan() }
        assertTrue(shCalls.isEmpty())

        setUp()
        files = ['a.sh']
        rulesText = rulesText.replace('commit: f1d2b562', 'commit: main; rm -rf / #')
        assertThrows(IllegalArgumentException) { scan() }
        assertTrue(shCalls.isEmpty())
    }
}
