package vars

import com.lesfurets.jenkins.unit.declarative.DeclarativePipeline
import com.lesfurets.jenkins.unit.declarative.DeclarativePipelineTest
import com.lesfurets.jenkins.unit.declarative.GenericPipelineDeclaration
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.yaml.snakeyaml.Yaml

import static org.junit.jupiter.api.Assertions.*

class ClusterConfigurablePipelineTest extends DeclarativePipelineTest {
    private DeclarativePipeline declaration
    private String configText
    private String chartVersion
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
        configText = fixture('argocd')
        chartVersion = '1.2.0'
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
        chartPresent = true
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
            declaration = GenericPipelineDeclaration.createComponent(DeclarativePipeline, binding, body)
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
            chartText()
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
            assertEquals('charts/Chart.yaml', path)
            chartText()
        })
        helper.registerAllowedMethod('sh', [Map], { Map args ->
            assertEquals([script: 'git log -1 --pretty=%an', returnStdout: true], args)
            author + '\n'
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
        // Real scripts, not preloaded config or pod stubs.
        Script configLoader = loadScript('vars/loadProjectConfig.groovy')
        Script podBuilder = loadScript('vars/agentPodYaml.groovy')
        helper.registerAllowedMethod('loadProjectConfig', [Map], configLoader.&call)
        helper.registerAllowedMethod('agentPodYaml', [Map], podBuilder.&call)
        helper.registerAllowedMethod('releaseRequest', [], loadScript('vars/releaseRequest.groovy').&call)
        helper.registerAllowedMethod('computeVersion', [Map], { Map cfg ->
            record('computeVersion', cfg)
            cfg.releaseVersion ?: '1.2.1-main-0067101-13'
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
            'runTestCommand'].each { String name ->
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
    void argocdOnMainRunsExactStageListAndRealConfigAndPod() {
        runPipeline()

        assertEquals(['Checkout', 'Render', 'Trivy secret scan', 'Helm test',
            'Package and upload chart', 'Opengrep scan', 'SonarQube scan', 'Trivy image scan', 'Trivy chart scan',
            'SecObserve security gate', 'Update chart version', 'Argo deploy'], leafStages())
        assertEquals(['computeVersion', 'renderChart', 'upstreamImages', 'trivySecretScan',
            'helmTest', 'helmPackageUpload', 'opengrepScan', 'sonarqubeScan', 'trivyImageScan',
            'trivyChartScan', 'secobserveGate', 'updateChartVersion', 'argoDeploy'], calls*.name)
        assertEquals(4, callNamed('secobserveGate').reportCount)
        assertEquals('1.2.1-main-0067101-13', callNamed('updateChartVersion').version)
        assertEquals('cluster', observedConfig.type)
        assertEquals('argocd', observedConfig['project-name'])
        assertEquals('c' * 40, observedConfig.gitCommit)
        assertEquals('https://github.com/raulstechtips/example.git', observedConfig.gitUrl)
        assertEquals(false, observedConfig['pipeline-steps']['helm-clean-install'])
        assertEquals('1.2.1-main-0067101-13', binding.getVariable('currentBuild').displayName)
        assertEquals(['project-pipeline-config.yaml', 'charts/Chart.yaml',
            'dev/raulstechtips/jenkins/tools.yaml', 'pipeline', 'checkout'], events)
        assertTrue(helper.callStack.any { it.methodName == 'echo' &&
            it.args[0].toString() == 'Steps for this build (main): render, trivy-secret-scan, helm-test, ' +
                'helm-package-upload, opengrep-scan, sonarqube, trivy-chart-scan, argo-deploy' })
        assertAgentStructure()
        assertFalse(agentEntries().any { it.contains('builder') || it.contains('deployer') })
        assertArchive()
        assertJobStatusSuccess()
        println 'ARGOCD-MAIN CALL STACK'
        printCallStack()
    }

    @Test
    void botCommitSkipsEveryLaterStageAndMarksNotBuilt() {
        configText = fixture('jenkins')
        enable('helm-install', 'helm-clean-install')
        author = 'raulstechtips-jenkins[bot]'
        runPipeline()

        assertEquals(['Checkout'], leafStages())
        assertTrue(calls.empty)
        assertEquals('NOT_BUILT', binding.getVariable('currentBuild').result)
        assertTrue(helper.callStack.any { it.methodName == 'echo' &&
            it.args[0].toString() == 'Steps for this build (main): ' })
        assertEquals('Commit by raulstechtips-jenkins[bot]: nothing to build.',
            binding.getVariable('currentBuild').description.toString())
        assertFalse(agentEntries().any { it.contains('builder') || it.contains('deployer') })
        assertArchive()
    }

    @Test
    void manualMainBuildRunsAfterBotCommit() {
        author = 'raulstechtips-jenkins[bot]'
        userCauses = [[userId: 'operator', userName: 'Operator']]

        runPipeline()

        assertNotNull(callNamed('helmPackageUpload'))
        assertNotNull(callNamed('secobserveGate'))
        assertNotNull(callNamed('argoDeploy'))
        assertJobStatusSuccess()
    }

    @Test
    void otherAuthorWithBotLikeNameDoesNotSkip() {
        author = 'raulstechtips-jenkins'
        runPipeline()
        assertTrue(leafStages().contains('Update chart version'))
        assertJobStatusSuccess()
    }

    @Test
    void releaseRunOnBotCommitIsNotSkipped() {
        author = 'raulstechtips-jenkins[bot]'
        binding.getVariable('params').RELEASE_VERSION = '1.3.0'
        runPipeline()
        assertEquals(['computeVersion', 'prepare'], calls.take(2)*.name)
        assertFalse(calls*.name.contains('updateChartVersion'))
        assertEquals(['publish', 'argoDeploy'], calls.takeRight(2)*.name)
        assertJobStatusSuccess()
    }

    @Test
    void mainWithChartUpdatesChartVersionWithoutAnyFlag() {
        configText = 'project-config:\n  project-name: demo\n'
        runPipeline()
        assertEquals(['computeVersion', 'renderChart', 'trivySecretScan', 'sonarqubeScan', 'secobserveGate', 'updateChartVersion'],
            calls*.name)
        assertJobStatusSuccess()
    }

    @Test
    void mainWithoutChartDoesNotUpdateChartVersion() {
        configText = 'project-config:\n  project-name: demo\n'
        chartPresent = false
        runPipeline()
        assertEquals(['computeVersion', 'trivySecretScan', 'sonarqubeScan', 'secobserveGate'], calls*.name)
        assertJobStatusSuccess()
    }

    @Test
    void botCommitOnFeatureBranchDoesNotSkipOrUpdateChartVersion() {
        featureBranch()
        author = 'raulstechtips-jenkins[bot]'
        runPipeline()
        assertFalse(calls*.name.contains('updateChartVersion'))
        assertTrue(leafStages().contains('Render'))
        assertJobStatusSuccess()
    }

    @Test
    void jenkinsFeatureBuildPassesDigestOnlyToScanAndUsesShellTests() {
        configText = fixture('jenkins')
        featureBranch()
        runPipeline()

        assertEquals(['Checkout', 'Render', 'Trivy secret scan', 'Helm test', 'Unit test',
            'Prepare image context', 'Build image', 'Package and upload chart', 'Opengrep scan',
            'SonarQube scan', 'Trivy image scan', 'Trivy chart scan', 'SecObserve security gate'], leafStages())
        assertEquals(digest, observedConfig.digest)
        assertNull(callNamed('helmPackageUpload').argument)
        assertEquals('ghcr.io/raulstechtips/jenkins-controller:' + observedConfig.version + '@' + digest,
            callNamed('trivyImageScan').argument)
        assertEquals('shell', callNamed('runTestCommand').argument)
        assertTrue(agentEntries().any { it.contains('builder') })
        assertFalse(agentEntries().any { it.contains('deployer') })
        assertJobStatusSuccess()
    }

    @Test
    void builtImageReferenceUsesFirstConfiguredRegistry() {
        configText = fixture('jenkins').replace('[ghcr]', '[harbor, ghcr]')
        runPipeline()
        assertEquals('harbor.prod.raulstechtips.dev/raulstechtips/jenkins-controller:' +
            observedConfig.version + '@' + digest, callNamed('trivyImageScan').argument)
    }

    @Test
    void chartWithoutImagesOrBuildSkipsImageScanStage() {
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
    void explicitImageSourcesRunImageScanWithoutChartOrBuild() {
        chartPresent = false
        configText = 'project-config:\n  project-name: demo\n  trivy-image-sources: [tools.yaml]\n' +
            '  pipeline-steps:\n    trivy-scan: true\n'
        runPipeline()

        assertNull(callNamed('renderChart'))
        assertNull(callNamed('buildDockerImage'))
        assertEquals('Trivy image scan', callNamed('trivyImageScan')?.stage)
        assertNull(callNamed('trivyImageScan').argument)
        assertNotNull(callNamed('secobserveGate'))
        assertJobStatusSuccess()
    }

    @Test
    void builtImageWithoutUpstreamsStillRunsImageScan() {
        configText = fixture('jenkins')
        upstreamImages = []
        runPipeline()

        assertEquals([], observedConfig.upstreamImages)
        assertEquals(digest, observedConfig.digest)
        assertTrue(leafStages().contains('Trivy image scan'))
        assertEquals('ghcr.io/raulstechtips/jenkins-controller:' + observedConfig.version + '@' + digest,
            callNamed('trivyImageScan').argument)
        assertJobStatusSuccess()
    }

    @Test
    void disabledTrivySkipsDiscoveryAndImageScanEvenWithBuiltImage() {
        configText = fixture('jenkins').replace('trivy-scan: true', 'trivy-scan: false')
        runPipeline()

        assertEquals(digest, observedConfig.digest)
        assertNull(callNamed('upstreamImages'))
        assertNull(callNamed('trivyImageScan'))
        assertFalse(leafStages().contains('Trivy image scan'))
        assertJobStatusSuccess()
    }

    @Test
    void helmInstallOnBranchUsesVersionOnly() {
        configText = fixture('jenkins')
        enable('helm-install')
        featureBranch()
        runPipeline()
        assertEquals(['Helm install', 'SecObserve security gate'], leafStages().takeRight(2))
        assertNull(callNamed('helmInstall').argument)
        assertEquals(1, agentEntries().count { it.contains('deployer') })
        assertJobStatusSuccess()
    }

    @Test
    void helmInstallOnMainRunsOnDeployer() {
        enable('helm-install')
        runPipeline()
        assertEquals('Helm install', callNamed('helmInstall').stage)
        assertEquals(1, agentEntries().count { it.contains('deployer') })
        assertJobStatusSuccess()
    }

    @Test
    void helmInstallDoesNotRunInRelease() {
        configText = fixture('jenkins')
        enable('helm-install')
        binding.getVariable('params').RELEASE_VERSION = '1.3.0'
        runPipeline()
        assertNotNull(callNamed('publish'))
        assertNull(callNamed('helmInstall'))
        assertFalse(agentEntries().any { it.contains('deployer') })
        assertJobStatusSuccess()
    }

    @Test
    void bothInstallFlagsOnBranchRunOnlyCleanInstall() {
        configText = fixture('jenkins')
        enable('helm-install', 'helm-clean-install')
        featureBranch()
        runPipeline()
        assertEquals(['Helm clean install', 'SecObserve security gate'], leafStages().takeRight(2))
        assertFalse(calls*.name.contains('helmInstall'))
        assertNull(callNamed('helmCleanInstall').argument)
        assertEquals(1, agentEntries().count { it.contains('deployer') })
        assertJobStatusSuccess()
    }

    @Test
    void releaseVersionNotStartedByReleaseJobErrorsBeforePipeline() {
        binding.getVariable('params').RELEASE_VERSION = '1.3.0'
        upstreamCauses = [[upstreamProject: 'Jobs/other']]
        def failure = assertThrows(IllegalArgumentException) { runPipeline() }
        assertEquals('A release must be started from the platform-operations job Jobs/release.', failure.message)
        assertNoPipeline()
    }

    @Test
    void releaseRunPassesReleaseNotesToPrepare() {
        binding.getVariable('params').RELEASE_VERSION = '1.3.0'
        binding.getVariable('params').RELEASE_NOTES = 'Notes'
        runPipeline()
        assertEquals('Notes', observedConfig.releaseNotes)
        assertJobStatusSuccess()
    }

    @Test
    void releaseVersionOnBranchErrorsBeforePipelineOrAnyPod() {
        featureBranch()
        binding.getVariable('params').RELEASE_VERSION = '1.3.0'
        def failure = assertThrows(IllegalArgumentException) { runPipeline() }
        assertEquals('RELEASE_VERSION is only allowed on the main job.', failure.message)
        assertNoPipeline()
        assertTrue(events.contains('dev/raulstechtips/jenkins/tools.yaml'))
        println 'RELEASE_VERSION-ON-BRANCH: ' + failure.message
        println 'Pipeline declarations: 0; entered stages: 0; agent entries: 0; result: FAILURE'
    }

    @Test
    void releaseVersionOnPullRequestErrorsEvenWhenBranchNameIsMain() {
        binding.getVariable('env').CHANGE_ID = '42'
        binding.getVariable('env').CHANGE_BRANCH = 'feature/DEVSECOPS-34-x'
        binding.getVariable('params').RELEASE_VERSION = '1.3.0'
        assertThrows(IllegalArgumentException) { runPipeline() }
        assertNoPipeline()
    }

    @Test
    void pullRequestNeverDeploysToArgoOrTriggersReleaseCommitSkip() {
        binding.getVariable('env').CHANGE_ID = '42'
        binding.getVariable('env').CHANGE_BRANCH = 'bugfix/ABC-1'
        author = 'raulstechtips-jenkins[bot]'
        runPipeline()
        assertTrue(leafStages().contains('Render'))
        assertFalse(calls*.name.contains('argoDeploy'))
        assertEquals('SonarQube scan', callNamed('sonarqubeScan')?.stage)
        assertFalse(calls*.name.contains('updateChartVersion'))
        assertJobStatusSuccess()
    }

    @Test
    void mainReleasePreparesInCheckoutAndPublishesBeforeArgoWithoutInstall() {
        configText = fixture('jenkins')
        enable('helm-install', 'helm-clean-install')
        binding.getVariable('params').RELEASE_VERSION = '1.3.0'
        runPipeline()

        assertEquals(['computeVersion', 'prepare'], calls.take(2)*.name)
        assertEquals('Checkout', callNamed('prepare').stage)
        assertEquals(['publish', 'argoDeploy'], calls.takeRight(2)*.name)
        assertTrue(calls.indexOf(callNamed('prepare')) < calls.indexOf(callNamed('stash')))
        assertTrue(calls.indexOf(callNamed('runTestCommand')) < calls.indexOf(callNamed('stash')))
        assertTrue(calls.indexOf(callNamed('stash')) < calls.indexOf(callNamed('buildDockerImage')))
        assertEquals('Argo deploy', leafStages().last())
        assertTrue(calls.every { it.name == 'computeVersion' || it.version == '1.3.0' })
        assertEquals('1.3.0', binding.getVariable('currentBuild').displayName)
        assertFalse(agentEntries().any { it.contains('deployer') })
        assertArchive()
        assertJobStatusSuccess()
    }

    @Test
    void failedReleasePushPreventsArgoDeployment() {
        configText = fixture('jenkins')
        binding.getVariable('params').RELEASE_VERSION = '1.3.0'
        failingStep = 'publish'
        assertThrows(IllegalArgumentException) { runPipeline() }
        assertNotNull(callNamed('helmPackageUpload'))
        assertNotNull(callNamed('publish'))
        assertNull(callNamed('argoDeploy'))
        assertJobStatusFailure()
    }

    @Test
    void failedUnitTestPreventsImagePublication() {
        configText = fixture('jenkins')
        failingStep = 'runTestCommand'
        assertThrows(IllegalArgumentException) { runPipeline() }
        assertNull(callNamed('stash'))
        assertNull(callNamed('buildDockerImage'))
        assertNull(callNamed('helmPackageUpload'))
        assertJobStatusFailure()
    }

    @Test
    void releaseRerunWithSameParameterStillCallsPrepare() {
        // A failed prior run has not pushed its local release commit or tag.
        binding.getVariable('params').RELEASE_VERSION = '1.3.0'
        runPipeline()
        assertEquals('1.3.0', callNamed('prepare').releaseVersion)
        assertEquals(['publish', 'argoDeploy'], calls.takeRight(2)*.name)
        assertJobStatusSuccess()
    }

    @Test
    void existingTagPrepareFailureStopsReleaseAndAllLaterSteps() {
        binding.getVariable('params').RELEASE_VERSION = '1.3.0'
        failingStep = 'prepare'
        def failure = assertThrows(IllegalArgumentException) { runPipeline() }
        assertEquals('Tag 1.3.0 already exists', failure.message)
        assertEquals(['Checkout'], leafStages())
        assertEquals(['computeVersion', 'prepare'], calls*.name)
        assertJobStatusFailure()
    }

    @Test
    void failingScanStopsBuildUploadDeployAndRelease() {
        configText = fixture('jenkins')
        binding.getVariable('params').RELEASE_VERSION = '1.3.0'
        failingStep = 'trivySecretScan'
        assertThrows(IllegalArgumentException) { runPipeline() }
        assertEquals(['computeVersion', 'prepare', 'renderChart', 'upstreamImages', 'trivySecretScan'], calls*.name)
        assertFalse(agentEntries().any { it.contains('builder') || it.contains('deployer') })
        assertJobStatusFailure()
        // The post block belongs to the 'Pipeline' stage, not to the pipeline.
        assertNotNull(declaration.stages['Pipeline'].post.always)
        assertNull(declaration.post)
    }

    @Test
    void configErrorPreventsPipelineDeclarationAndPods() {
        configText = fixture('unknown-flag')
        def failure = assertThrows(IllegalArgumentException) { runPipeline() }
        assertTrue(failure.message.contains('trivy-scna'))
        assertNoPipeline()
        assertFalse(events.contains('dev/raulstechtips/jenkins/tools.yaml'))
    }

    @Test
    void malformedYamlPreventsPipelineDeclarationAndPods() {
        configText = 'project-config: ['
        assertThrows(IllegalArgumentException) { runPipeline() }
        assertNoPipeline()
    }

    @Test
    void disabledFlagsAndAbsentChartSkipAllOptionalStagesAndAgents() {
        configText = 'project-config:\n  project-name: demo\n  pipeline-steps:\n' +
            '    trivy-secret-scan: false\n    sonarqube: false\n'
        chartPresent = false
        featureBranch()
        runPipeline()
        assertEquals(['Checkout'], leafStages())
        assertEquals(['computeVersion'], calls*.name)
        assertEquals(1, agentEntries().count { it.contains('kubernetes:') })
        assertArchive()
        assertJobStatusSuccess()
    }

    @Test
    void agentDeclarationsUseRealPodAndBeforeAgentForEveryOwnAgentStage() {
        runPipeline()
        assertAgentStructure()
        assertEquals(['Checkout', 'Render', 'Trivy secret scan', 'Helm test', 'Unit test',
            'Prepare image context', 'Build image', 'Package and upload chart', 'Opengrep scan',
            'SonarQube scan', 'Trivy image scan', 'Trivy chart scan', 'Helm clean install', 'Helm install',
            'SecObserve security gate', 'Update chart version', 'Release', 'Argo deploy'],
            declaration.stages['Pipeline'].stages.keySet() as List)
        assertNotNull(declaration.stages['Pipeline'].post.always)
        assertNull(declaration.post)
        assertTrue(helper.callStack.any { it.methodName == 'skipDefaultCheckout' })
        assertTrue(helper.callStack.any { it.methodName == 'disableConcurrentBuilds' })
        assertTrue(helper.callStack.any { it.methodName == 'timeout' &&
            it.args[0] == [time: 60, unit: 'MINUTES'] })
        assertTrue(helper.callStack.any { it.methodName == 'buildDiscarder' &&
            it.args[0] == [numToKeepStr: '20', artifactNumToKeepStr: '10'] })
        assertNotNull(declaration.params)
        assertEquals('', binding.getVariable('params').RELEASE_VERSION)
    }

    @Test
    void strictSecurityGateRunsAfterPublicationAndPreventsMainDelivery() {
        configText = fixture('jenkins')
        configText = configText.replace('  pipeline-steps:',
            '  security-gate-fail: true\n  pipeline-steps:')
        gateRejected = true
        assertThrows(IllegalArgumentException) { runPipeline() }
        assertEquals(4, callNamed('secobserveGate').reportCount)
        assertNotNull(callNamed('buildDockerImage'))
        assertNotNull(callNamed('helmPackageUpload'))
        assertEquals('secobserveGate', calls.last().name)
        assertNull(callNamed('updateChartVersion'))
        assertNull(callNamed('argoDeploy'))
        assertJobStatusFailure()
    }

    @Test
    void strictSecurityGateAllowsBranchInstallButPreventsReleasePublication() {
        for (boolean release : [false, true]) {
            if (release) {
                setUp()
            }
            configText = fixture('jenkins')
            enable('helm-install', 'helm-clean-install')
            if (release) {
                binding.getVariable('params').RELEASE_VERSION = '1.3.0'
            } else {
                featureBranch()
            }
            configText = configText.replace('  pipeline-steps:',
                '  security-gate-fail: true\n  pipeline-steps:')
            gateRejected = true
            assertThrows(IllegalArgumentException) { runPipeline() }
            assertNotNull(callNamed('helmPackageUpload'))
            assertNull(callNamed('helmInstall'))
            assertEquals(!release, callNamed('helmCleanInstall') != null)
            assertNull(callNamed('publish'))
            assertNull(callNamed('argoDeploy'))
            assertEquals(!release, agentEntries().any { it.contains('deployer') })
            assertJobStatusFailure()
        }
    }

    @Test
    void advisorySecurityGateAllowsMainDeliveryAfterAllReports() {
        configText = fixture('jenkins').replace('  pipeline-steps:',
            '  security-gate-fail: false\n  pipeline-steps:')
        gateRejected = true
        runPipeline()
        assertEquals(4, callNamed('secobserveGate').reportCount)
        assertEquals(['secobserveGate', 'updateChartVersion', 'argoDeploy'], calls.takeRight(3)*.name)
        assertJobStatusSuccess()
    }

    @Test
    void imageScanUsesPublishedInventoryAndPreservesExplicitOldTagOverride() {
        configText = fixture('jenkins')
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
        configText = fixture('jenkins')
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
        loadScript('vars/clusterConfigurablePipeline.groovy').call()
    }

    private void record(String name, Map cfg, String argument = null) {
        observedConfig = cfg
        if (name in ['trivySecretScan', 'opengrepScan', 'trivyImageScan', 'trivyChartScan']) {
            cfg.securityReports << [path: ".pipeline/reports/${name}.json", service: name]
        }
        calls << [name: name, argument: argument, reportCount: cfg.securityReports.size(),
            imageInventory: cfg.upstreamImages?.collect { it }, version: cfg.version,
            releaseVersion: cfg.releaseVersion, stage: leafStages().last()]
        if (name == failingStep) {
            binding.getVariable('currentBuild').result = 'FAILURE'
            throw new IllegalArgumentException(name == 'prepare' ?
                'Tag 1.3.0 already exists' : 'Trivy found a secret.')
        }
    }

    private Map callNamed(String name) { calls.find { it.name == name } }
    private String fixture(String name) { getClass().getResource("/fixtures/config/${name}.yaml").text }
    private String chartText() { "name: demo\nversion: ${chartVersion}\n" }
    private void featureBranch() { binding.getVariable('env').BRANCH_NAME = 'feature/DEVSECOPS-34-x' }
    private void enable(String... flags) {
        flags.each { configText = configText.replace(it + ': false', it + ': true') }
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
        assertEquals(['tools', 'helm', 'kubeconform', 'trivy', 'sonarqube'], pod.spec.containers*.name)
        assertEquals('jenkins-builds', pipeline.stages['Build image'].agent.kubernetes.namespace)
        assertNull(pipeline.stages['Helm install'].agent.kubernetes.namespace)
        ['Build image': 'builder', 'Helm install': 'deployer', 'Helm clean install': 'deployer'].each {
            String name, String parent ->
            assertEquals(parent, pipeline.stages[name].agent.kubernetes.inheritFrom)
            assertEquals(Boolean.TRUE, pipeline.stages[name].when.beforeAgent, name)
        }
    }
}
