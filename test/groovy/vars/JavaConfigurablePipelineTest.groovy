package vars

import com.lesfurets.jenkins.unit.declarative.DeclarativePipeline
import com.lesfurets.jenkins.unit.declarative.DeclarativePipelineTest
import com.lesfurets.jenkins.unit.declarative.GenericPipelineDeclaration
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.yaml.snakeyaml.Yaml

import static org.junit.jupiter.api.Assertions.*

class JavaConfigurablePipelineTest extends DeclarativePipelineTest {
    private DeclarativePipeline declaration
    private String configText
    private String versionFile
    private String author
    private List userCauses
    private List upstreamCauses
    private String failingStep
    private boolean chartPresent
    private Map observedConfig
    private List<Map> calls
    private boolean gateRejected
    private List<Map> archives
    private List<String> events
    private List<String> publishedImages
    private boolean renderedAfterPublication
    private boolean chartPublished
    private List<String> upstreamImages
    private final String digest = 'sha256:' + ('a' * 64)

    @Override
    @BeforeEach
    void setUp() throws Exception {
        super.setUp()
        declaration = null
        observedConfig = null
        gateRejected = false
        configText = fixture('jenkins-shared-library')
        versionFile = '# version=ignored\nversion=0.1.0\nother.version=ignored\n'
        author = 'Raul Chakraborty'
        userCauses = []
        upstreamCauses = [[upstreamProject: 'Jobs/release']]
        binding.getVariable('currentBuild').getBuildCauses = { String type = null ->
            if (type == null) {
                return upstreamCauses + userCauses
            }
            assertEquals('hudson.model.Cause$UserIdCause', type)
            userCauses
        }
        failingStep = null
        chartPresent = false
        calls = []
        archives = []
        events = []
        upstreamImages = ['quay.io/example/service:stable']
        publishedImages = null
        chartPublished = false
        renderedAfterPublication = false
        binding.setVariable('env', [BRANCH_NAME: 'main', CHANGE_ID: null,
            CHANGE_BRANCH: null, BUILD_NUMBER: '13'])
        binding.setVariable('params', [RELEASE_VERSION: ''])
        binding.setVariable('scm', [url: 'mock-scm'])
        helper.registerAllowedMethod('merge', [], { -> 'merge' })
        helper.registerAllowedMethod('error', [String], { String message ->
            binding.getVariable('currentBuild').result = 'FAILURE'
            throw new IllegalArgumentException(message)
        })
        helper.registerAllowedMethod('pipeline', [Closure], { Closure body ->
            events << 'pipeline'
            GenericPipelineDeclaration.binding = binding
            declaration = GenericPipelineDeclaration.createComponent(DeclarativePipeline, body)
            declaration.execute(delegate)
        })
        helper.registerAllowedMethod('readTrusted', [String], { String path ->
            events << path
            if (path == 'project-pipeline-config.yaml') {
                return configText
            }
            assertEquals('charts/Chart.yaml', path)
            if (!chartPresent) {
                throw new FileNotFoundException(path)
            }
            'name: demo\nversion: 9.9.9\n'
        })
        helper.registerAllowedMethod('readYaml', [Map], { Map args ->
            assertEquals(['text'] as Set, args.keySet())
            new Yaml().load(args.text as String)
        })
        helper.registerAllowedMethod('libraryResource', [String], { String path ->
            events << path
            getClass().getResource('/' + path).text
        })
        helper.registerAllowedMethod('readFile', [String], { String path ->
            assertEquals('gradle.properties', path)
            versionFile
        })
        helper.registerAllowedMethod('sh', [Map], { Map args ->
            assertEquals(true, args.returnStdout)
            if (args.script == 'git log -1 --pretty=%an') {
                return author + '\n'
            }
            assertEquals('git rev-parse HEAD', args.script)
            '0067101abcdef\n'
        })
        helper.registerAllowedMethod('checkout', [Map], { Map scm ->
            assertEquals(binding.getVariable('scm'), scm)
            events << 'checkout'
            [GIT_COMMIT: 'c' * 40, GIT_URL: 'https://github.com/raulstechtips/example.git']
        })
        helper.registerAllowedMethod('stash', [Map], { Map args ->
            assertEquals([name: 'image-context', includes: '**/*',
                excludes: '.git,.git/**,.pipeline/**,.gradle/**', useDefaultExcludes: false], args)
            record('stash', observedConfig)
        })
        helper.registerAllowedMethod('archiveArtifacts', [Map], { Map args -> archives << args })
        helper.registerAllowedMethod('logRotator', [Map], { Map args -> args })
        helper.registerAllowedMethod('buildDiscarder', [Map], { Map args -> })
        // Keep config, pod composition and version calculation real.
        Script configLoader = loadScript('vars/loadProjectConfig.groovy')
        Script podBuilder = loadScript('vars/agentPodYaml.groovy')
        Script versionCalculator = loadScript('vars/computeVersion.groovy')
        Script sharedPipeline = loadScript('vars/languageConfigurablePipeline.groovy')
        helper.registerAllowedMethod('languageConfigurablePipeline', [Map], sharedPipeline.&call)
        helper.registerAllowedMethod('loadProjectConfig', [Map], configLoader.&call)
        helper.registerAllowedMethod('agentPodYaml', [Map], podBuilder.&call)
        helper.registerAllowedMethod('releaseRequest', [], loadScript('vars/releaseRequest.groovy').&call)
        helper.registerAllowedMethod('computeVersion', [Map], { Map cfg ->
            record('computeVersion', cfg)
            versionCalculator.call(cfg)
        })
        // No release tag yet, so builds start from 0.0.0.
        helper.registerAllowedMethod('latestRelease', [], { -> null })
        helper.registerAllowedMethod('scmRevision', [], { ->
            [head: 'a1b2c3dabcdef', base: '9f8e7d6abcdef']
        })
        ['trivySecretScan', 'opengrepScan', 'sonarqubeScan',
            'helmTest', 'trivyChartScan', 'argoDeploy', 'updateChartVersion',
            'helmInstall', 'helmCleanInstall'].each { String name ->
            helper.registerAllowedMethod(name, [Map], { Map cfg -> record(name, cfg) })
        }
        helper.registerAllowedMethod('renderChart', [Map], { Map cfg ->
            record('renderChart', cfg)
            renderedAfterPublication = chartPublished
        })
        helper.registerAllowedMethod('helmPackageUpload', [Map], { Map cfg ->
            record('helmPackageUpload', cfg)
            chartPublished = true
        })
        // This boundary stub checks pipeline control flow. Real gate tests check remote outcomes.
        helper.registerAllowedMethod('secobserveGate', [Map], { Map cfg ->
            assertFalse(cfg.securityReports.empty)
            record('secobserveGate', cfg)
            if (gateRejected && cfg['security-gate-fail']) {
                binding.getVariable('currentBuild').result = 'FAILURE'
                throw new IllegalArgumentException('SecObserve rejected the reports.')
            }
        })
        helper.registerAllowedMethod('buildDockerImage', [Map], { Map cfg ->
            record('buildDockerImage', cfg)
            digest
        })
        ['trivyImageScan',
            'runBuildCommand', 'runTestCommand'].each { String name ->
            helper.registerAllowedMethod(name, [Map, String], { Map cfg, String argument ->
                record(name, cfg, argument)
            })
        }
        binding.setVariable('releasePipeline', [
            prepare: { Map cfg -> record('prepare', cfg) },
            publish: { Map cfg -> record('publish', cfg) }
        ])
        binding.setVariable('trivyImageScan', [
            upstreamImages: { Map cfg ->
                record('upstreamImages', cfg)
                renderedAfterPublication && publishedImages != null ? publishedImages : upstreamImages
            }
        ])
    }

    @Test
    void libraryOnMainRunsExactStagesWithRealConfigPodAndVersion() {
        runPipeline()

        assertEquals(['Checkout', 'Trivy secret scan', 'Build', 'Unit test', 'Opengrep scan',
            'SonarQube scan', 'SecObserve security gate'], leafStages())
        assertEquals(['computeVersion', 'trivySecretScan', 'runBuildCommand', 'runTestCommand',
            'opengrepScan', 'sonarqubeScan', 'secobserveGate'], calls*.name)
        assertEquals(2, callNamed('secobserveGate').reportCount)
        assertEquals('java', observedConfig.type)
        assertEquals('jenkins-shared-library', observedConfig['project-name'])
        assertEquals('./gradlew build -x test', observedConfig['build-command'])
        assertEquals('./gradlew test', observedConfig['test-command'])
        assertEquals(false, observedConfig.chartPresent)
        assertEquals([], observedConfig.upstreamImages)
        assertNull(callNamed('upstreamImages'))
        assertEquals('0.1.0-main-o0671-13', binding.getVariable('currentBuild').displayName)
        assertEquals('jdk', callNamed('runBuildCommand').argument)
        assertEquals('jdk', callNamed('runTestCommand').argument)
        assertEquals(['project-pipeline-config.yaml', 'charts/Chart.yaml',
            'dev/raulstechtips/jenkins/tools.yaml', 'pipeline', 'checkout'], events)
        assertTrue(helper.callStack.any { it.methodName == 'echo' &&
            it.args[0].toString() == 'Steps for this build (main): trivy-secret-scan, build, unit-test, opengrep-scan, sonarqube' })
        assertAgentStructure()
        assertFalse(agentEntries().any { it.contains('builder') || it.contains('deployer') })
        assertArchive()
        assertJobStatusSuccess()
        println 'LIBRARY-MAIN CALL STACK'
        printCallStack()
    }

    @Test
    void missingBuildCommandErrorsBeforePipelineOrAnyPod() {
        configText = fixture('build-without-command')
        def failure = assertThrows(IllegalArgumentException) { runPipeline() }
        assertTrue(failure.message.contains('project-config.build-command'))
        assertNoPipeline()
        assertFalse(events.contains('dev/raulstechtips/jenkins/tools.yaml'))
    }

    @Test
    void malformedYamlErrorsBeforePipelineOrAnyPod() {
        configText = 'project-config: ['
        assertThrows(IllegalArgumentException) { runPipeline() }
        assertNoPipeline()
    }

    @Test
    void unknownFlagErrorsBeforePipelineOrAnyPod() {
        configText = fixture('unknown-flag')
        def failure = assertThrows(IllegalArgumentException) { runPipeline() }
        assertTrue(failure.message.contains('trivy-scna'))
        assertNoPipeline()
    }

    @Test
    void mainReleasePreparesJavaVersionFileAndPublishesLast() {
        binding.getVariable('params').RELEASE_VERSION = '1.0.0'
        runPipeline()

        assertEquals(['computeVersion', 'prepare'], calls.take(2)*.name)
        assertEquals('Checkout', callNamed('prepare').stage)
        assertEquals('java', callNamed('prepare').type)
        assertEquals('1.0.0', callNamed('prepare').releaseVersion)
        assertEquals(['prepare', 'publish'], calls.findAll { it.name in ['prepare', 'publish'] }*.name)
        assertEquals('publish', calls.last().name)
        assertEquals('Release', leafStages().last())
        assertTrue(calls.every { it.name == 'computeVersion' || it.version == '1.0.0' })
        assertEquals('1.0.0', binding.getVariable('currentBuild').displayName)
        assertArchive()
        assertJobStatusSuccess()
        // The real release var's Java write and atomic push are covered by ReleasePipelineTest.
    }

    @Test
    void javaReleaseTransfersBuiltContextAndPublishesBeforeArgo() {
        deliveryConfig()
        binding.getVariable('params').RELEASE_VERSION = '1.0.0'
        runPipeline()
        assertTrue(calls.indexOf(callNamed('prepare')) < calls.indexOf(callNamed('runBuildCommand')))
        assertTrue(calls.indexOf(callNamed('runTestCommand')) < calls.indexOf(callNamed('stash')))
        assertTrue(calls.indexOf(callNamed('stash')) < calls.indexOf(callNamed('buildDockerImage')))
        assertEquals(['publish', 'argoDeploy'], calls.takeRight(2)*.name)
        assertEquals('Argo deploy', leafStages().last())
        assertNull(callNamed('updateChartVersion'))
        assertJobStatusSuccess()
    }

    @Test
    void failedReleasePushPreventsArgoDeployment() {
        deliveryConfig()
        binding.getVariable('params').RELEASE_VERSION = '1.0.0'
        failingStep = 'publish'
        assertThrows(IllegalArgumentException) { runPipeline() }
        assertNotNull(callNamed('helmPackageUpload'))
        assertNotNull(callNamed('publish'))
        assertNull(callNamed('argoDeploy'))
        assertJobStatusFailure()
    }

    @Test
    void releaseVersionOnBranchErrorsBeforePipelineOrAnyPod() {
        featureBranch()
        binding.getVariable('params').RELEASE_VERSION = '1.0.0'
        def failure = assertThrows(IllegalArgumentException) { runPipeline() }
        assertEquals('RELEASE_VERSION is only allowed on the main job.', failure.message)
        assertNoPipeline()
    }

    @Test
    void releaseVersionOnPullRequestErrorsEvenWhenBranchNameIsMain() {
        binding.getVariable('env').CHANGE_ID = '42'
        binding.getVariable('params').RELEASE_VERSION = '1.0.0'
        assertThrows(IllegalArgumentException) { runPipeline() }
        assertNoPipeline()
    }

    @Test
    void botCommitSkipsEveryLaterStageAndMarksNotBuilt() {
        author = 'raulstechtips-jenkins[bot]'
        runPipeline()
        assertEquals(['Checkout'], leafStages())
        assertTrue(calls.empty)
        assertEquals('NOT_BUILT', binding.getVariable('currentBuild').result)
        assertTrue(helper.callStack.any { it.methodName == 'echo' &&
            it.args[0].toString() == 'Steps for this build (main): ' })
        assertEquals('Commit by raulstechtips-jenkins[bot]: nothing to build.',
            binding.getVariable('currentBuild').description.toString())
        assertArchive()
    }

    @Test
    void manualMainBuildRunsAfterBotCommit() {
        author = 'raulstechtips-jenkins[bot]'
        userCauses = [[userId: 'operator', userName: 'Operator']]

        runPipeline()

        assertTrue(leafStages().contains('Build'))
        assertNotNull(callNamed('secobserveGate'))
        assertJobStatusSuccess()
    }

    @Test
    void humanCommitOnMainDoesNotSkip() {
        runPipeline()
        assertTrue(leafStages().contains('Build'))
        assertJobStatusSuccess()
    }

    @Test
    void botCommitOnBranchDoesNotSkip() {
        featureBranch()
        author = 'raulstechtips-jenkins[bot]'
        runPipeline()
        assertTrue(leafStages().contains('Build'))
        assertEquals('0.1.0-feature-34-o0671-13', observedConfig.version)
        assertJobStatusSuccess()
    }

    @Test
    void pullRequestDoesNotSkipOrDeploy() {
        deliveryConfig()
        binding.getVariable('env').CHANGE_ID = '42'
        binding.getVariable('env').CHANGE_BRANCH = 'bugfix/SWEALTH-1'
        author = 'raulstechtips-jenkins[bot]'
        runPipeline()
        assertTrue(leafStages().contains('Build'))
        assertFalse(calls*.name.contains('argoDeploy'))
        assertEquals('0.1.0-bugfix-1-a1b2c-13', observedConfig.version)
        assertJobStatusSuccess()
    }

    @Test
    void disabledFlagsAndAbsentChartSkipOptionalStagesAndAgents() {
        configText = 'project-config:\n  project-name: demo\n  pipeline-steps:\n' +
            '    trivy-secret-scan: false\n    sonarqube: false\n'
        runPipeline()
        assertEquals(['Checkout'], leafStages())
        assertEquals(['computeVersion'], calls*.name)
        assertEquals(1, agentEntries().count { it.contains('kubernetes:') })
        assertArchive()
    }

    @Test
    void scanFlagsAreIndependentAndDoNotDisableBuildOrUnitTest() {
        configText = configText.replace('trivy-scan: true', 'trivy-scan: false')
        runPipeline()
        assertEquals(['Checkout', 'Trivy secret scan', 'Build', 'Unit test', 'Opengrep scan', 'SonarQube scan', 'SecObserve security gate'],
            leafStages())
        assertEquals(['trivySecretScan'], calls*.name.findAll { it.startsWith('trivy') })
    }

    @Test
    void opengrepAndBuildFlagsAreIndependentOfUnitTest() {
        configText = configText.replace('opengrep-scan: true', 'opengrep-scan: false')
            .replace('build: true', 'build: false')
        runPipeline()
        assertEquals(['Checkout', 'Trivy secret scan', 'Unit test', 'SonarQube scan', 'SecObserve security gate'], leafStages())
        assertFalse(calls*.name.contains('runBuildCommand'))
    }

    @Test
    void deliveryStagesRunAfterJavaTestsAndPropagateImageDigest() {
        deliveryConfig()
        featureBranch()
        runPipeline()
        assertEquals(['Checkout', 'Render', 'Trivy secret scan', 'Build', 'Unit test',
            'Helm test', 'Prepare image context', 'Build image', 'Package and upload chart',
            'Opengrep scan', 'SonarQube scan', 'Trivy image scan', 'Trivy chart scan', 'Helm clean install',
            'SecObserve security gate'], leafStages())
        assertEquals(digest, observedConfig.digest)
        assertNull(callNamed('helmPackageUpload').argument)
        assertNull(callNamed('helmCleanInstall').argument)
        assertEquals('ghcr.io/raulstechtips/jenkins-controller:' + observedConfig.version + '@' + digest,
            callNamed('trivyImageScan').argument)
        assertFalse(calls*.name.contains('helmInstall'))
        assertEquals(1, agentEntries().count { it.contains('builder') })
        assertEquals(1, agentEntries().count { it.contains('deployer') })
        assertJobStatusSuccess()
    }

    @Test
    void chartWithoutImagesOrBuildSkipsImageScanStage() {
        chartPresent = true
        upstreamImages = []
        runPipeline()

        assertEquals([], observedConfig.upstreamImages)
        assertFalse(leafStages().contains('Trivy image scan'))
        assertNull(callNamed('trivyImageScan'))
        assertNull(callNamed('buildDockerImage'))
        assertEquals('Render', callNamed('upstreamImages').stage)
        assertJobStatusSuccess()
    }

    @Test
    void upstreamImagesWithoutBuildRunImageScanAfterRenderDiscovery() {
        chartPresent = true
        runPipeline()

        assertEquals(upstreamImages, observedConfig.upstreamImages)
        assertTrue(leafStages().contains('Trivy image scan'))
        assertNull(callNamed('buildDockerImage'))
        assertNull(callNamed('trivyImageScan').argument)
        assertEquals(['renderChart', 'upstreamImages'], calls[1..2]*.name)
        assertEquals('Render', callNamed('upstreamImages').stage)
        assertEquals(1, calls.count { it.name == 'upstreamImages' })
        assertJobStatusSuccess()
    }

    @Test
    void builtImageWithoutChartOrUpstreamsStillRunsImageScan() {
        configText = configText.replace('  pipeline-steps:',
            '  publish-targets: [ghcr]\n  pipeline-steps:\n    build-docker-image: true')
        runPipeline()

        assertEquals(false, observedConfig.chartPresent)
        assertEquals([], observedConfig.upstreamImages)
        assertNull(callNamed('upstreamImages'))
        assertEquals(digest, observedConfig.digest)
        assertTrue(leafStages().contains('Trivy image scan'))
        assertEquals('ghcr.io/raulstechtips/jenkins-shared-library:' + observedConfig.version + '@' + digest,
            callNamed('trivyImageScan').argument)
        assertJobStatusSuccess()
    }

    @Test
    void disabledTrivySkipsDiscoveryAndImageScanEvenWithBuiltImage() {
        deliveryConfig()
        configText = configText.replace('trivy-scan: true', 'trivy-scan: false')
        runPipeline()

        assertEquals(digest, observedConfig.digest)
        assertNull(callNamed('upstreamImages'))
        assertNull(callNamed('trivyImageScan'))
        assertFalse(leafStages().contains('Trivy image scan'))
        assertJobStatusSuccess()
    }

    @Test
    void deliveryOnMainUsesArgoAndNeverStartsDeployer() {
        deliveryConfig()
        runPipeline()
        assertEquals(['updateChartVersion', 'argoDeploy'], calls.takeRight(2)*.name)
        assertFalse(agentEntries().any { it.contains('deployer') })
        assertJobStatusSuccess()
    }

    @Test
    void helmInstallRunsOnBranchWhenCleanInstallIsDisabled() {
        deliveryConfig()
        configText = configText.replace('helm-clean-install: true', 'helm-clean-install: false')
        featureBranch()
        runPipeline()
        assertEquals(['helmInstall', 'secobserveGate'], calls.takeRight(2)*.name)
        assertNull(callNamed('helmInstall').argument)
    }

    @Test
    void failingSecretScanStopsBuildDeliveryAndRelease() {
        deliveryConfig()
        binding.getVariable('params').RELEASE_VERSION = '1.0.0'
        failingStep = 'trivySecretScan'
        assertThrows(IllegalArgumentException) { runPipeline() }
        assertEquals(['computeVersion', 'prepare', 'renderChart', 'upstreamImages', 'trivySecretScan'], calls*.name)
        assertFalse(agentEntries().any { it.contains('builder') || it.contains('deployer') })
        assertJobStatusFailure()
        assertNotNull(declaration.stages['Pipeline'].post.always)
        assertNull(declaration.post)
    }

    @Test
    void agentAndStageDeclarationsMatchContract() {
        runPipeline()
        assertAgentStructure()
        def pipeline = declaration.stages['Pipeline']
        assertEquals(['Checkout', 'Render', 'Trivy secret scan', 'Build', 'Unit test', 'Helm test',
            'Prepare image context', 'Build image', 'Package and upload chart', 'Opengrep scan',
            'SonarQube scan', 'Trivy image scan', 'Trivy chart scan', 'Helm clean install', 'Helm install',
            'SecObserve security gate', 'Update chart version', 'Release', 'Argo deploy'],
            pipeline.stages.keySet() as List)
        assertEquals(['trivySecretScan'], calls.findAll { it.stage == 'Trivy secret scan' }*.name)
        assertNotNull(pipeline.post.always)
        assertNull(declaration.post)
        assertTrue(helper.callStack.any { it.methodName == 'skipDefaultCheckout' })
        assertTrue(helper.callStack.any { it.methodName == 'disableConcurrentBuilds' })
        assertTrue(helper.callStack.any { it.methodName == 'timeout' &&
            it.args[0] == [time: 60, unit: 'MINUTES'] })
        assertTrue(helper.callStack.any { it.methodName == 'buildDiscarder' &&
            it.args[0] == [numToKeepStr: '20', artifactNumToKeepStr: '10'] })
        assertNotNull(declaration.params)
    }

    @Test
    void strictSecurityGateAllowsInstallAfterPublishingBothArtifacts() {
        deliveryConfig()
        featureBranch()
        configText = configText.replace('  pipeline-steps:',
            '  security-gate-fail: true\n  pipeline-steps:')
        gateRejected = true
        assertThrows(IllegalArgumentException) { runPipeline() }
        assertEquals(4, callNamed('secobserveGate').reportCount)
        assertNotNull(callNamed('buildDockerImage'))
        assertNotNull(callNamed('helmPackageUpload'))
        assertEquals('secobserveGate', calls.last().name)
        assertNotNull(callNamed('helmCleanInstall'))
        assertTrue(agentEntries().any { it.contains('deployer') })
        assertJobStatusFailure()
    }

    @Test
    void strictSecurityGatePreventsVersionUpdateReleaseAndArgo() {
        for (String version : ['', '1.0.0']) {
            if (version) {
                setUp()
            }
            deliveryConfig()
            binding.getVariable('params').RELEASE_VERSION = version
            configText = configText.replace('  pipeline-steps:',
                '  security-gate-fail: true\n  pipeline-steps:')
            gateRejected = true
            assertThrows(IllegalArgumentException) { runPipeline() }
            assertNotNull(callNamed('helmPackageUpload'))
            assertNull(callNamed('updateChartVersion'))
            assertNull(callNamed('publish'))
            assertNull(callNamed('argoDeploy'))
            assertJobStatusFailure()
        }
    }

    @Test
    void advisorySecurityGateAllowsBranchInstall() {
        deliveryConfig()
        configText = configText.replace('  pipeline-steps:',
            '  security-gate-fail: false\n  pipeline-steps:')
        featureBranch()
        gateRejected = true
        runPipeline()
        assertEquals(4, callNamed('secobserveGate').reportCount)
        assertEquals(['helmCleanInstall', 'secobserveGate'], calls.takeRight(2)*.name)
        assertJobStatusSuccess()
    }

    @Test
    void imageScanUsesPublishedInventoryAndPreservesExplicitOldTagOverride() {
        deliveryConfig()
        String ownImage = 'ghcr.io/raulstechtips/jenkins-controller:'
        upstreamImages = [ownImage + 'old-default', ownImage + 'old-override']
        publishedImages = [ownImage + 'new-published', ownImage + 'old-override']
        runPipeline()
        List<Map> discoveries = calls.findAll { it.name == 'upstreamImages' }
        assertEquals(['Render', 'Package and upload chart'], discoveries*.stage)
        assertEquals(['Render', 'Package and upload chart'],
            calls.findAll { it.name == 'renderChart' }*.stage)
        assertEquals(publishedImages, callNamed('trivyImageScan').imageInventory)
        assertFalse(callNamed('trivyImageScan').imageInventory.contains(ownImage + 'old-default'))
        assertTrue(callNamed('trivyImageScan').imageInventory.contains(ownImage + 'old-override'))
        assertTrue(calls.indexOf(callNamed('helmPackageUpload')) < calls.indexOf(discoveries.last()))
        assertTrue(calls.indexOf(discoveries.last()) < calls.indexOf(callNamed('trivyImageScan')))
        assertJobStatusSuccess()
    }

    @Test
    void operationalGateErrorStillStopsAdvisoryDelivery() {
        deliveryConfig()
        configText = configText.replace('  pipeline-steps:',
            '  security-gate-fail: false\n  pipeline-steps:')
        failingStep = 'secobserveGate'
        assertThrows(IllegalArgumentException) { runPipeline() }
        assertNotNull(callNamed('helmPackageUpload'))
        assertNull(callNamed('updateChartVersion'))
        assertNull(callNamed('publish'))
        assertNull(callNamed('argoDeploy'))
        assertJobStatusFailure()
    }

    private void runPipeline() {
        loadScript('vars/javaConfigurablePipeline.groovy').call()
    }

    private void record(String name, Map cfg, String argument = null) {
        observedConfig = cfg
        if (name in ['trivySecretScan', 'opengrepScan', 'trivyImageScan', 'trivyChartScan']) {
            cfg.securityReports << [path: ".pipeline/reports/${name}.json", service: name]
        }
        calls << [name: name, argument: argument, reportCount: cfg.securityReports.size(),
            imageInventory: cfg.upstreamImages?.collect { it }, type: cfg.type, version: cfg.version,
            releaseVersion: cfg.releaseVersion, stage: leafStages().last()]
        if (name == failingStep) {
            binding.getVariable('currentBuild').result = 'FAILURE'
            throw new IllegalArgumentException('Trivy found a secret.')
        }
    }

    private Map callNamed(String name) { calls.find { it.name == name } }
    private String fixture(String name) { getClass().getResource("/fixtures/config/${name}.yaml").text }
    private void featureBranch() { binding.getVariable('env').BRANCH_NAME = 'feature/DEVSECOPS-34-x' }
    private void deliveryConfig() {
        chartPresent = true
        configText = fixture('jenkins').replace('  test-command:',
            '  build-command: "./gradlew build -x test"\n  test-command:')
            .replace('  pipeline-steps:', '  pipeline-steps:\n    build: true')
            .replace('helm-install: false', 'helm-install: true')
            .replace('helm-clean-install: false', 'helm-clean-install: true')
    }

    private List<String> leafStages() {
        helper.callStack.findAll { it.methodName == 'stage' }
            .collect { it.args[0].toString() }.findAll { it != 'Pipeline' }
    }

    private List<String> agentEntries() {
        helper.callStack.findAll { it.methodName == 'echo' }
            .collect { it.args[0].toString() }.findAll { it.startsWith('Executing on agent ') }
    }

    private void assertNoPipeline() {
        assertNull(declaration)
        assertFalse(helper.callStack.any { it.methodName == 'pipeline' || it.methodName == 'stage' })
        assertTrue(agentEntries().empty)
        assertTrue(calls.empty)
        assertTrue(archives.empty)
        assertJobStatusFailure()
    }

    private void assertArchive() {
        assertEquals([[artifacts: '.pipeline/reports/**', allowEmptyArchive: true]], archives)
    }

    private void assertAgentStructure() {
        assertEquals('none', declaration.agent.label)
        def pipeline = declaration.stages['Pipeline']
        def agent = pipeline.agent.kubernetes
        assertEquals('generic', agent.inheritFrom)
        assertEquals(observedConfig.podYaml, agent.yaml)
        assertEquals('merge', agent.yamlMergeStrategy)
        assertNull(agent.defaultContainer)
        Map pod = new Yaml().load(agent.yaml)
        assertEquals(['tools', 'trivy', 'sonarqube', 'jdk'], pod.spec.containers*.name)
        assertEquals('jenkins-builds', pipeline.stages['Build image'].agent.kubernetes.namespace)
        assertNull(pipeline.stages['Helm install'].agent.kubernetes.namespace)
        ['Build image': 'builder-medium', 'Helm install': 'deployer', 'Helm clean install': 'deployer'].each {
            String name, String parent ->
            assertEquals(parent, pipeline.stages[name].agent.kubernetes.inheritFrom)
            assertEquals(Boolean.TRUE, pipeline.stages[name].when.beforeAgent, name)
        }
    }
}
