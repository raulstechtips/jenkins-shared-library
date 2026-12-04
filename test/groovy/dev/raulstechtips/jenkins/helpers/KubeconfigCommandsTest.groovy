package dev.raulstechtips.jenkins.helpers

import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import org.junit.jupiter.api.Assumptions
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import static org.junit.jupiter.api.Assertions.*

class KubeconfigCommandsTest {

    private static final Map SETTINGS = [
        infisicalApiUrl: 'https://infisical.example.com/api',
        infisicalProjectId: 'project-1',
        infisicalCredentialsId: 'jenkins-infisical',
        environment: 'dev',
        secretPath: '/admin/kubernetes',
        secretName: 'KUBECONFIG_ADMIN'
    ]
    private static final String KUBECONFIG = 'apiVersion: v1\nkind: Config\n'

    @BeforeEach
    void requireJq() {
        boolean found = System.getenv('PATH').split(File.pathSeparator).any { new File(it, 'jq').canExecute() }
        Assumptions.assumeTrue(found, 'jq is not installed')
    }

    /** Runs the fetch script with curl and mktemp stubs; curl records its arguments and stdin. */
    private Map fetch(String secretResponse) {
        File dir = Files.createTempDirectory('kubeconfig-commands').toFile()
        String stubs = 'mktemp() { command mktemp "$TESTDIR/kubeconfig.XXXXXX"; }\n' +
            'curl() {\n' +
            '  printf \'%s\\n\' "$*" >>"$TESTDIR/argv"\n' +
            '  cat >>"$TESTDIR/stdin"\n' +
            '  case "$*" in\n' +
            '    *universal-auth/login*) printf \'{"accessToken":"token-123"}\' ;;\n' +
            '    *) printf \'%s\' "$SECRET_RESPONSE" ;;\n' +
            '  esac\n' +
            '}\n'
        ProcessBuilder builder = new ProcessBuilder('/bin/sh', '-c', stubs + new KubeconfigCommands(SETTINGS).fetch())
        builder.environment().putAll([TESTDIR: dir.path, SECRET_RESPONSE: secretResponse,
            INFISICAL_CLIENT_ID: 'client-1', INFISICAL_CLIENT_SECRET: 'secret-1'])
        Process process = builder.start()
        String stdout = process.inputStream.text
        String stderr = process.errorStream.text
        return [exit: process.waitFor(), stdout: stdout.trim(), stderr: stderr, dir: dir]
    }

    @Test
    void writesTheKubeconfigToAPrivateFileAndPrintsOnlyItsPath() {
        Map r = fetch(groovy.json.JsonOutput.toJson([secret: [secretValue: KUBECONFIG]]))
        try {
            assertEquals(0, r.exit, r.stderr)
            File file = new File(r.stdout as String)
            assertEquals(r.dir, file.parentFile)
            assertEquals(KUBECONFIG, file.text)
            assertEquals('rw-------', PosixFilePermissions.toString(Files.getPosixFilePermissions(file.toPath())))
            String argv = new File(r.dir as File, 'argv').text
            assertTrue(argv.contains('workspaceId=project-1'))
            assertTrue(argv.contains('environment=dev'))
            assertTrue(argv.contains('secretPath=/admin/kubernetes'))
            assertTrue(argv.contains('https://infisical.example.com/api/v3/secrets/raw/KUBECONFIG_ADMIN'))
            assertFalse(argv.contains('secret-1'))
            assertFalse(argv.contains('token-123'))
            assertTrue(new File(r.dir as File, 'stdin').text.contains('Authorization: Bearer token-123'))
        } finally {
            (r.dir as File).deleteDir()
        }
    }

    @Test
    void failsAndLeavesNoFileWhenTheSecretIsMissing() {
        Map r = fetch('{"statusCode":404}')
        try {
            assertNotEquals(0, r.exit)
            assertTrue((r.stderr as String).contains('Could not read KUBECONFIG_ADMIN from Infisical dev:/admin/kubernetes.'))
            assertEquals([], (r.dir as File).list().findAll { it.startsWith('kubeconfig.') })
        } finally {
            (r.dir as File).deleteDir()
        }
    }

    @Test
    void missingSettingFailsAtConstruction() {
        Map settings = SETTINGS + [secretName: '']
        assertThrows(IllegalArgumentException) { new KubeconfigCommands(settings) }
    }
}
