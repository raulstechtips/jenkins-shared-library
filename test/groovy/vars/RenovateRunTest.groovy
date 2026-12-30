package vars

import com.lesfurets.jenkins.unit.BasePipelineTest
import groovy.json.JsonSlurper
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

import java.util.concurrent.TimeUnit

import static org.junit.jupiter.api.Assertions.*

class RenovateRunTest extends BasePipelineTest {
    @TempDir
    public File directory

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
        assertEquals([[container: 'renovate', credentials: true,
            environment: ['RENOVATE_CONFIG_FILE=/home/jenkins/agent/renovate/config.json', 'RENOVATE_DRY_RUN=full']]],
            commands.collect { it.subMap(['container', 'credentials', 'environment']) })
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

    // Runs the real script with a renovate stub that prints the secrets it receives.
    @Test
    void tokenReachesTheGitCallsOfPackageManagersAsARenovateSecret() {
        loadScript('vars/renovateRun.groovy').call(false)
        File renovate = new File(directory, 'renovate')
        renovate.text = '#!/bin/sh\nprintf %s "$RENOVATE_SECRETS"\n'
        assertTrue(renovate.setExecutable(true))
        File output = new File(directory, 'output')
        ProcessBuilder builder = new ProcessBuilder('/bin/sh', '-xec', commands[0].text as String)
        builder.environment().put('PATH', directory.path + ':' + System.getenv('PATH'))
        builder.environment().put('RENOVATE_TOKEN', 'test-token')
        builder.redirectError(new File(directory, 'trace'))
        builder.redirectOutput(output)
        Process process = builder.start()
        if (!process.waitFor(10, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            fail('renovate script timed out')
        }
        assertEquals(0, process.exitValue())
        assertEquals([GITHUB_TOKEN: 'test-token'], new JsonSlurper().parseText(output.text))
        assertFalse(new File(directory, 'trace').text.contains('test-token'))

        Map git = new JsonSlurper().parseText(files['/home/jenkins/agent/renovate/config.json']).customEnvVariables as Map
        int count = git.GIT_CONFIG_COUNT as int
        assertEquals(['https://github.com/', 'git@github.com:', 'ssh://git@github.com/'],
            (0..<count).collect { git["GIT_CONFIG_VALUE_${it}".toString()] })
        (0..<count).each {
            assertEquals('url.https://x-access-token:{{ secrets.GITHUB_TOKEN }}@github.com/.insteadOf',
                git["GIT_CONFIG_KEY_${it}".toString()])
        }
    }

    @Test
    void configurationPermitsOnlyTheChangelogScriptAndThePluginLock() {
        loadScript('vars/renovateRun.groovy').call(true)
        Map config = new JsonSlurper().parseText(files['/home/jenkins/agent/renovate/config.json']) as Map
        String changelog = config.postUpgradeTasks.commands[0]
        assertTrue(files.containsKey(changelog - 'sh '))
        List<String> commands = [changelog, 'bash plugins/lock.sh']
        assertEquals(commands.size(), config.allowedCommands.size())
        commands.each { String command ->
            assertTrue(config.allowedCommands.any { command ==~ it })
            assertFalse(config.allowedCommands.any { (command + '; id') ==~ it })
        }
    }
}
