package vars

import com.lesfurets.jenkins.unit.BasePipelineTest
import com.sun.net.httpserver.HttpServer
import groovy.json.JsonOutput
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach

import java.nio.file.Files
import java.util.concurrent.TimeUnit

import static org.junit.jupiter.api.Assertions.*

/** Real shell and curl, with only Jenkins steps and the remote server replaced. */
abstract class SecObserveGateTestSupport extends BasePipelineTest {
    protected File workspace
    protected HttpServer server
    protected Map cfg
    protected Map environment
    protected List<Map> requests
    protected List<Map> replies
    protected List<Map> catches
    protected List<Map> credentials
    protected List<Map> checks
    protected List<String> commands
    protected String currentContainer
    protected boolean bound
    protected int shellFailure
    protected String lastError

    @Override
    @BeforeEach
    void setUp() throws Exception {
        super.setUp()
        workspace = Files.createTempDirectory('secobserve-gate').toFile()
        requests = Collections.synchronizedList([])
        replies = Collections.synchronizedList([])
        catches = []
        credentials = []
        checks = []
        commands = []
        bound = false
        shellFailure = 0
        lastError = null
        environment = [BRANCH_NAME: 'feature/api', CHANGE_ID: null]
        binding.setVariable('env', environment)
        server = HttpServer.create(new InetSocketAddress('127.0.0.1', 0), 0)
        server.createContext('/') { exchange ->
            Map request = [method: exchange.requestMethod, uri: exchange.requestURI,
                header: exchange.requestHeaders.getFirst('Authorization'),
                body: exchange.requestBody.getText('UTF-8')]
            requests.add(request)
            Map reply = replies.isEmpty() ? [status: 500, raw: '{"detail":"unexpected request"}'] : replies.remove(0)
            byte[] bytes = (reply.containsKey('raw') ? reply.raw : JsonOutput.toJson(reply.body)).getBytes('UTF-8')
            exchange.responseHeaders.set('Content-Type', 'application/json')
            exchange.sendResponseHeaders(reply.status as int, bytes.length)
            exchange.responseBody.withCloseable { it.write(bytes) }
            exchange.close()
        }
        server.start()
        cfg = ['secobserve-url': 'http://127.0.0.1:' + server.address.port,
            'secobserve-credentials-id': 'test-secobserve', 'project-name': 'repo',
            'project-description': 'Repository', securityReports: [[path: 'scan.json', service: 'trivy-config']]]
        new File(workspace, 'scan.json').text = '{"Results":[]}'
        helper.registerAllowedMethod('container', [String, Closure]) { String name, Closure body ->
            currentContainer = name
            try { body.call() } finally { currentContainer = null }
        }
        helper.registerAllowedMethod('string', [Map]) { Map args -> args }
        helper.registerAllowedMethod('publishChecks', [Map]) { Map args -> checks.add(args) }
        helper.registerAllowedMethod('withCredentials', [List, Closure]) { List args, Closure body ->
            credentials.addAll(args)
            bound = true
            try { body.call() } finally { bound = false }
        }
        helper.registerAllowedMethod('fileExists', [String]) { String path -> new File(workspace, path).exists() }
        helper.registerAllowedMethod('sh', [Map]) { Map args ->
            assertEquals('tools', currentContainer)
            commands.add(args.script)
            if (args.script.contains('curl ')) {
                assertTrue(bound)
                assertFalse(args.script.contains('local-test-token'))
                if (shellFailure) {
                    throw new IllegalStateException('shell exit ' + shellFailure)
                }
            }
            ProcessBuilder builder = new ProcessBuilder('sh', '-ec', args.script).directory(workspace)
            if (bound) {
                builder.environment().put('SECOBSERVE_TOKEN', 'local-test-token')
            }
            Process process = builder.start()
            String output = process.inputStream.getText('UTF-8')
            String errors = process.errorStream.getText('UTF-8')
            assertTrue(process.waitFor(10, TimeUnit.SECONDS))
            assertFalse(errors.contains('local-test-token'))
            if (process.exitValue() != 0) {
                throw new IllegalStateException('shell exit ' + process.exitValue())
            }
            return args.returnStdout ? output : null
        }
        helper.registerAllowedMethod('error', [String]) { String message ->
            lastError = message
            throw new IllegalStateException(message)
        }
        helper.registerAllowedMethod('catchError', [Map, Closure]) { Map args, Closure body ->
            catches.add(args)
            try {
                body.call()
                fail('catchError must contain the deliberate error')
            } catch (IllegalStateException expected) {
                assertEquals(lastError, expected.message)
                assertTrue(expected.message.startsWith('SecObserve security gate failed'))
            }
        }
    }

    @AfterEach
    void stopServer() {
        server?.stop(0)
        workspace?.deleteDir()
    }

    protected void reply(Object body, int status = 200) {
        replies.add([status: status, body: body])
    }

    protected void raw(String body, int status = 200) {
        replies.add([status: status, raw: body])
    }

    protected Map page(List results, String next = null) {
        return [count: results.size(), next: next, results: results]
    }

    protected void product() {
        reply(page([[id: 7, name: 'repo', security_gate_active: true]]))
    }

    protected void imported() {
        reply([observations_new: 0, observations_updated: 0, observations_resolved: 0])
    }

    protected void gate(Object passed, String name = 'branch:feature/api') {
        reply(page([[id: 12, product: 7, name: name, security_gate_passed: passed]]))
    }

    protected void runGate() {
        loadScript('vars/secobserveGate.groovy').call(cfg)
        assertFalse(bound)
    }
}
