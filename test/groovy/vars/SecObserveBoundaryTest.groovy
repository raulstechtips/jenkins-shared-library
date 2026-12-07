package vars

import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

import static org.junit.jupiter.api.Assertions.*

class SecObserveBoundaryTest extends SecObserveGateTestSupport {
    @Test
    void importsChangingLocalFilenamesWithStableRemoteFilenameAndOrigin() {
        cfg.securityReports = [[path: 'image-sha111.json', service: 'trivy-image:built:app',
            docker_image_name_tag: 'registry/app:stable']]
        new File(workspace, 'image-sha111.json').text = '{"ArtifactName":"registry/app:1@sha256:111"}'
        product()
        imported()
        gate(true)
        runGate()
        cfg.securityReports[0].path = 'image-sha222.json'
        new File(workspace, 'image-sha222.json').text = '{"ArtifactName":"registry/app:2@sha256:222"}'
        product()
        imported()
        gate(true)

        runGate()

        List uploads = requests.findAll { it.method == 'POST' }
        assertEquals(2, uploads.size())
        List filenames = uploads.collect { (it.body =~ /filename="([^"]+)"/)[0][1] }
        assertEquals(filenames[0], filenames[1])
        uploads.each {
            assertTrue(it.body.contains('name="service"\r\n\r\ntrivy-image:built:app\r\n'))
            assertTrue(it.body.contains('name="docker_image_name_tag"\r\n\r\nregistry/app:stable\r\n'))
        }
    }

    @Test
    void rejectsDuplicateServicesBeforeImportCanResolveAnotherSource() {
        cfg.securityReports.add([path: 'scan.json', service: 'trivy-config'])

        assertThrows(IllegalArgumentException) { runGate() }

        assertTrue(requests.empty)
    }

    @ParameterizedTest
    @ValueSource(strings = ['', 'not json', '{}', '[]', '{"count":0,"results":[]}',
        '{"count":1,"next":null,"results":[42]}', '{"count":1,"next":null,"results":[{}]}'])
    void malformedLookupResponseFailsInAdvisoryMode(String body) {
        cfg['security-gate-fail-on-failure'] = false
        raw(body)

        assertThrows(RuntimeException) { runGate() }

        assertEquals(1, requests.size())
        assertTrue(catches.empty)
    }

    @ParameterizedTest
    @ValueSource(ints = [401, 403, 500])
    void branchHttpFailureCannotBecomeAdvisory(int status) {
        cfg['security-gate-fail-on-failure'] = false
        product()
        imported()
        reply([detail: 'gate unavailable'], status)

        assertThrows(IllegalStateException) { runGate() }

        assertTrue(catches.empty)
    }

    @Test
    void rejectsBranchForDifferentProductEvenWithExactName() {
        cfg['security-gate-fail-on-failure'] = false
        product()
        imported()
        reply(page([[id: 12, name: 'branch:feature/api', product: 9, security_gate_passed: true]]))

        assertThrows(IllegalArgumentException) { runGate() }

        assertTrue(catches.empty)
    }

    @Test
    void duplicateRaceStillFailsWhenExactProductRemainsInvisible() {
        reply(page([]))
        reply([name: ['product with this name already exists.']], 400)
        reply(page([[id: 9, name: 'REPO']]))

        assertThrows(IllegalStateException) { runGate() }

        assertEquals(3, requests.size())
    }

    @Test
    void missingGateFieldFailsInAdvisoryMode() {
        cfg['security-gate-fail-on-failure'] = false
        product()
        imported()
        reply(page([[id: 12, name: 'branch:feature/api', product: 7]]))

        assertThrows(IllegalArgumentException) { runGate() }

        assertTrue(catches.empty)
    }

    @Test
    void licenseOnlyImportReceiptAlsoProvesSuccessfulImport() {
        product()
        reply([license_components_new: 1, license_components_updated: 0, license_components_deleted: 0])
        gate(true)

        runGate()

        assertEquals(3, requests.size())
        assertTrue(catches.empty)
    }

    @Test
    void emptyReportInventoryFailsWithoutApiCalls() {
        cfg.securityReports = []

        assertThrows(IllegalArgumentException) { runGate() }

        assertTrue(requests.empty)
    }

    @Test
    void defaultModeFailsOnFalseGate() {
        product()
        imported()
        gate(false)

        assertThrows(IllegalStateException) { runGate() }

        assertTrue(catches.empty)
    }

    @Test
    void falseStringCannotSilentlyEnableAdvisoryMode() {
        cfg['security-gate-fail-on-failure'] = 'false'

        assertThrows(IllegalStateException) { runGate() }

        assertTrue(requests.empty)
    }
}
