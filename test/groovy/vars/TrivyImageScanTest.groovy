package vars

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Tag
import java.util.concurrent.TimeUnit
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import static org.junit.jupiter.api.Assertions.*

class TrivyImageScanTest extends TrivyTestSupport {
    @Test
    @Tag('release-integration')
    void discoversCnpgPostgresWithContainerImagesUsingRealYq() {
        String fixture = 'test/resources/fixtures/scan/trivy-vars/cnpg.yaml'
        files['.pipeline/render/*.yaml'] = [fixture]
        helper.registerAllowedMethod('sh', [Map]) { Map args ->
            Process process = new ProcessBuilder('/bin/sh', '-c', args.script.toString()).start()
            assertTrue(process.waitFor(10, TimeUnit.SECONDS), 'image discovery did not exit')
            assertEquals(0, process.exitValue(), process.errorStream.getText('UTF-8'))
            process.inputStream.getText('UTF-8')
        }
        def scanner = loadScript('vars/trivyImageScan.groovy')

        cfg.upstreamImages = scanner.upstreamImages(cfg)
        scanner.call(cfg, null)

        assertEquals(['alpine/k8s:1.37.3', 'ghcr.io/cloudnative-pg/postgresql:17.4'],
            cfg.upstreamImages)
        assertScanCommands('image', 2)
        assertEquals(['alpine/k8s:1.37.3', 'ghcr.io/cloudnative-pg/postgresql:17.4'],
            scans('image').collect { shellArguments(it.script).last() })
    }

    String builtRef(String prefix = 'ghcr.io/raulstechtips') {
        prefix + '/demo:1.2.3@sha256:' + ('a' * 64)
    }

    @Test
    void retainsInternalDependenciesAndUsesMatchingRegistryCredentials() {
        files['.pipeline/render/*.yaml'] = ['.pipeline/render/default.yaml']

        loadScript('vars/trivyImageScan.groovy').call(cfg, null)

        assertScanCommands('image', 4)
        assertEquals(['ghcr-push', 'harbor-push'], logins)
        assertEquals([false, false, true, true], scans('image')*.credentials)
        assertEquals(4, cfg.securityReports.size())
        assertEquals(['quay.io/example/service', 'docker.io/library/alpine',
            'ghcr.io/raulstechtips/demo', 'harbor.prod.raulstechtips.dev/raulstechtips/demo'],
            cfg.securityReports*.docker_image_name_tag)
        assertTrue(scans('image').every { it.script.contains('--scanners vuln') })
        assertTrue(cfg.securityReports.every { it.path.endsWith('.cyclonedx.json') })
    }

    @Test
    void discoveryCachesAllDistinctReferencesWithoutScanning() {
        files['.pipeline/render/*.yaml'] = ['.pipeline/render/default.yaml']
        def scanner = loadScript('vars/trivyImageScan.groovy')

        cfg.upstreamImages = scanner.upstreamImages(cfg)
        assertEquals(['quay.io/example/service:stable', 'docker.io/library/alpine:stable',
            'ghcr.io/raulstechtips/demo:next', 'harbor.prod.raulstechtips.dev/raulstechtips/demo:next'],
            cfg.upstreamImages)
        assertTrue(scans('image').empty)
        scanner.call(cfg, builtRef())

        assertEquals(1, searches.size())
        assertEquals(1, shells.count { it.script.startsWith('yq eval-all') })
        assertScanCommands('image', 5)
    }

    @Test
    void skipsExactReferencesDigestsAndKnownPublishedBuildAliasesOnly() {
        cfg['publish-targets'] = ['ghcr', 'harbor']
        String digest = 'sha256:' + ('a' * 64)
        cfg.upstreamImages = [builtRef(), 'ghcr.io/raulstechtips/demo:1.2.3',
            'harbor.prod.raulstechtips.dev/raulstechtips/demo:1.2.3',
            'mirror.example/demo@' + digest, 'ghcr.io/raulstechtips/demo:old-default',
            'ghcr.io/raulstechtips/database:1', 'ghcr.io/raulstechtips/database:1']

        loadScript('vars/trivyImageScan.groovy').call(cfg, builtRef())

        assertScanCommands('image', 3)
        assertTrue(scans('image')[1].script.endsWith("'ghcr.io/raulstechtips/demo:old-default'"))
        assertTrue(scans('image')[2].script.endsWith("'ghcr.io/raulstechtips/database:1'"))
        assertEquals(3, cfg.securityReports.size())
    }

    @Test
    void distinctUnresolvedTagsAreScannedSeparatelyWithDistinctServices() {
        cfg.upstreamImages = ['registry.example/app:stable', 'registry.example/app:canary']

        loadScript('vars/trivyImageScan.groovy').call(cfg, null)

        assertScanCommands('image', 2)
        assertEquals(['trivy-image:chart:registry.example/app:1',
            'trivy-image:chart:registry.example/app:2'], cfg.securityReports*.service)
    }

    @Test
    void stableReportOriginsDoNotIncludeChangingBuildTagsOrDigests() {
        cfg.upstreamImages = []
        def scanner = loadScript('vars/trivyImageScan.groovy')
        scanner.call(cfg, builtRef())
        cfg.version = '2.0.0'
        scanner.call(cfg, 'ghcr.io/raulstechtips/demo:2.0.0@sha256:' + ('b' * 64))

        assertEquals(['trivy-image:built:demo', 'trivy-image:built:demo'], cfg.securityReports*.service)
        assertEquals(['ghcr.io/raulstechtips/demo', 'ghcr.io/raulstechtips/demo'],
            cfg.securityReports*.docker_image_name_tag)
        assertNotEquals(cfg.securityReports[0].path, cfg.securityReports[1].path)
    }

    @Test
    void writesRepoVexReposBeforeGlobalListWithUniqueNames() {
        cfg.upstreamImages = []
        cfg['vex-repos'] = ['https://github.com/rancher/vexhub', 'https://github.com/aquasecurity/vexhub']

        loadScript('vars/trivyImageScan.groovy').call(cfg, builtRef())

        Map config = new groovy.json.JsonSlurper().parseText(written['.pipeline/trivy-home/.trivy/vex/repository.yaml'])
        assertEquals([
            [name: 'github.com-rancher-vexhub', url: 'https://github.com/rancher/vexhub', enabled: true],
            [name: 'github.com-aquasecurity-vexhub', url: 'https://github.com/aquasecurity/vexhub', enabled: true]
        ], config.repositories)
        assertScanCommands('image', 1)
    }

    @Test
    void usesOnlyGlobalVexReposByDefault() {
        cfg.upstreamImages = []

        loadScript('vars/trivyImageScan.groovy').call(cfg, builtRef())

        Map config = new groovy.json.JsonSlurper().parseText(written['.pipeline/trivy-home/.trivy/vex/repository.yaml'])
        assertEquals(['https://github.com/aquasecurity/vexhub'], config.repositories*.url)
    }

    @Test
    void choosesCredentialsFromImageHostInsteadOfFirstPublishTarget() {
        cfg.upstreamImages = []
        cfg['publish-targets'] = ['ghcr', 'harbor']

        loadScript('vars/trivyImageScan.groovy').call(cfg,
            builtRef('harbor.prod.raulstechtips.dev/raulstechtips'))

        assertEquals(['harbor-push'], logins)
        assertFalse(credentialsActive)
        assertTrue(scans('image')[0].script.contains('TRIVY_USERNAME="$REG_USER" TRIVY_PASSWORD="$REG_PASS"'))
    }

    @Test
    void findingsAreNotGatedLocallyAndScannerFailuresCannotRegisterReports() {
        cfg.upstreamImages = []
        cfg['trivy-fail-on'] = ['HIGH']
        def scanner = loadScript('vars/trivyImageScan.groovy')
        scanner.call(cfg, builtRef())
        assertEquals(1, cfg.securityReports.size())
        shellFailure = true

        assertThrows(IllegalStateException) { scanner.call(cfg, builtRef()) }

        assertEquals(1, cfg.securityReports.size())
        assertTrue(reads.empty)
        assertFalse(credentialsActive)
    }

    @ParameterizedTest
    @CsvSource(['false,false', 'true,false', 'false,true', 'true,true'])
    void honorsIgnoreFilesForBuiltAndChartImages(boolean yaml, boolean plain) {
        setIgnore(yaml, plain)
        files['.pipeline/render/*.yaml'] = ['.pipeline/render/default.yaml']
        loadScript('vars/trivyImageScan.groovy').call(cfg, builtRef())
        assertScanCommands('image', 5)
        assertIgnore('image', yaml, plain)
    }

    @Test
    void cachedEmptyInventoryDoesNotRediscoverImages() {
        cfg.upstreamImages = []
        files['.pipeline/render/*.yaml'] = ['.pipeline/render/default.yaml']
        loadScript('vars/trivyImageScan.groovy').call(cfg, null)
        assertTrue(searches.empty)
        assertTrue(shells.empty)
        assertTrue(cfg.securityReports.empty)
    }

    @Test
    void emptyAndAbsentRendersDoNotInvokeScanner() {
        def scanner = loadScript('vars/trivyImageScan.groovy')
        scanner.call(cfg, null)
        assertTrue(shells.empty)
        renderFixture = 'empty.yaml'
        files['.pipeline/render/*.yaml'] = ['.pipeline/render/default.yaml']
        scanner.call(cfg, null)
        assertTrue(scans('image').empty)
        assertTrue(cfg.securityReports.empty)
    }

    @Test
    void toolOutputAndRenderPathsRemainInertAndReportsCannotCollide() {
        renderFixture = 'hostile.yaml'
        String path = ".pipeline/render/name'; \$(touch injected).yaml"
        files['.pipeline/render/*.yaml'] = [path]
        loadScript('vars/trivyImageScan.groovy').call(cfg, null)
        assertTrue(shells[0].script.endsWith("'" + path.replace("'", "'\\''") + "'"))
        assertScanCommands('image', 4)
        assertEquals("example/service:tag'; \$(touch injected)", shellArguments(scans('image')[0].script).last())
        cfg.securityReports.each {
            assertTrue(it.path.tokenize('/').last() ==~ /[A-Za-z0-9._-]+/)
            assertTrue(it.path.tokenize('/').last().length() <= 255)
        }
        assertEquals(4, cfg.securityReports*.path.unique().size())
    }
}
