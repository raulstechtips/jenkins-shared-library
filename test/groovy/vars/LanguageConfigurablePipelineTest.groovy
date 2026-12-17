package vars

import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

import static org.junit.jupiter.api.Assertions.*

class LanguageConfigurablePipelineTest extends LanguagePipelineTestSupport {

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    void chartlessProjectWithImageSourcesHonorsTrivyFlag(boolean trivyEnabled) {
        configText = 'project-config:\n  project-name: demo\n  trivy-image-sources: [tools.yaml]\n' +
            "  pipeline-steps:\n    trivy-secret-scan: false\n    trivy-scan: ${trivyEnabled}\n"
        loadScript('vars/languageConfigurablePipeline.groovy')
            .call(type: 'java', container: 'jdk', imageContextExcludes: '.git/**')

        assertFalse(observedConfig.chartPresent)
        assertNull(callNamed('buildDockerImage'))
        if (trivyEnabled) {
            assertEquals('Trivy image scan', callNamed('trivyImageScan')?.stage)
            assertNull(callNamed('trivyImageScan').argument)
            assertEquals(1, callNamed('secobserveGate')?.reportCount)
        } else {
            assertNull(callNamed('trivyImageScan'))
            assertNull(callNamed('secobserveGate'))
        }
        assertJobStatusSuccess()
    }

    @Test
    void usesTheTypeContainerAndExcludesItIsGiven() {
        configText = 'project-config:\n  project-name: demo\n  build-command: make\n' +
            '  test-command: make test\n  publish-targets: [ghcr]\n  pipeline-steps:\n' +
            '    build: true\n    unit-test: true\n    build-docker-image: true\n'
        loadScript('vars/languageConfigurablePipeline.groovy')
            .call(type: 'node', container: 'custom', imageContextExcludes: 'skip/**')

        assertEquals('node', observedConfig.type)
        assertEquals(['custom', 'custom'],
            calls.findAll { it.name in ['runBuildCommand', 'runTestCommand'] }*.argument)
        assertEquals('skip/**', stashes[0].excludes)
        assertEquals(['tools', 'trivy', 'sonarqube', 'node'], pod().spec.containers*.name)
        assertJobStatusSuccess()
    }

    @Test
    void sonarqubeOptOutSkipsTheStageAndContainerButKeepsSecretScan() {
        configText = 'project-config:\n  project-name: demo\n  pipeline-steps:\n    sonarqube: false\n'
        loadScript('vars/languageConfigurablePipeline.groovy')
            .call(type: 'java', container: 'jdk', imageContextExcludes: '.git/**')

        assertFalse(leafStages().contains('SonarQube scan'))
        assertNull(callNamed('sonarqubeScan'))
        assertFalse(pod().spec.containers*.name.contains('sonarqube'))
        assertNotNull(callNamed('trivySecretScan'))
        assertJobStatusSuccess()
    }

    @Test
    void releaseVersionOnBranchErrorsBeforePipeline() {
        configText = 'project-config:\n  project-name: demo\n'
        binding.getVariable('env').BRANCH_NAME = 'feature/SWEALTH-333-x'
        binding.getVariable('params').RELEASE_VERSION = '1.0.0'
        def failure = assertThrows(IllegalArgumentException) {
            loadScript('vars/languageConfigurablePipeline.groovy')
                .call(type: 'python', container: 'python', imageContextExcludes: '.git/**')
        }
        assertEquals('RELEASE_VERSION is only allowed on the main job.', failure.message)
        assertNull(declaration)
    }

    @Test
    void misspelledBuildFlagSuggestsBuildForPython() {
        configText = 'project-config:\n  project-name: demo\n  pipeline-steps:\n    biuld: true\n'
        def failure = assertThrows(IllegalArgumentException) {
            loadScript('vars/languageConfigurablePipeline.groovy')
                .call(type: 'python', container: 'python', imageContextExcludes: '.git/**')
        }
        assertTrue(failure.message.contains("Did you mean 'build'?"), failure.message)
        assertNull(declaration)
    }
}
