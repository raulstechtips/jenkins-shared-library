package vars

import com.lesfurets.jenkins.unit.BasePipelineTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.yaml.snakeyaml.Yaml
import static org.junit.jupiter.api.Assertions.*

class ArgoDeployTest extends BasePipelineTest {
    private Map cfg
    private Map environment
    private List<Map> commands
    private List<Map> bindings
    private List<String> logs
    private List<String> yamlReads
    private String fixture
    private String chart
    private String numstat
    private Map<String, String> fixtures
    private Map<String, String> numstats
    private Set<String> missingFiles
    private List<String> checkedFiles
    private List<Integer> pushStatuses
    private boolean credentialsActive
    private String directory
    private String activeContainer
    private String failCommand
    private String stageResult
    private String warning
    private int pullRequests

    @Override
    @BeforeEach
    void setUp() throws Exception {
        super.setUp()
        cfg = ['project-name': 'jenkins', 'argo-deploy-targets': ['jenkins'], version: '1.0.1-main-abcdef0-7']
        environment = [BUILD_URL: 'https://jenkins.example/job/test/7/', BRANCH_NAME: 'main']
        binding.setVariable('env', environment)
        commands = []
        bindings = []
        logs = []
        yamlReads = []
        fixture = new File('test/resources/fixtures/argo/jenkins.yaml').text
        chart = 'jenkins'
        numstat = '1\t1\targo/dev/jenkins.yaml\n'
        fixtures = [:]
        numstats = [:]
        missingFiles = [] as Set
        checkedFiles = []
        pushStatuses = []
        credentialsActive = false
        directory = ''
        activeContainer = ''
        failCommand = null
        stageResult = null
        warning = null
        pullRequests = 0
        helper.registerAllowedMethod('catchError', [Map, Closure]) { Map args, Closure body ->
            assertEquals([buildResult: 'SUCCESS', stageResult: 'UNSTABLE', catchInterruptions: false], args)
            try { body.call() } catch (IllegalArgumentException e) {
                stageResult = args.stageResult
                warning = e.message
            }
        }
        helper.registerAllowedMethod('readYaml', [Map]) { Map args ->
            assertFalse(credentialsActive)
            yamlReads << args.file
            assertEquals('charts/Chart.yaml', args.file)
            [name: chart, version: '1.0.0']
        }
        helper.registerAllowedMethod('container', [String, Closure]) { String name, Closure body ->
            activeContainer = name
            try { body.call() } finally { activeContainer = '' }
        }
        helper.registerAllowedMethod('dir', [String, Closure]) { String path, Closure body ->
            directory = path
            try { body.call() } finally { directory = '' }
        }
        helper.registerAllowedMethod('withEnv', [List, Closure]) { List entries, Closure body ->
            Map previous = new LinkedHashMap(environment)
            entries.each { String entry ->
                int separator = entry.indexOf('=')
                environment[entry.substring(0, separator)] = entry.substring(separator + 1)
            }
            try { body.call() } finally {
                environment.clear()
                environment.putAll(previous)
            }
        }
        helper.registerAllowedMethod('usernamePassword', [Map]) { Map args -> args }
        helper.registerAllowedMethod('withCredentials', [List, Closure]) { List args, Closure body ->
            assertFalse(credentialsActive)
            bindings.addAll(args)
            credentialsActive = true
            try { body.call() } finally { credentialsActive = false }
        }
        helper.registerAllowedMethod('fileExists', [String]) { String path ->
            assertFalse(credentialsActive)
            boolean release = cfg.releaseVersion as boolean
            List<String> names = (release ? cfg['argo-release-targets'] : cfg['argo-deploy-targets']) ?: []
            String folder = release ? 'argo/prod/' : 'argo/dev/'
            assertTrue(names.collect { folder + it + '.yaml' }.contains(path), path)
            checkedFiles << path
            !missingFiles.contains(path)
        }
        helper.registerAllowedMethod('echo', [String]) { String message -> logs << message }
        helper.registerAllowedMethod('error', [String]) { String message ->
            throw new IllegalArgumentException(message)
        }
        helper.registerAllowedMethod('sh', [String]) { String script -> shell([script: script]) }
        helper.registerAllowedMethod('sh', [Map]) { Map args -> shell(args) }
    }

    private Object shell(Map args) {
        assertTrue(args.script instanceof String, 'Shell scripts must not be Groovy GStrings')
        String script = args.script
        commands << [script: script, credentials: credentialsActive,
            env: new LinkedHashMap(environment), directory: directory, container: activeContainer]
        if (failCommand && script.contains(failCommand)) {
            throw new IllegalStateException('command failed')
        }
        if (script.contains('yq ') && !script.contains('yq -i')) {
            Map application = new Yaml().load(fixtures[environment.FILE] ?: fixture)
            return application.spec.sources.findAll { it.chart == environment.CHART }
                .collect { it.targetRevision }.join('\n') + '\n'
        }
        if (script.contains('git diff --numstat')) { return numstats[environment.FILE] ?: numstat }
        if (script.contains('git rev-parse HEAD')) { return 'base123\n' }
        if (script.contains('/pulls')) {
            pullRequests++
            return 'https://github.com/raulstechtips/cluster-config/pull/' + pullRequests + '\n'
        }
        if (script.contains('git push')) {
            assertEquals(true, args.returnStatus)
            return pushStatuses ? pushStatuses.remove(0) : 0
        }
        args.returnStdout ? '' : null
    }

    private void deploy() {
        loadScript('vars/argoDeploy.groovy').call(cfg)
    }

    private Map command(String text) {
        Map result = commands.find { it.script.contains(text) }
        assertNotNull(result, 'Missing command: ' + text)
        result
    }

    private boolean ran(String text) {
        commands.any { it.script.contains(text) }
    }

    private List<Map> all(String text) {
        commands.findAll { it.script.contains(text) }
    }

    @Test
    void bindsGithubAppPasswordAsGhToken() {
        deploy()
        assertFalse(bindings.empty)
        assertTrue(bindings.every { it == [credentialsId: 'github-app',
            usernameVariable: 'GH_USER', passwordVariable: 'GH_TOKEN'] })
    }

    @Test
    void tokenRemainsLiteralInNonInterpolatedShellWithTracingDisabled() {
        deploy()
        List<Map> authenticated = commands.findAll { it.credentials }
        assertEquals(2, authenticated.size())
        authenticated.each {
            assertTrue(it.script.startsWith('set +x\n'))
            assertTrue(it.script.contains('$GH_TOKEN'))
        }
    }

    @Test
    void clonesMainAtDepthOneInToolsContainer() {
        deploy()
        Map clone = command('git clone')
        assertTrue(clone.script.contains('--depth 1'))
        assertTrue(clone.script.contains('--branch main'))
        assertTrue(clone.script.contains('https://x-access-token:$GH_TOKEN@github.com/raulstechtips/cluster-config.git'))
        assertTrue(clone.script.contains('.pipeline/cluster-config'))
        assertTrue(commands.every { it.container == 'tools' })
    }

    @Test
    void removesTokenFromStoredOriginBeforeLeavingCloneScope() {
        deploy()
        assertTrue(command('git clone').script.contains(
            'remote set-url origin https://github.com/raulstechtips/cluster-config.git'))
    }

    @Test
    void skipsWhenVersionIsAlreadySet() {
        cfg.version = '1.0.0-main-0067101-13'
        deploy()
        assertTrue(logs.contains('argo/dev/jenkins.yaml is already at ' + cfg.version + '. No commit.'))
        assertFalse(ran('git push'))
        assertFalse(ran('yq -i'))
        assertFalse(ran('git commit'))
    }

    @Test
    void warnsWhenNoChartSourceMatches() {
        fixture = fixture.replace('chart: jenkins', 'ref: not-a-chart')
        deploy()
        assertEquals('UNSTABLE', stageResult)
        assertEquals('Argo deploy skipped bad argo-deploy-targets:\nNo source with chart jenkins in argo/dev/jenkins.yaml', warning)
        assertFalse(ran('git push'))
    }

    @Test
    void warnsWhenArgoFileIsMissing() {
        missingFiles << 'argo/dev/jenkins.yaml'
        deploy()
        assertEquals('UNSTABLE', stageResult)
        assertEquals('Argo deploy skipped bad argo-deploy-targets:\nargo/dev/jenkins.yaml is missing', warning)
        assertFalse(ran('yq '))
        assertFalse(ran('git push'))
    }

    private void useTwoChartSources(String secondRevision) {
        fixture = fixture.replace('    - repoURL: https://github.com/raulstechtips/cluster-config.git',
            '    - repoURL: ghcr.io/raulstechtips/charts\n      chart: jenkins\n      targetRevision: ' + secondRevision + '\n' +
            '    - repoURL: https://github.com/raulstechtips/cluster-config.git')
    }

    @Test
    void allChartSourcesUpdatesEverySourceWithTheChart() {
        useTwoChartSources('1.0.0-main-0067101-13')
        cfg['argo-all-chart-sources'] = true
        numstat = '2\t2\targo/dev/jenkins.yaml\n'
        deploy()
        assertNull(stageResult)
        assertEquals(1, all('yq -i').size())
        assertEquals('deploy(jenkins): dev ' + cfg.version, command('git commit').env.TITLE)
        assertEquals(1, all('git push').size())
    }

    @Test
    void allChartSourcesExpectsOnlyOutdatedSourcesToChange() {
        useTwoChartSources(cfg.version)
        cfg['argo-all-chart-sources'] = true
        deploy()
        assertEquals(1, all('git commit').size())
        numstat = '2\t2\targo/dev/jenkins.yaml\n'
        commands.clear()
        def failure = assertThrows(IllegalArgumentException) { deploy() }
        assertTrue(failure.message.startsWith('Expected exactly 1 targetRevision change(s) in argo/dev/jenkins.yaml'))
        assertFalse(ran('git commit'))
    }

    @Test
    void allChartSourcesSkipsWhenEverySourceIsAtVersion() {
        useTwoChartSources(cfg.version)
        fixture = fixture.replace('1.0.0-main-0067101-13', cfg.version)
        cfg['argo-all-chart-sources'] = true
        deploy()
        assertTrue(logs.contains('argo/dev/jenkins.yaml is already at ' + cfg.version + '. No commit.'))
        assertFalse(ran('git commit'))
    }

    @Test
    void warnsWhenMoreThanOneSourceUsesTheChart() {
        useTwoChartSources('1.0.0-main-0067101-13')
        deploy()
        assertEquals('UNSTABLE', stageResult)
        assertEquals('Argo deploy skipped bad argo-deploy-targets:\nMore than one source with chart jenkins in argo/dev/jenkins.yaml. ' +
            'Set argo-all-chart-sources to update all of them.', warning)
        assertFalse(ran('yq -i'))
        assertFalse(ran('git push'))
    }

    @Test
    void goodTargetsLeaveTheStageResultUnchanged() {
        deploy()
        assertNull(stageResult)
        assertNull(warning)
    }

    @Test
    void pushesStraightToClusterConfigMainWithoutBranchOrPr() {
        deploy()
        Map push = command('git push')
        assertTrue(push.script.contains(
            'git push "https://x-access-token:$GH_TOKEN@github.com/raulstechtips/cluster-config.git" HEAD:refs/heads/main'))
        assertEquals('.pipeline/cluster-config', push.directory)
        String scripts = commands*.script.join('\n')
        assertFalse(scripts.contains('git checkout'))
        assertFalse(scripts.contains('curl'))
        assertFalse(scripts.contains('/pulls'))
        assertTrue(logs.contains('Pushed 1 deploy commit(s) for ' + cfg.version + ' to cluster-config main.'))
    }

    @Test
    void selectsChartSourceUsingEnvironmentInBothYqCommands() {
        deploy()
        String select = '(.spec.sources[] | select(.chart == strenv(CHART))).targetRevision'
        assertTrue(command('yq ').script.contains(select))
        assertTrue(command('yq -i').script.contains(select + ' = strenv(VERSION)'))
        assertEquals(cfg.version, command('yq -i').env.VERSION)
        assertEquals('jenkins', command('yq -i').env.CHART)
        assertTrue(command('yq -i').script.contains('"$FILE"'))
    }

    @Test
    void rejectsAdditionalChangedFile() {
        numstat += '1\t1\targo/dev/argocd.yaml\n'
        assertThrows(IllegalArgumentException) { deploy() }
        assertFalse(ran('git commit'))
        assertFalse(ran('git push'))
    }

    @Test
    void rejectsWrongLineCount() {
        numstat = '2\t1\targo/dev/jenkins.yaml\n'
        assertThrows(IllegalArgumentException) { deploy() }
        assertFalse(ran('git commit'))
    }

    @Test
    void rejectsWrongChangedFile() {
        numstat = '1\t1\targo/dev/argocd.yaml\n'
        assertThrows(IllegalArgumentException) { deploy() }
        assertFalse(ran('git commit'))
    }

    @Test
    void rejectsSpaceSeparatedNumstat() {
        numstat = '1 1 argo/dev/jenkins.yaml\n'
        assertThrows(IllegalArgumentException) { deploy() }
        assertFalse(ran('git commit'))
    }

    @Test
    void commitsOnlyTargetFileWithBotIdentityExactMessageAndBuildUrl() {
        deploy()
        Map identity = command('git config user.name')
        assertTrue(identity.script.contains("git config user.name 'raulstechtips-jenkins[bot]'"))
        assertTrue(identity.script.contains("git config user.email 'raulstechtips-jenkins[bot]@users.noreply.github.com'"))
        Map commit = command('git commit')
        assertEquals('git commit -m "$TITLE" -m "Jenkins build: $BUILD_URL" -- "$FILE"', commit.script)
        assertEquals('deploy(jenkins): dev ' + cfg.version, commit.env.TITLE)
        assertEquals('argo/dev/jenkins.yaml', commit.env.FILE)
        assertFalse(commit.credentials)
    }

    @Test
    void rejectedPushFetchesMainAgainAndRedoesTheCommits() {
        pushStatuses = [1, 0]
        deploy()
        assertEquals(2, all('git push').size())
        assertEquals(1, all('git fetch').size())
        Map fetch = command('git fetch')
        assertTrue(fetch.credentials)
        assertTrue(fetch.script.startsWith('set +x\n'))
        assertTrue(fetch.script.contains('--depth 1'))
        assertTrue(fetch.script.contains('git reset --hard FETCH_HEAD'))
        assertEquals(2, all('git commit').size())
        assertEquals(2, all('yq -i').size())
        assertTrue(logs.contains('cluster-config main moved. Attempt 2 of 3.'))
    }

    @Test
    void threeRejectedPushesFailTheBuild() {
        pushStatuses = [1, 1, 1]
        def failure = assertThrows(IllegalArgumentException) { deploy() }
        assertEquals('Could not push the deploy commits for ' + cfg.version +
            ' to cluster-config main after 3 attempts.', failure.message)
        assertEquals(3, all('git push').size())
        assertEquals(2, all('git fetch').size())
        assertFalse(credentialsActive)
    }

    @Test
    void neverOpensPrOrCallsMergeApi() {
        deploy()
        String scripts = commands*.script.join('\n')
        assertFalse(scripts.contains('/merge'))
        assertFalse(scripts.contains('/pulls'))
        assertFalse(scripts.contains('gh pr'))
    }

    @Test
    void bindsCredentialsOnlyAroundCloneFetchAndPush() {
        pushStatuses = [1, 0]
        deploy()
        commands.each {
            boolean needsToken = it.script.contains('git clone') ||
                it.script.contains('git push') || it.script.contains('git fetch')
            assertEquals(needsToken, it.credentials, it.script)
        }
        assertFalse(command('yq -i').credentials)
        assertFalse(command('git diff').credentials)
        assertFalse(credentialsActive)
    }

    @Test
    void readsChartNameFromChartYamlRatherThanProjectName() {
        chart = 'wrapper-chart'
        fixture = fixture.replace('chart: jenkins', 'chart: wrapper-chart')
        deploy()
        assertEquals(['charts/Chart.yaml'], yamlReads)
        assertEquals('wrapper-chart', command('yq -i').env.CHART)
        assertEquals('argo/dev/jenkins.yaml', command('yq -i').env.FILE)
    }

    @Test
    void configAndFileValuesStayInQuotedEnvironmentDespiteShellMetacharacters() {
        String hostile = ' space ; $(printf INJECTION_EXECUTED) \' "'
        cfg['project-name'] = 'jenkins' + hostile
        cfg['argo-deploy-targets'] = [cfg['project-name']]
        cfg.version = '1.0.1' + hostile
        chart = 'wrapper' + hostile
        fixture = fixture.replace('chart: jenkins', 'chart: ' + groovy.json.JsonOutput.toJson(chart))
        numstat = '1\t1\targo/dev/' + cfg['project-name'] + '.yaml\n'
        environment.BUILD_URL += hostile
        deploy()
        commands.each { assertFalse(it.script.contains(hostile)) }
        assertEquals(chart, command('yq -i').env.CHART)
        assertEquals(cfg.version, command('yq -i').env.VERSION)
        assertEquals('argo/dev/' + cfg['project-name'] + '.yaml', command('yq -i').env.FILE)
        assertEquals('deploy(' + cfg['project-name'] + '): dev ' + cfg.version,
            command('git commit').env.TITLE)
        assertTrue(command('yq -i').script.contains('"$FILE"'))
        assertTrue(command('git commit').script.contains('"$TITLE"'))
        assertTrue(command('git commit').script.contains('"Jenkins build: $BUILD_URL"'))
    }

    @Test
    void supportsArgocdFixtureWithValuesSourceUntouched() {
        cfg['project-name'] = 'argocd'
        cfg['argo-deploy-targets'] = ['argocd']
        chart = 'argocd'
        fixture = new File('test/resources/fixtures/argo/argocd.yaml').text
        numstat = '1\t1\targo/dev/argocd.yaml\n'
        deploy()
        assertEquals('argocd', command('yq -i').env.CHART)
        assertEquals('argo/dev/argocd.yaml', command('yq -i').env.FILE)
    }

    @Test
    void containsNoBranchGatingInsideStep() {
        environment.BRANCH_NAME = 'feature/DEVSECOPS-34'
        environment.CHANGE_ID = '123'
        deploy()
        assertTrue(ran('git push'))
    }

    @Test
    void cloneFailureStopsBeforeLocalEdits() {
        failCommand = 'git clone'
        assertThrows(IllegalStateException) { deploy() }
        assertFalse(ran('yq '))
        assertFalse(credentialsActive)
    }

    @Test
    void commitFailureStopsBeforePush() {
        failCommand = 'git commit'
        assertThrows(IllegalStateException) { deploy() }
        assertFalse(ran('git push'))
        assertFalse(credentialsActive)
    }

    private void useGhaRunnerTargets() {
        cfg['project-name'] = 'gha-runners'
        cfg['argo-deploy-targets'] = ['gha-runners', 'gha-runners-packer']
        chart = 'gha-runners'
        fixture = fixture.replace('chart: jenkins', 'chart: gha-runners')
        numstats['argo/dev/gha-runners.yaml'] = '1\t1\targo/dev/gha-runners.yaml\n'
        numstats['argo/dev/gha-runners-packer.yaml'] = '1\t1\targo/dev/gha-runners-packer.yaml\n'
    }

    @Test
    void targetsReplaceProjectNameAndCommitEachTargetThenPushOnce() {
        useGhaRunnerTargets()
        deploy()
        assertEquals(['argo/dev/gha-runners.yaml', 'argo/dev/gha-runners-packer.yaml'], checkedFiles)
        assertEquals(['argo/dev/gha-runners.yaml', 'argo/dev/gha-runners-packer.yaml'], all('yq -i')*.env.FILE)
        assertEquals(['deploy(gha-runners): dev ' + cfg.version, 'deploy(gha-runners-packer): dev ' + cfg.version],
            all('git commit')*.env.TITLE)
        assertEquals(1, all('git clone').size())
        assertEquals(1, all('git push').size())
        assertTrue(logs.contains('Pushed 2 deploy commit(s) for ' + cfg.version + ' to cluster-config main.'))
    }

    @Test
    void targetsDoNotIncludeProjectNameUnlessListed() {
        cfg['argo-deploy-targets'] = ['jenkins-agents']
        numstat = '1\t1\targo/dev/jenkins-agents.yaml\n'
        deploy()
        assertEquals(['argo/dev/jenkins-agents.yaml'], checkedFiles)
        assertEquals('deploy(jenkins-agents): dev ' + cfg.version, command('git commit').env.TITLE)
    }

    @Test
    void emptyTargetsSkipWithoutDefaultingToProjectName() {
        cfg['argo-deploy-targets'] = []
        deploy()
        assertTrue(commands.empty)
        assertTrue(checkedFiles.empty)
        assertTrue(yamlReads.empty)
        assertNull(stageResult)
        assertTrue(logs.contains('argo-deploy-targets is empty. No Argo target to update.'))
    }

    @Test
    void missingTargetWarnsWhileOtherTargetsDeploy() {
        useGhaRunnerTargets()
        missingFiles << 'argo/dev/gha-runners.yaml'
        deploy()
        assertEquals(['argo/dev/gha-runners-packer.yaml'], all('yq -i')*.env.FILE)
        assertEquals(1, all('git push').size())
        assertEquals('UNSTABLE', stageResult)
        assertEquals('Argo deploy skipped bad argo-deploy-targets:\nargo/dev/gha-runners.yaml is missing', warning)
    }

    @Test
    void everyBadTargetIsListedInOneWarning() {
        useGhaRunnerTargets()
        missingFiles << 'argo/dev/gha-runners.yaml'
        fixtures['argo/dev/gha-runners-packer.yaml'] = fixture.replace('chart: gha-runners', 'chart: other')
        deploy()
        assertFalse(ran('git commit'))
        assertFalse(ran('git push'))
        assertEquals('Argo deploy skipped bad argo-deploy-targets:\nargo/dev/gha-runners.yaml is missing\n' +
            'No source with chart gha-runners in argo/dev/gha-runners-packer.yaml', warning)
    }

    @Test
    void mainBuildIgnoresReleaseTargets() {
        cfg['argo-deploy-targets'] = []
        cfg['argo-release-targets'] = ['jenkins']
        deploy()
        assertTrue(commands.empty)
        assertTrue(logs.contains('argo-deploy-targets is empty. No Argo target to update.'))
    }

    private void useRelease(List<String> targets) {
        cfg.releaseVersion = '1.2.0'
        cfg.version = '1.2.0'
        cfg['argo-release-targets'] = targets
        targets.each { String target ->
            numstats['argo/prod/' + target + '.yaml'] = '1\t1\targo/prod/' + target + '.yaml\n'
        }
    }

    @Test
    void releaseOpensOnePullRequestPerProdTargetAndNeverPushesMain() {
        useRelease(['jenkins', 'jenkins-agents'])
        deploy()
        assertEquals(['argo/prod/jenkins.yaml', 'argo/prod/jenkins-agents.yaml'], checkedFiles)
        assertEquals(['release/jenkins-jenkins-1.2.0', 'release/jenkins-jenkins-agents-1.2.0'],
            all('git checkout')*.env.BRANCH)
        all('git checkout').each {
            assertEquals('git checkout -q -B "$BRANCH" "$BASE"', it.script)
            assertEquals('base123', it.env.BASE)
        }
        assertEquals(['deploy(jenkins): prod 1.2.0', 'deploy(jenkins-agents): prod 1.2.0'],
            all('git commit')*.env.TITLE)
        List<Map> prs = all('/pulls')
        assertEquals(['release/jenkins-jenkins-1.2.0', 'release/jenkins-jenkins-agents-1.2.0'], prs*.env.BRANCH)
        prs.each {
            assertTrue(it.credentials)
            assertTrue(it.script.startsWith('set +x\n'))
            assertTrue(it.script.contains('git push "https://x-access-token:$GH_TOKEN@github.com/raulstechtips/cluster-config.git" "HEAD:refs/heads/$BRANCH"'))
            assertTrue(it.script.contains("printf 'Authorization: Bearer %s\\n' \"\$GH_TOKEN\" | curl -fsS -X POST -H @-"))
            assertTrue(it.script.contains('https://api.github.com/repos/raulstechtips/cluster-config/pulls'))
            assertTrue(it.script.contains('base: "main"'))
        }
        assertFalse(commands.any { it.script.contains('refs/heads/main') })
        assertFalse(commands.any { it.script.contains('/merge') })
        assertTrue(logs.contains('Opened https://github.com/raulstechtips/cluster-config/pull/1 for argo/prod/jenkins.yaml.'))
        assertTrue(logs.contains('Opened https://github.com/raulstechtips/cluster-config/pull/2 for argo/prod/jenkins-agents.yaml.'))
        assertNull(stageResult)
    }

    @Test
    void releaseIgnoresDeployTargetsAndSkipsWithoutReleaseTargets() {
        useRelease([])
        deploy()
        assertTrue(commands.empty)
        assertTrue(logs.contains('argo-release-targets is empty. No Argo target to update.'))
    }

    @Test
    void releaseBadTargetWarnsWhileGoodTargetGetsPullRequest() {
        useRelease(['jenkins', 'jenkins-agents'])
        missingFiles << 'argo/prod/jenkins-agents.yaml'
        deploy()
        assertEquals(['release/jenkins-jenkins-1.2.0'], all('/pulls')*.env.BRANCH)
        assertEquals('UNSTABLE', stageResult)
        assertEquals('Argo deploy skipped bad argo-release-targets:\nargo/prod/jenkins-agents.yaml is missing', warning)
    }

    @Test
    void releaseTargetAlreadyAtVersionOpensNoPullRequest() {
        useRelease(['jenkins'])
        fixture = fixture.replace('1.0.0-main-0067101-13', '1.2.0')
        deploy()
        assertTrue(logs.contains('argo/prod/jenkins.yaml is already at 1.2.0. No commit.'))
        assertFalse(ran('/pulls'))
        assertFalse(ran('git commit'))
    }

    @Test
    void failedPullRequestCallFailsTheBuild() {
        useRelease(['jenkins'])
        failCommand = '/pulls'
        assertThrows(IllegalStateException) { deploy() }
        assertFalse(credentialsActive)
    }

    @Test
    void targetAlreadyAtVersionIsSkippedWhileOthersDeploy() {
        useGhaRunnerTargets()
        fixtures['argo/dev/gha-runners-packer.yaml'] = fixture.replace('1.0.0-main-0067101-13', cfg.version)
        deploy()
        assertTrue(logs.contains('argo/dev/gha-runners-packer.yaml is already at ' + cfg.version + '. No commit.'))
        assertEquals(['deploy(gha-runners): dev ' + cfg.version], all('git commit')*.env.TITLE)
        assertEquals(1, all('git push').size())
    }
}
