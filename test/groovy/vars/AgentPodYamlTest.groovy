package vars

import com.lesfurets.jenkins.unit.BasePipelineTest
import groovy.json.JsonSlurper
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.yaml.snakeyaml.Yaml

import static org.junit.jupiter.api.Assertions.*

class AgentPodYamlTest extends BasePipelineTest {
    private String toolsText
    private Map tools
    private List readResources
    private List parsedResources

    @Override
    @BeforeEach
    void setUp() throws Exception {
        super.setUp()
        toolsText = new File('resources/dev/raulstechtips/jenkins/tools.yaml').text
        tools = new Yaml().load(toolsText)
        readResources = []
        parsedResources = []
        helper.registerAllowedMethod('libraryResource', [String]) { String path ->
            readResources.add(path)
            assertEquals('dev/raulstechtips/jenkins/tools.yaml', path)
            toolsText
        }
        helper.registerAllowedMethod('readYaml', [Map]) { Map args ->
            parsedResources.add(args.text)
            assertEquals(toolsText, args.text)
            tools
        }
    }

    private Map config(String type, boolean chartPresent, Map steps = [:]) {
        Map flags = [
            'helm-test': false,
            'trivy-scan': false,
            'opengrep-scan': false,
            'unit-test': false,
            'build-docker-image': false,
            'helm-package-upload': false,
            'helm-install': false,
            'helm-clean-install': false,
            'argo-deploy': false
        ]
        if (type in ['java', 'python', 'node']) {
            flags.build = false
        }
        flags.putAll(steps)
        [type: type, chartPresent: chartPresent, 'pipeline-steps': flags]
    }

    private Map pod(Map cfg) {
        String yaml = loadScript('vars/agentPodYaml.groovy').call(cfg)
        assertEquals(['dev/raulstechtips/jenkins/tools.yaml'], readResources)
        assertEquals([toolsText], parsedResources)
        new JsonSlurper().parseText(yaml)
    }

    @Test
    void allFlagsClusterUsesRealPinnedToolsResource() {
        Map result = pod(config('cluster', true, [
            'helm-test': true,
            'trivy-scan': true,
            'opengrep-scan': true,
            'sonarqube': true,
            'unit-test': true,
            'build-docker-image': true,
            'helm-package-upload': true,
            'helm-install': true,
            'helm-clean-install': true,
            'argo-deploy': true
        ]))

        assertEquals(['tools', 'helm', 'kubeconform', 'trivy', 'sonarqube'], result.spec.containers*.name)
        assertTrue(result.spec.containers.every { it.image.contains('@sha256:') })
        assertEquals([tools: '1Gi', helm: '1Gi', kubeconform: '1Gi', trivy: '2Gi', sonarqube: '4Gi'],
            result.spec.containers.collectEntries { [(it.name): it.resources.limits.memory] })
    }

    @Test
    void sonarqubeUsesThePinnedOfficialImageWithoutRoot() {
        Map spec = pod(config('cluster', false, [sonarqube: true])).spec
        Map scanner = spec.containers.find { it.name == 'sonarqube' }

        assertTrue(scanner.image ==~ /sonarsource\/sonar-scanner-cli:[^@]+@sha256:[0-9a-f]{64}/)
        assertEquals("sonarsource/sonar-scanner-cli:${tools.sonarqube.version}@${tools.sonarqube.digest}".toString(),
            scanner.image)
        assertEquals(['sleep'], scanner.command)
        assertEquals(['infinity'], scanner.args)
        assertTrue(spec.securityContext.runAsNonRoot)
        assertEquals(1000, scanner.securityContext.runAsUser)
        assertFalse(spec.automountServiceAccountToken)
    }

    @Test
    void javaConfigIncludesJdk() {
        Map result = pod(config('java', false))

        assertTrue(result.spec.containers*.name.contains('jdk'))
    }

    @Test
    void pythonAndNodeConfigsIncludeTheirPinnedContainer() {
        ['python', 'node'].each { String type ->
            readResources.clear()
            parsedResources.clear()
            Map container = pod(config(type, false)).spec.containers.find { it.name == type }
            assertEquals(tools[type].image, container.image)
            assertTrue(container.image ==~ /.+:[^@]+@sha256:[0-9a-f]{64}/)
            assertEquals(tools[type].digest, container.image.substring(container.image.indexOf('@') + 1))
        }
    }

    @Test
    void chartAbsentExcludesHelmContainer() {
        Map result = pod(config('cluster', false))

        assertFalse(result.spec.containers*.name.contains('helm'))
    }

    @Test
    void disablesServiceAccountTokenAndRequiresNonRootUser() {
        Map result = pod(config('cluster', false))

        assertFalse(result.spec.automountServiceAccountToken)
        assertEquals(true, result.spec.securityContext.runAsNonRoot)
        assertEquals(1000, result.spec.securityContext.runAsUser)
    }
}
