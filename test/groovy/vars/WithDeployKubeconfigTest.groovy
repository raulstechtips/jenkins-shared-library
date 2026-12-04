package vars

import com.lesfurets.jenkins.unit.BasePipelineTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import static org.junit.jupiter.api.Assertions.*

class WithDeployKubeconfigTest extends BasePipelineTest {
    private static final String FILE = '/dev/shm/kubeconfig.abc123'
    private List events
    private List credentialIds
    private boolean credentialsBound
    private List env

    @Override
    @BeforeEach
    void setUp() throws Exception {
        super.setUp()
        events = []
        credentialIds = []
        credentialsBound = false
        env = []
        helper.registerAllowedMethod('libraryResource', [String]) { String path -> new File("resources/${path}").text }
        helper.registerAllowedMethod('readYaml', [Map]) { Map args -> new org.yaml.snakeyaml.Yaml().load(args.text) }
        helper.registerAllowedMethod('usernamePassword', [Map]) { Map args -> args }
        helper.registerAllowedMethod('withCredentials', [List, Closure]) { List bindings, Closure body ->
            credentialIds.addAll(bindings*.credentialsId)
            credentialsBound = true
            try {
                body.call()
            } finally {
                credentialsBound = false
            }
        }
        helper.registerAllowedMethod('sh', [Map]) { Map args ->
            events << ['fetch', credentialsBound]
            "${FILE}\n"
        }
        helper.registerAllowedMethod('sh', [String]) { String script -> events << ['sh', script] }
        helper.registerAllowedMethod('withEnv', [List, Closure]) { List vars, Closure body ->
            env = vars
            try {
                body.call()
            } finally {
                env = []
            }
        }
    }

    private void run(Closure body) {
        loadScript('vars/withDeployKubeconfig.groovy').call(body)
    }

    @Test
    void fetchesWithTheCredentialThenRunsTheBodyWithKubeconfigAndRemovesTheFile() {
        run {
            events << ['body', env, credentialsBound]
        }
        assertEquals(['jenkins-infisical'], credentialIds)
        assertEquals([
            ['fetch', true],
            ['body', ["KUBECONFIG=${FILE}".toString()], false],
            ['sh', "rm -f '${FILE}'".toString()]], events)
    }

    @Test
    void removesTheFileWhenTheBodyFails() {
        assertThrows(IllegalStateException) {
            run { throw new IllegalStateException('helm failed') }
        }
        assertEquals(['sh', "rm -f '${FILE}'".toString()], events.last())
    }
}
