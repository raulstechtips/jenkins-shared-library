package vars

import com.lesfurets.jenkins.unit.BasePipelineTest
import java.nio.file.Files
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

import static org.junit.jupiter.api.Assertions.*

class ReleasePipelineTest extends BasePipelineTest {
    private Script step
    private Map cfg
    private Map environment
    private Map<String, String> files
    private List<Map> commands
    private List<String> containers
    private List<Map> credentials
    private String remote
    private String tags
    private String existingTag
    private int pushStatus
    private boolean credentialScope
    private final String token = 'test-only-secret-sentinel'

    @Override
    @BeforeEach
    void setUp() throws Exception {
        super.setUp()
        cfg = [type: 'cluster', chartPresent: true, releaseVersion: '1.10.0', version: '1.10.0',
            releaseFiles: ['CHANGELOG.md', 'charts/Chart.yaml']]
        environment = [:]
        binding.setVariable('env', environment)
        files = [
            'charts/Chart.yaml': 'name: demo\nversion: 1.9.0\n',
            'gradle.properties': '# version=keep\nname=demo\nversion=1.9.0\nother.version=keep\n',
            'CHANGELOG.md': '# Changelog\n\n## [Unreleased]\n\n### Added\n\n- New feature\n\n' +
                '[Unreleased]: https://github.com/raulstechtips/demo/commits/main\n'
        ]
        commands = []
        containers = []
        credentials = []
        remote = 'https://github.com/raulstechtips/demo.git\n'
        tags = 'a\trefs/tags/1.2.0\nb\trefs/tags/1.9.0\nc\trefs/tags/1.9.0^{}\n' +
            'd\trefs/tags/1.9.9-rc1\ne\trefs/tags/v9.0.0\nf\trefs/tags/1.3.0\n' +
            'g\trefs/tags/1.9.10\nh\trefs/tags/1.9.9\n'
        existingTag = ''
        pushStatus = 0
        credentialScope = false
        helper.registerAllowedMethod('container', [String, Closure]) { String name, Closure body ->
            containers << name
            body()
        }
        helper.registerAllowedMethod('withEnv', [List, Closure]) { List values, Closure body ->
            Map saved = new LinkedHashMap(environment)
            values.each { String value ->
                int equals = value.indexOf('=')
                environment[value.substring(0, equals)] = value.substring(equals + 1)
            }
            try {
                body()
            } finally {
                environment.clear()
                environment.putAll(saved)
            }
        }
        helper.registerAllowedMethod('usernamePassword', [Map]) { Map args ->
            credentials << args
            args
        }
        helper.registerAllowedMethod('withCredentials', [List, Closure]) { List values, Closure body ->
            assertEquals('github-app', values[0].credentialsId)
            assertEquals('GH_TOKEN', values[0].passwordVariable)
            assertTrue(values[0].usernameVariable instanceof String)
            environment.GH_TOKEN = token
            credentialScope = true
            try {
                body()
            } finally {
                environment.remove('GH_TOKEN')
                credentialScope = false
            }
        }
        helper.registerAllowedMethod('fileExists', [String]) { String path -> files.containsKey(path) }
        helper.registerAllowedMethod('readFile', [String]) { String path ->
            assertTrue(files.containsKey(path), "unexpected file read: ${path}")
            files[path]
        }
        helper.registerAllowedMethod('readYaml', [Map]) { Map args ->
            assertEquals(files['charts/Chart.yaml'], args.text)
            [name: 'demo', version: args.text.readLines().find { it.startsWith('version: ') }?.substring(9)]
        }
        helper.registerAllowedMethod('writeFile', [Map]) { Map args ->
            assertTrue(args.file in ['CHANGELOG.md', 'gradle.properties'])
            assertFalse(credentialScope, 'file writes must not hold credentials')
            files[args.file] = args.text
        }
        helper.registerAllowedMethod('error', [String]) { String message ->
            throw new IllegalStateException(message)
        }
        helper.registerAllowedMethod('sh', [Map]) { Map args -> shell(args) }
        helper.registerAllowedMethod('sh', [String]) { String script -> shell([script: script]) }
        step = loadScript('vars/releasePipeline.groovy')
    }

    private Object shell(Map args) {
        String script = args.script.toString()
        commands << [script: script, environment: new LinkedHashMap(environment), credentials: credentialScope]
        assertFalse(script.contains(token), 'secret was interpolated into sh')
        if (script.contains('git ls-remote') || script.contains('git push')) {
            assertTrue(credentialScope)
            assertTrue(script.startsWith('set +x\n'))
            assertTrue(script.contains('$GH_TOKEN') || script.contains('${GH_TOKEN}'))
        } else {
            assertFalse(credentialScope, 'credentials must wrap only authenticated git calls')
        }
        if (script == 'git remote get-url origin') {
            return remote
        }
        if (script.contains('git ls-remote --tags origin refs/tags/') ||
                script.contains('git ls-remote --tags origin "refs/tags/$V"')) {
            assertEquals(true, args.returnStdout)
            return existingTag
        }
        if (script.contains('git ls-remote --tags origin')) {
            assertEquals(true, args.returnStdout)
            return tags
        }
        if (script == 'date -u +%Y-%m-%d') {
            return '2026-10-24\n'
        }
        if (script.contains('git push')) {
            if (args.returnStatus) {
                return pushStatus
            }
            if (pushStatus != 0) {
                throw new IllegalStateException("script returned exit code ${pushStatus}")
            }
        }
        return args.returnStdout ? '' : 0
    }

    @Test
    void rejectsMissingPatch() {
        cfg.releaseVersion = '1.0'
        assertPrepareFails('X.Y.Z')
    }

    @Test
    void rejectsVersionPrefix() {
        cfg.releaseVersion = 'v1.0.0'
        assertPrepareFails('X.Y.Z')
    }

    @Test
    void rejectsPrereleaseVersion() {
        cfg.releaseVersion = '1.0.0-rc1'
        assertPrepareFails('X.Y.Z')
    }

    @Test
    void rejectsVersionEqualToLatestReleaseTag() {
        cfg.releaseVersion = '1.9.10'
        assertPrepareFails('greater than the latest release 1.9.10')
    }

    @Test
    void rejectsVersionLowerThanLatestReleaseTagNumerically() {
        cfg.releaseVersion = '1.9.9'
        assertPrepareFails('greater than the latest release 1.9.10')
    }

    @Test
    void ignoresBuildVersionInVersionFile() {
        files['charts/Chart.yaml'] = 'name: demo\nversion: 1.10.0-main-0067101-7\n'
        step.prepare(cfg)
        assertEquals('1.10.0', cfg.version)
        assertFalse(commands.any { it.script.contains('git tag -a') })
    }

    @Test
    void firstReleaseIsComparedWithZero() {
        tags = ''
        cfg.releaseVersion = '0.0.0'
        assertPrepareFails('greater than the latest release 0.0.0')
    }

    @Test
    void firstReleaseAboveZeroSucceeds() {
        tags = ''
        cfg.releaseVersion = '0.1.0'
        step.prepare(cfg)
        assertTrue(files['CHANGELOG.md'].contains('/releases/tag/0.1.0'))
    }

    @Test
    void rejectsExistingTag() {
        existingTag = 'deadbeef\trefs/tags/1.10.0\n'
        assertPrepareFails('already exists')
    }

    @Test
    void bootstrapsMissingChangelogWithEmptyDatedRelease() {
        files.remove('CHANGELOG.md')
        step.prepare(cfg)
        String text = files['CHANGELOG.md']
        assertTrue(text.contains('## [Unreleased]\n\n### Added\n\n### Changed\n\n### Fixed\n'))
        assertTrue(text.contains('## [1.10.0] - 2026-10-24\n\n[Unreleased]:'))
        assertTrue(text.contains('/compare/1.9.10...1.10.0'))
        assertFalse(commands.any { it.script.contains('git commit') || it.script.contains('git tag -a') })
    }

    @Test
    void rejectsEmptyUnreleasedSection() {
        files['CHANGELOG.md'] = '# Changelog\n\n## [Unreleased]\n\n### Added\n\n'
        assertPrepareFails('Unreleased')
    }

    @Test
    void rejectsBulletsOnlyInPreviousRelease() {
        files['CHANGELOG.md'] = '# Changelog\n\n## [Unreleased]\n\n## [1.9.0]\n\n- Old\n'
        assertPrepareFails('Unreleased')
    }

    @Test
    void prepareRunsInToolsContainer() {
        step.prepare(cfg)
        assertEquals(['tools'], containers)
    }

    @Test
    void clusterWritesChartUsingVersionEnvironment() {
        step.prepare(cfg)
        def command = commands.find { it.script.contains('yq -i') }
        assertNotNull(command)
        assertEquals('yq -i \'.version = strenv(V)\' charts/Chart.yaml', command.script)
        assertEquals('1.10.0', command.environment.V)
        assertEquals('1.10.0', cfg.version)
    }

    @Test
    void javaReplacesOnlyVersionLinePreservingOtherProperties() {
        cfg.type = 'java'
        cfg.chartPresent = false
        step.prepare(cfg)
        assertEquals('# version=keep\nname=demo\nversion=1.10.0\nother.version=keep\n',
            files['gradle.properties'])
        assertFalse(commands.any { it.script.contains('yq') })
        assertEquals(['CHANGELOG.md', 'gradle.properties'], cfg.releaseFiles)
    }

    @Test
    void nodeWritesPackageVersionUsingVersionEnvironment() {
        cfg.type = 'node'
        cfg.chartPresent = false
        files['package.json'] = '{"name": "demo"}\n'
        step.prepare(cfg)
        def command = commands.find { it.script.contains('yq -i') }
        assertNotNull(command)
        assertEquals('yq -i \'.version = strenv(V)\' package.json', command.script)
        assertEquals('1.10.0', command.environment.V)
        assertEquals(['CHANGELOG.md', 'package.json'], cfg.releaseFiles)
    }

    @Test
    void nodeWithoutRootPackageJsonReleasesOnlyChangelog() {
        cfg.type = 'node'
        cfg.chartPresent = false
        step.prepare(cfg)
        assertFalse(commands.any { it.script.contains('yq') })
        assertEquals(['CHANGELOG.md'], cfg.releaseFiles)
    }

    @Test
    void chartlessClusterReleasePreparesAndPublishesOnlyChangelog() {
        cfg.chartPresent = false
        files.remove('charts/Chart.yaml')
        step.prepare(cfg)
        assertEquals(['CHANGELOG.md'], cfg.releaseFiles)
        assertFalse(commands.any { it.script.contains('yq') })
        step.publish(cfg)
        assertTrue(commands.any { it.script == "git add -- 'CHANGELOG.md'" })
    }

    @Test
    void javaWithChartPreparesBothVersionsAndCleanImageTag() {
        cfg.type = 'java'
        cfg.chartPresent = true
        cfg['helm-image-tag-path'] = '.image.tag'
        step.prepare(cfg)
        assertTrue(files['gradle.properties'].contains('version=1.10.0\n'))
        assertTrue(commands.any { it.script.contains('charts/Chart.yaml') && it.environment.V == '1.10.0' })
        Map imageWrite = commands.find { it.script.contains('charts/values.yaml') }
        assertEquals('1.10.0', imageWrite.environment.V)
        assertEquals('.image.tag = strenv(V)', imageWrite.environment.YQ_EXPRESSION)
        assertEquals(['CHANGELOG.md', 'charts/Chart.yaml', 'gradle.properties', 'charts/values.yaml'],
            cfg.releaseFiles)
        step.publish(cfg)
        assertTrue(commands.any {
            it.script == "git add -- 'CHANGELOG.md' 'charts/Chart.yaml' 'gradle.properties' 'charts/values.yaml'"
        })
    }

    @Test
    void chartWithoutOwnImageDoesNotChangeUpstreamImageVersions() {
        step.prepare(cfg)
        assertFalse(commands.any { it.script.contains('charts/values.yaml') })
        assertEquals(['CHANGELOG.md', 'charts/Chart.yaml'], cfg.releaseFiles)
    }

    @Test
    void missingChangelogOnFirstReleaseHasTagLinkAndNoInventedEntries() {
        files.remove('CHANGELOG.md')
        tags = ''
        step.prepare(cfg)
        String text = files['CHANGELOG.md']
        assertTrue(text.contains('/releases/tag/1.10.0'))
        assertFalse(text.readLines().any { it.startsWith('- ') })
        assertFalse(text.substring(text.indexOf('## [1.10.0]')).contains('### '))
    }

    @Test
    void changelogUsesUtcDateAndHighestNumericReleaseTag() {
        step.prepare(cfg)
        assertTrue(commands.any { it.script == 'date -u +%Y-%m-%d' })
        assertTrue(files['CHANGELOG.md'].contains('## [1.10.0] - 2026-10-24'))
        assertTrue(files['CHANGELOG.md'].contains('/compare/1.9.10...1.10.0'))
        assertTrue(files['CHANGELOG.md'].contains('/compare/1.10.0...HEAD'))
    }

    @Test
    void releaseNotesGoUnderTheReleaseHeading() {
        cfg.releaseNotes = 'Highlights of 1.10.0.'
        step.prepare(cfg)
        assertTrue(files['CHANGELOG.md'].contains('## [1.10.0] - 2026-10-24\n\nHighlights of 1.10.0.\n\n### Added'))
    }

    @Test
    void firstReleaseUsesTagLink() {
        tags = 'a\trefs/tags/v1.0.0\nb\trefs/tags/1.0.0-rc1\n'
        step.prepare(cfg)
        assertTrue(files['CHANGELOG.md'].contains('/releases/tag/1.10.0'))
    }

    @Test
    void publishCreatesLocalCommitAndAnnotatedTagWithBotIdentity() {
        step.prepare(cfg)
        step.publish(cfg)
        String all = commands*.script.join('\n')
        assertTrue(all.contains("git add -- 'CHANGELOG.md' 'charts/Chart.yaml'"))
        assertTrue(all.contains("git -c user.name='raulstechtips-jenkins[bot]' " +
            "-c user.email='raulstechtips-jenkins[bot]@users.noreply.github.com' commit -m \"release: \$V\""))
        assertTrue(all.contains('git tag -a "$V" -m "$V"'))
        def tagCommand = commands.find { it.script.contains('git tag -a') }
        assertEquals('raulstechtips-jenkins[bot]', tagCommand.environment.GIT_COMMITTER_NAME)
        assertEquals('raulstechtips-jenkins[bot]@users.noreply.github.com', tagCommand.environment.GIT_COMMITTER_EMAIL)
    }

    @Test
    void prepareNeverCommitsTagsOrPushes() {
        step.prepare(cfg)
        assertFalse(commands.any { it.script.contains('git push') || it.script.contains('git tag -a') ||
            it.script.contains('git add') || it.script.contains(' commit -m ') })
    }

    @Test
    void tagLookupAuthenticatesOriginWithEnvironmentOnlyToken() {
        step.prepare(cfg)
        assertEquals(2, commands.count { it.script.contains('git ls-remote --tags origin') })
        assertTrue(commands.any { it.script.contains('refs/tags/$V') && it.environment.V == '1.10.0' })
        assertEquals(1, credentials.size())
    }

    @Test
    void publishPushesCommitAndTagAtomicallyFromHttpsOrigin() {
        step.publish(cfg)
        assertAtomicPush('raulstechtips/demo')
    }

    @Test
    void publishHandlesScpStyleSshOrigin() {
        remote = 'git@github.com:raulstechtips/other.git\n'
        step.publish(cfg)
        assertAtomicPush('raulstechtips/other')
    }

    @Test
    void publishHandlesSshProtocolOrigin() {
        remote = 'ssh://git@github.com/raulstechtips/other.git\n'
        step.publish(cfg)
        assertAtomicPush('raulstechtips/other')
    }

    @Test
    void publishKeepsHostilePushOperandsAsArguments() {
        remote = 'https://github.com/raulstechtips/demo.git\n'
        cfg.releaseVersion = '1.10.0;touch version-pwned'
        step.publish(cfg)

        Map push = commands.find { it.script.contains('git push') }
        String script = push.script
        File dir = Files.createTempDirectory('release-push-test').toFile()
        try {
            File bin = new File(dir, 'bin')
            assertTrue(bin.mkdir())
            File argvFile = new File(dir, 'argv')
            File git = new File(bin, 'git')
            git.text = '#!/bin/sh\nprintf "%s\\0" "$@" > "$ARGV_FILE"\n'
            assertTrue(git.setExecutable(true))
            ProcessBuilder builder = new ProcessBuilder('/bin/sh', '-c', script)
                .directory(dir).redirectErrorStream(true)
            builder.environment().putAll(push.environment)
            builder.environment().REPO_SLUG = 'a/b;touch x'
            builder.environment().V = '1.10.0;touch version-pwned'
            builder.environment().PATH = bin.path
            builder.environment().ARGV_FILE = argvFile.path
            Process process = builder.start()
            assertTrue(process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals(0, process.exitValue())
            assertEquals([
                'push', '--atomic',
                'https://x-access-token:' + token + '@github.com/a/b;touch x.git',
                'HEAD:refs/heads/main',
                'refs/tags/1.10.0;touch version-pwned',
                ''
            ], new String(argvFile.bytes, 'UTF-8').split('\u0000', -1).toList())
            assertFalse(new File(dir, 'x.git').exists())
            assertFalse(new File(dir, 'version-pwned').exists())
        } finally {
            dir.deleteDir()
        }
    }

    @Test
    void mainMovedMakesPublishFailOnNonzeroPush() {
        pushStatus = 1
        assertThrows(IllegalStateException) { step.publish(cfg) }
        assertEquals(1, commands.count { it.script.contains('git push') })
    }

    @Test
    void noSecretAppearsInRegisteredShScriptStrings() {
        step.prepare(cfg)
        step.publish(cfg)
        def calls = helper.callStack.findAll { it.methodName == 'sh' }
        assertFalse(calls.isEmpty())
        calls.each { call ->
            Object script = call.args[0] instanceof Map ? call.args[0].script : call.args[0]
            assertTrue(script instanceof String, 'sh must receive a plain String, not a GString')
            assertFalse(script.contains(token))
            if (script.contains('git push') || script.contains('git ls-remote')) {
                assertTrue(script.contains('$GH_TOKEN') || script.contains('${GH_TOKEN}'))
            }
        }
        assertFalse(environment.containsKey('GH_TOKEN'))
    }

    private void assertPrepareFails(String message) {
        def failure = assertThrows(IllegalStateException) { step.prepare(cfg) }
        assertTrue(failure.message.contains(message), failure.message)
        assertFalse(commands.any { it.script.contains('git add') || it.script.contains('git tag -a') ||
            it.script.contains('git push') || it.script.contains('yq -i') })
        assertTrue(files['CHANGELOG.md'] == null || !files['CHANGELOG.md'].contains('## [1.10.0]'))
    }

    private void assertAtomicPush(String slug) {
        def pushes = commands.findAll { it.script.contains('git push') }
        assertEquals(1, pushes.size())
        String script = pushes[0].script
        assertTrue(script.contains('git push --atomic "https://x-access-token:${GH_TOKEN}@github.com/${REPO_SLUG}.git" "HEAD:refs/heads/main" "refs/tags/${V}"'))
        assertEquals(slug, pushes[0].environment.REPO_SLUG)
        assertEquals('1.10.0', pushes[0].environment.V)
        assertEquals(1, credentials.size())
    }
}
