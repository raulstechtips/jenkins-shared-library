package vars

import com.lesfurets.jenkins.unit.BasePipelineTest
import groovy.json.JsonOutput
import groovy.json.JsonSlurperClassic
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

import static org.junit.jupiter.api.Assertions.*

class SonarqubeProjectKeyTest extends BasePipelineTest {
    private static final String SCAN = 'jenkins-sonarqube'
    private static final String PROVISION = 'jenkins-sonarqube-provision'
    private static final String SEARCH = 'components/search?qualifiers=TRK&ps=100&p=1'
    private static final String GLOBAL = 'projects/search?qualifiers=TRK&ps=100&p=1'
    private static final String SETTINGS = 'v2/dop-translation/dop-settings'
    private static final String IMPORT = 'v2/dop-translation/bound-projects'
    private static final String API = 'https://api.github.com'
    private static final String DIRECT = 'v2/dop-translation/project-bindings?repositoryUrl=https%3A%2F%2Fgithub.com%2FTeam%2FWidget'
    private Map job = [BRANCH_NAME: 'main']
    private Map cfg = [gitUrl: 'https://github.com/Team/Widget.git', buildKind: 'main',
        'sonar-host-url': 'https://wrong.invalid', 'sonar-credentials-id': 'wrong', 'project-name': 'wrong']
    private Map replies = [:]
    private List credentials = []
    private List writes = []
    private String active
    private Script resolver

    @Override
    @BeforeEach
    void setUp() throws Exception {
        super.setUp()
        binding.setVariable('env', job)
        helper.registerAllowedMethod('error', [String]) { String msg -> throw new IllegalStateException(msg) }
        helper.registerAllowedMethod('container', [String, Closure]) { String name, Closure body ->
            assertEquals('tools', name)
            body.call()
        }
        helper.registerAllowedMethod('string', [Map]) { Map args -> args }
        helper.registerAllowedMethod('withCredentials', [List, Closure]) { List bindings, Closure body ->
            assertNull(active)
            assertEquals(['SONAR_API_TOKEN'], bindings*.variable)
            active = bindings.first().credentialsId
            credentials << active
            try {
                return body.call()
            } finally {
                active = null
            }
        }
        helper.registerAllowedMethod('sh', [Map]) { Map step -> exchange(step.script) }
        resolver = loadScript('vars/sonarqubeProjectKey.groovy')
    }

    // Run the real quoting and header pipeline with only shell builtins. No network, Git or credentials.
    private String exchange(String script) {
        ProcessBuilder shell = new ProcessBuilder('/bin/sh', '-c', '''
            curl() {
                IFS= read -r header
                test "$header" = "Authorization: Bearer fixture" || exit 31
                printf '%s\\n' "$@"
            }
        ''' + script)
        shell.environment().clear()
        shell.environment().putAll([PATH: '/nonexistent', SONAR_API_TOKEN: 'fixture'])
        Process process = shell.redirectErrorStream(true).start()
        List args = process.inputStream.readLines()
        assertEquals(0, process.waitFor(), args.toString())
        assertEquals('--disable', args.first())
        assertFalse(args.any { it.contains('fixture') || it in ['-L', '--location', '--insecure'] })
        assertEquals('@-', args[args.indexOf('--header') + 1])
        String base = 'https://sonar.prod.raulstechtips.dev/api/'
        String url = args[args.indexOf('--url') + 1]
        assertTrue(url.startsWith(base))
        String path = url.substring(base.length())
        assertEquals(path in [GLOBAL, SETTINGS, IMPORT] ? PROVISION : SCAN, active, path)
        if (args.contains('--data-raw')) {
            assertEquals(IMPORT, path)
            assertTrue(args.contains('Content-Type: application/json'))
            writes << new JsonSlurperClassic().parseText(args[args.indexOf('--data-raw') + 1])
        }
        assertTrue(replies[path] as boolean, "Unexpected API call: ${path}")
        return replies[path].remove(0)
    }

    private void reply(String path, Object body, int status = 200) {
        replies.computeIfAbsent(path) { [] }.add((body instanceof String ? body : JsonOutput.toJson(body)) + '\n' + status)
    }

    private static Map page(List keys, int total = keys.size(), int index = 1) {
        [paging: [pageIndex: index, pageSize: 100, total: total],
            components: keys.collect { [qualifier: 'TRK', key: it] }]
    }

    private static String bindingPath(String key) {
        'alm_settings/get_binding?project=' + key.replace(':', '%3A')
    }

    private static Map github(String slug) {
        [key: 'github-app', alm: 'github', repository: slug, url: API, repositoryUrl: 'https://github.com/' + slug]
    }

    private static Map bindings(List rows) {
        [page: [pageIndex: 1, total: rows.size()], projectBindings: rows]
    }

    @Test
    void usesOneLookupForExistingPrAndMain() {
        for (String branch in ['PR-7', 'main']) {
            job.BRANCH_NAME = branch
            job.CHANGE_ID = branch == 'main' ? null : '7'
            reply(DIRECT, bindings([[repository: 'team/widget', projectKey: 'legacy:key']]))
            assertEquals('legacy:key', resolver.call(cfg))
            assertTrue(replies[DIRECT].isEmpty())
        }
        assertEquals([SCAN, SCAN], credentials)
    }

    @Test
    void failsClosedOnAmbiguousInvalidOrFailedDirectLookup() {
        Map row = [repository: 'Team/Widget', projectKey: 'legacy']
        [[bindings([row, row]), 200], [bindings([row + [repository: 'Other/Widget']]), 200],
            [bindings([row + [projectKey: '123']]), 200], [bindings([]) + [page: [pageIndex: 1, total: 1]], 200],
            [[:], 403], [[:], 404], [[:], 500]].each { body, status ->
            reply(DIRECT, body, status)
            assertThrows(RuntimeException) { resolver.call(cfg) }
        }
        assertFalse(credentials.contains(PROVISION))
    }

    @Test
    void findsExactBindingAcrossPagesAndIgnoresOtherOwnersAndUnboundProjects() {
        reply(DIRECT, bindings([]))
        cfg.gitUrl = 'git@github.com:Team/Widget.git'
        List keys = (1..100).collect { 'other' + it }
        reply(SEARCH, page(keys, 101))
        reply(SEARCH.replace('p=1', 'p=2'), page(['custom:key'], 101, 2))
        reply(bindingPath('other1'), [errors: [[msg: "Project 'other1' is not bound to any DevOps Platform"]]], 404)
        reply(bindingPath('other2'), github('team/widget-api'))
        reply(bindingPath('other3'), [key: 'gitlab', alm: 'gitlab', repository: 'team/widget'])
        keys.drop(3).each { reply(bindingPath(it), github(it + '/Widget')) }
        reply(bindingPath('custom:key'), github('team/WIDGET'))

        assertEquals('custom:key', resolver.call(cfg))
        assertEquals([SCAN, SCAN], credentials)
    }

    @Test
    void reusesExistingProjectOnMainWithoutProvisioning() {
        cfg.gitUrl = 'ssh://git@github.com/Team/Widget'
        reply(DIRECT, bindings([]))
        reply(SEARCH, page(['legacy']))
        reply(bindingPath('legacy'), github('Team/Widget'))

        assertEquals('legacy', resolver.call(cfg))
        assertEquals([SCAN, SCAN], credentials)
    }

    @Test
    void secondMatchOrLateErrorInvalidatesEarlierMatch() {
        [[github('team/widget'), 200], [[errors: [[msg: 'Not found']]], 404], [[:], 403],
            [[:], 500], ['{', 200], [github('team/widget') + [url: 'https://enterprise.invalid'], 200],
            [github('team/widget') + [repositoryUrl: 'https://github.com/wrong/widget'], 200],
            [[alm: 'github', key: 'gh'], 200]].each { body, status ->
            reply(DIRECT, bindings([]))
            reply(SEARCH, page(['first', 'second']))
            reply(bindingPath('first'), github('team/widget'))
            reply(bindingPath('second'), body, status)
            assertThrows(RuntimeException) { resolver.call(cfg) }
        }
        assertFalse(credentials.contains(PROVISION))
    }

    @Test
    void rejectsInvalidCheckoutAndForkBeforeCredentials() {
        [null, 'https://github.com.invalid/a/b', 'https://github.com@invalid/a/b',
            'git@github.com:org/../repo', 'https://github.com/a/b?query', 'https://github.com/a/.git',
            'https://github.com/a/b\n', 'https://github.com/a/..'].each { url ->
            assertThrows(IllegalArgumentException) { resolver.call(cfg + [gitUrl: url]) }
        }
        job.CHANGE_FORK = 'fork'
        assertThrows(IllegalStateException) { resolver.call(cfg) }
        assertTrue(credentials.isEmpty())
    }

    @Test
    void missingVisibleBindingNeverAuthorizesImportOutsideTrustedMain() {
        [[CHANGE_ID: '12'], [CHANGE_TARGET: 'main'], [CHANGE_BRANCH: 'branch'], [BRANCH_NAME: 'feature'],
            [TAG_NAME: 'main'], [BRANCH_NAME: null], [buildKind: 'release'], [buildKind: null]].each { metadata ->
            job.clear()
            job.putAll([BRANCH_NAME: 'main'] + metadata)
            reply(DIRECT, bindings([]))
            def failure = assertThrows(IllegalStateException) { resolver.call(cfg + metadata) }
            assertTrue(failure.message.contains('no visible binding'))
        }
        assertFalse(credentials.contains(PROVISION))
    }

    @Test
    void rejectsIncompleteDuplicateOrUnsafeInventoryBeforeProvisioning() {
        [page(['a'], 2), page(['a', 'a']), page(['a'], 1, 2), page(['${bad}']), page(['123']),
            page([]) + [errors: []], page([]) + [paging: null]].each { result ->
            reply(DIRECT, bindings([]))
            reply(SEARCH, result)
            assertThrows(RuntimeException) { resolver.call(cfg) }
        }
        assertFalse(credentials.contains(PROVISION))
    }

    @Test
    void rejectsHiddenOrChangedProjectsEvenWhenTotalsMatch() {
        [[page(['hidden']), 200], [page(['known', 'hidden']), 200], [page(['known'], 2), 200],
            [[:], 403]].each { body, status ->
            reply(DIRECT, bindings([]))
            reply(SEARCH, page(['known']))
            reply(bindingPath('known'), github('different/Widget'))
            reply(GLOBAL, body, status)
            assertThrows(IllegalStateException) { resolver.call(cfg) }
        }
        assertTrue(writes.isEmpty())
    }

    @Test
    void rejectsAmbiguousIncompleteOrEnterpriseSettingsBeforeWriting() {
        Map setting = [type: 'github', id: 'gh', url: API]
        [[setting, setting + [id: 'gh2']], [setting + [url: 'https://wrong.invalid']], [setting]].each { settings ->
            reply(DIRECT, bindings([]))
            reply(SEARCH, page([]))
            reply(GLOBAL, page([]))
            int total = settings == [setting] ? 2 : settings.size()
            reply(SETTINGS, [page: [pageIndex: 1, pageSize: total, total: total], dopSettings: settings])
            assertThrows(IllegalArgumentException) { resolver.call(cfg) }
        }
        assertTrue(writes.isEmpty())
    }

    private void importReplies(int status) {
        reply(DIRECT, bindings([]))
        reply(SEARCH, page([]))
        reply(GLOBAL, page([]))
        reply(SETTINGS, [page: [pageIndex: 1, pageSize: 1, total: 1],
            dopSettings: [[type: 'github', id: 'setting-id', url: API]]])
        reply(IMPORT, [bindingId: 'bound', projectId: 'project-id'], status)
    }

    @Test
    void importsOnMainOnlyAfterInventoryAgreementAndVerifiesWithScannerIdentity() {
        importReplies(201)
        reply(SEARCH, page(['github:team:widget']))
        reply(bindingPath('github:team:widget'), github('Team/Widget'))

        assertEquals('github:team:widget', resolver.call(cfg))
        assertEquals([[projectKey: 'github:team:widget', projectName: 'Team/Widget',
            devOpsPlatformSettingId: 'setting-id', repositoryIdentifier: 'Team/Widget', monorepo: false]], writes)
        assertEquals([SCAN, SCAN, PROVISION, SCAN], credentials)
    }

    @Test
    void importConflictAndUnverifiedCreationFailWithoutRetry() {
        importReplies(409)
        assertThrows(IllegalStateException) { resolver.call(cfg) }
        importReplies(201)
        reply(SEARCH, page(['github:team:widget']))
        reply(bindingPath('github:team:widget'), github('different/widget'))
        assertThrows(IllegalStateException) { resolver.call(cfg) }
        assertEquals(2, writes.size())
    }
}
