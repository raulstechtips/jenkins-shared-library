package vars

import com.lesfurets.jenkins.unit.declarative.DeclarativePipeline
import com.lesfurets.jenkins.unit.declarative.DeclarativePipelineTest
import com.lesfurets.jenkins.unit.declarative.GenericPipelineDeclaration
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.yaml.snakeyaml.Yaml

import static org.junit.jupiter.api.Assertions.*

class RenovatePipelineTest extends DeclarativePipelineTest {
    private DeclarativePipeline declaration
    private List<Boolean> runs
    private List<String> crons

    @Override
    @BeforeEach
    void setUp() throws Exception {
        super.setUp()
        runs = []
        crons = []
        binding.setVariable('params', [:])
        helper.registerAllowedMethod('cron', [String]) { String spec -> crons << spec }
        helper.registerAllowedMethod('merge', [], { -> 'merge' })
        helper.registerAllowedMethod('pipeline', [Closure]) { Closure body ->
            GenericPipelineDeclaration.binding = binding
            declaration = GenericPipelineDeclaration.createComponent(DeclarativePipeline, body)
            declaration.execute(delegate)
        }
        helper.registerAllowedMethod('libraryResource', [String]) { String path -> getClass().getResource('/' + path).text }
        helper.registerAllowedMethod('readYaml', [Map]) { Map args -> new Yaml().load(args.text as String) }
        helper.registerAllowedMethod('logRotator', [Map]) { Map args -> args }
        helper.registerAllowedMethod('buildDiscarder', [Map]) { Map args -> }
        helper.registerAllowedMethod('renovateRun', [Boolean]) { Boolean dryRun -> runs << dryRun }
    }

    @Test
    void withoutArgumentsItHasNoTimerAndChangesNothing() {
        loadScript('vars/renovatePipeline.groovy').call()
        assertEquals([true], runs)
        assertEquals([''], crons)
        def agent = declaration.stages['Renovate'].agent.kubernetes
        assertEquals('generic', agent.inheritFrom)
        assertEquals(['tools', 'renovate'], new Yaml().load(agent.yaml).spec.containers*.name)
        assertJobStatusSuccess()
    }

    @Test
    void liveConfigurationUsesTheTimer() {
        loadScript('vars/renovatePipeline.groovy').call(schedule: 'H * * * *', dryRun: false)
        assertEquals([false], runs)
        assertEquals(['H * * * *'], crons)
    }

    @Test
    void manualDryRunOfALiveJobKeepsTheTimer() {
        binding.setVariable('params', [DRY_RUN: true])
        loadScript('vars/renovatePipeline.groovy').call(schedule: 'H * * * *', dryRun: false)
        assertEquals([true], runs)
        assertEquals(['H * * * *'], crons)
    }
}
