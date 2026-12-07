package vars

import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import static org.junit.jupiter.api.Assertions.*

class TrivyConfigScanTest extends TrivyTestSupport {
    @Test
    void registersNativeSarifWithoutApplyingLocalSeverityPolicy() {
        cfg['trivy-fail-on'] = ['HIGH']

        loadScript('vars/trivyConfigScan.groovy').call('plugins/Dockerfile', 'plugins-Dockerfile', cfg)

        assertScanCommands('config')
        assertEquals('trivy config --format sarif --output \'.pipeline/reports/trivy-config-plugins-Dockerfile.sarif\' --exit-code 0 \'plugins/Dockerfile\'',
            scans('config')[0].script)
        assertEquals([[path: '.pipeline/reports/trivy-config-plugins-Dockerfile.sarif',
            service: 'trivy-config:plugins-Dockerfile']], cfg.securityReports)
        assertTrue(reads.empty)
    }

    @ParameterizedTest
    @CsvSource(['false,false', 'true,false', 'false,true', 'true,true'])
    void selectsIgnoreFileWithYamlPrecedence(boolean yaml, boolean plain) {
        setIgnore(yaml, plain)
        loadScript('vars/trivyConfigScan.groovy').call('Dockerfile', 'Dockerfile', cfg)
        assertIgnore('config', yaml, plain)
    }

    @Test
    void propagatesScannerFailureWithoutRegisteringStaleReport() {
        shellFailure = true
        assertThrows(IllegalStateException) {
            loadScript('vars/trivyConfigScan.groovy').call('Dockerfile', 'Dockerfile', cfg)
        }
        assertTrue(reads.empty)
        assertTrue(cfg.securityReports.empty)
    }

    @Test
    void distinctRenderLabelsHaveDistinctStableServices() {
        def scanner = loadScript('vars/trivyConfigScan.groovy')
        scanner.call('.pipeline/render/default.yaml', 'default', cfg)
        scanner.call('.pipeline/render/ci-all.yaml', 'ci-all', cfg)
        assertEquals(['trivy-config:default', 'trivy-config:ci-all'], cfg.securityReports*.service)
    }

    @Test
    void targetAndReportPathAreSingleQuotedWithEmbeddedQuoteEscaping() {
        String target = "folder with space/Dockerfile'; \$(touch injected)"
        String label = "label'; \$(touch injected)"
        loadScript('vars/trivyConfigScan.groovy').call(target, label, cfg)
        List<String> args = shellArguments(scans('config')[0].script)
        assertEquals(target, args.last())
        assertEquals('.pipeline/reports/trivy-config-' + label + '.sarif', args[args.indexOf('--output') + 1])
    }
}
