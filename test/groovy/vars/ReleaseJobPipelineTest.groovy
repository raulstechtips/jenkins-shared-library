package vars

import com.lesfurets.jenkins.unit.declarative.DeclarativePipeline
import com.lesfurets.jenkins.unit.declarative.DeclarativePipelineTest
import com.lesfurets.jenkins.unit.declarative.GenericPipelineDeclaration
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.yaml.snakeyaml.Yaml

import static org.junit.jupiter.api.Assertions.*

class ReleaseJobPipelineTest extends DeclarativePipelineTest {
    private DeclarativePipeline declaration
    private List<Map> choices
    private List<Map> builds
    private List<Map> commands
    private Map environment
    private String tags

    @Override
    @BeforeEach
    void setUp() throws Exception {
        super.setUp()
        declaration = null
        choices = []
        builds = []
        commands = []
        environment = [:]
        tags = 'a\trefs/tags/1.2.3\nb\trefs/tags/1.10.0\nc\trefs/tags/1.10.0^{}\nd\trefs/tags/2.0.0-rc1\n'
        binding.setVariable('env', environment)
        binding.setVariable('params', [:])
        helper.registerAllowedMethod('error', [String]) { String message -> throw new IllegalArgumentException(message) }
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
        helper.registerAllowedMethod('activeChoice', [Map]) { Map args -> choices << args }
        helper.registerAllowedMethod('groovyScript', [Map]) { Map args -> args }
        helper.registerAllowedMethod('withEnv', [List, Closure]) { List values, Closure body ->
            values.each { String value -> environment[value.substring(0, value.indexOf('='))] = value.substring(value.indexOf('=') + 1) }
            body()
        }
        helper.registerAllowedMethod('usernamePassword', [Map]) { Map args -> args }
        helper.registerAllowedMethod('withCredentials', [List, Closure]) { List values, Closure body ->
            assertEquals('github-app', values[0].credentialsId)
            assertEquals('GH_TOKEN', values[0].passwordVariable)
            body()
        }
        helper.registerAllowedMethod('sh', [Map]) { Map args ->
            commands << [script: args.script, repoUrl: environment.REPO_URL]
            assertTrue(args.returnStdout as boolean)
            tags
        }
        helper.registerAllowedMethod('build', [Map]) { Map args -> builds << args }
        helper.registerAllowedMethod('string', [Map]) { Map args -> [type: 'string'] + args }
        helper.registerAllowedMethod('text', [Map]) { Map args -> [type: 'text'] + args }
    }

    private void run(Map values) {
        binding.setVariable('params', new LinkedHashMap(values))
        loadScript('vars/releaseJobPipeline.groovy').call()
    }

    @Test
    void bumpsTheHighestReleaseTagAndStartsTheRepositoryMainJob() {
        run(REPOSITORY: 'argocd', BUMP: 'Minor', RELEASE_NOTES: '### Notes\n\n- one')

        assertEquals(1, commands.size())
        assertTrue(commands[0].script.startsWith('set +x\n'))
        assertTrue(commands[0].script.endsWith('git ls-remote --tags "$REPO_URL"'))
        assertEquals('https://github.com/raulstechtips/argocd.git', commands[0].repoUrl)
        assertEquals(1, builds.size())
        assertEquals('raulstechtips/argocd/main', builds[0].job)
        assertTrue(builds[0].wait as boolean)
        assertTrue(builds[0].propagate as boolean)
        assertEquals([[type: 'string', name: 'RELEASE_VERSION', value: '1.11.0'],
            [type: 'text', name: 'RELEASE_NOTES', value: '### Notes\n\n- one']], builds[0].parameters)
        assertEquals('argocd 1.11.0', binding.getVariable('currentBuild').displayName)
        def agent = declaration.stages['Version'].agent.kubernetes
        assertEquals('generic', agent.inheritFrom)
        assertEquals(['tools'], new Yaml().load(agent.yaml).spec.containers*.name)
        assertJobStatusSuccess()
    }

    @Test
    void eachBumpChangesItsPart() {
        Map expected = [Major: '2.0.0', Minor: '1.11.0', Patch: '1.10.1']
        expected.each { String bump, String version ->
            builds.clear()
            run(REPOSITORY: 'demo', BUMP: bump)
            assertEquals(version, builds[0].parameters[0].value)
            assertEquals('', builds[0].parameters[1].value)
        }
    }

    @Test
    void firstReleaseStartsFromZero() {
        tags = 'a\trefs/tags/v1.0.0\n'
        run(REPOSITORY: 'demo', BUMP: 'Patch')
        assertEquals('0.0.1', builds[0].parameters[0].value)
    }

    @Test
    void withoutRepositoryTheStagesAreSkipped() {
        run([:])
        assertEquals('No REPOSITORY: nothing to release.', binding.getVariable('currentBuild').description)
        assertTrue(commands.isEmpty())
        assertTrue(builds.isEmpty())
        assertJobStatusSuccess()
    }

    @Test
    void parametersAreTheRepositoryListTheBumpRadioAndNotes() {
        run([:])
        Map repository = choices.find { it.name == 'REPOSITORY' }
        assertEquals('PT_SINGLE_SELECT', repository.choiceType)
        assertFalse(repository.script.script.sandbox as boolean)
        assertTrue(repository.script.script.script.contains("getItemByFullName('raulstechtips')"))
        assertTrue(repository.script.script.script.contains("getParameterDefinition('RELEASE_VERSION')"))
        assertTrue(repository.script.fallbackScript.sandbox as boolean)
        Map bump = choices.find { it.name == 'BUMP' }
        assertEquals('PT_RADIO', bump.choiceType)
        assertEquals("return ['Major', 'Minor', 'Patch:selected']", bump.script.script.script)
        assertTrue(bump.script.script.sandbox as boolean)
    }

    @Test
    void badRepositoryOrBumpFailsBeforeThePipeline() {
        def failure = assertThrows(IllegalArgumentException) { run(REPOSITORY: 'a b', BUMP: 'Patch') }
        assertEquals('REPOSITORY must be a repository name, got: a b', failure.message)
        failure = assertThrows(IllegalArgumentException) { run(REPOSITORY: 'demo', BUMP: 'patch') }
        assertEquals('BUMP must be Major, Minor or Patch, got: patch', failure.message)
        assertNull(declaration)
        assertTrue(builds.isEmpty())
    }
}
