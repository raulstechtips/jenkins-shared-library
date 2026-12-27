package vars

import com.lesfurets.jenkins.unit.BasePipelineTest
import groovy.json.JsonSlurper
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

import static org.junit.jupiter.api.Assertions.*

class RenovateRunTest extends BasePipelineTest {
    private Map<String, String> files
    private List<Map> commands
    private List<String> environment
    private String activeContainer
    private boolean credentials

    @Override
    @BeforeEach
    void setUp() throws Exception {
        super.setUp()
        files = [:]
        commands = []
        environment = []
        helper.registerAllowedMethod('container', [String, Closure]) { String name, Closure body ->
            activeContainer = name
            try { body.call() } finally { activeContainer = null }
        }
        helper.registerAllowedMethod('libraryResource', [String]) { String path -> getClass().getResource('/' + path).text }
        helper.registerAllowedMethod('writeFile', [Map]) { Map args -> files[args.file as String] = args.text as String }
        helper.registerAllowedMethod('usernamePassword', [Map]) { Map args ->
            assertEquals('renovate-github-app', args.credentialsId)
            assertEquals('RENOVATE_TOKEN', args.passwordVariable)
            args
        }
        helper.registerAllowedMethod('withCredentials', [List, Closure]) { List bindings, Closure body ->
            credentials = true
            try { body.call() } finally { credentials = false }
        }
        helper.registerAllowedMethod('withEnv', [List, Closure]) { List values, Closure body ->
            environment = values
            try { body.call() } finally { environment = [] }
        }
        helper.registerAllowedMethod('sh', [String]) { String text ->
            commands << [text: text, container: activeContainer, credentials: credentials, environment: environment]
        }
    }

    @Test
    void dryRunSetsTheFullDryRunMode() {
        loadScript('vars/renovateRun.groovy').call(true)
        assertEquals([[text: 'renovate', container: 'renovate', credentials: true,
            environment: ['RENOVATE_CONFIG_FILE=/home/jenkins/agent/renovate/config.json', 'RENOVATE_DRY_RUN=full']]], commands)
    }

    @Test
    void liveRunDoesNotSetTheDryRunMode() {
        loadScript('vars/renovateRun.groovy').call(false)
        assertEquals(['RENOVATE_CONFIG_FILE=/home/jenkins/agent/renovate/config.json'], commands[0].environment)
        assertEquals('Live run', binding.getVariable('currentBuild').description)
    }

    @Test
    void unregisteredParameterOfTheFirstBuildIsADryRun() {
        loadScript('vars/renovateRun.groovy').call(null)
        assertTrue(commands[0].environment.contains('RENOVATE_DRY_RUN=full'))
        assertEquals('Dry run', binding.getVariable('currentBuild').description)
    }

    @Test
    void configurationPermitsOnlyTheCommandsOfItsTasks() {
        loadScript('vars/renovateRun.groovy').call(true)
        Map config = new JsonSlurper().parseText(files['/home/jenkins/agent/renovate/config.json']) as Map
        Map plugins = config.packageRules.find { it.matchDatasources == ['jenkins-plugins'] }.postUpgradeTasks
        String changelog = config.postUpgradeTasks.commands[0]
        assertTrue(files.containsKey(changelog - 'sh '))
        assertEquals([changelog, 'bash plugins/lock.sh'], plugins.commands)
        assertEquals(config.postUpgradeTasks.dataFileTemplate, plugins.dataFileTemplate)
        assertEquals(plugins.commands.size(), config.allowedCommands.size())
        plugins.commands.each { String command ->
            assertTrue(config.allowedCommands.any { command ==~ it })
            assertFalse(config.allowedCommands.any { (command + '; id') ==~ it })
        }
    }
}
