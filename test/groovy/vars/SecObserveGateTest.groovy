package vars

import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

import static org.junit.jupiter.api.Assertions.*

class SecObserveGateTest extends SecObserveGateTestSupport {
    @Test
    void importsAllReportsWithStableOriginsBeforeReadingExactBranch() {
        String path = 'scan ";,@$(touch injected).json'
        new File(workspace, path).text = '{"Results":[]}'
        cfg.securityReports.add([path: path, service: '@image;type=text/plain',
            docker_image_name_tag: 'registry/app:stable'])
        product()
        imported()
        imported()
        gate(true)

        runGate()

        assertEquals(['GET', 'POST', 'POST', 'GET'], requests*.method)
        assertEquals('/api/branches/', requests.last().uri.path)
        assertEquals('product=7&name=branch:feature/api', requests.last().uri.query)
        assertTrue(requests[1].body.contains('name="product_name"\r\n\r\nrepo'))
        assertTrue(requests[1].body.contains('name="branch_name"\r\n\r\nbranch:feature/api'))
        assertTrue(requests[1].body.contains('name="service"\r\n\r\ntrivy-config'))
        assertTrue(requests[2].body.contains('name="service"\r\n\r\n@image;type=text/plain'))
        assertTrue(requests[2].body.contains('name="docker_image_name_tag"\r\n\r\nregistry/app:stable'))
        assertTrue(requests[2].body.contains('{"Results":[]}'))
        assertTrue(requests[2].body.contains('filename="report.json"'))
        assertFalse(new File(workspace, 'injected').exists())
        assertEquals(['APIToken local-test-token'] * 4, requests*.header)
        assertEquals([[credentialsId: 'test-secobserve', variable: 'SECOBSERVE_TOKEN']], credentials)
        assertTrue(catches.empty)
        assertTrue(replies.empty)
        assertEquals(['IN_PROGRESS', 'COMPLETED'], checks*.status)
        assertEquals(['NONE', 'SUCCESS'], checks*.conclusion)
        assertEquals(['SecObserve security gate'] * 2, checks*.name)
        assertEquals(cfg['secobserve-url'], checks.last().detailsURL)
    }

    @Test
    void createsOnlyAbsentProductWithoutChangingExistingSettings() {
        reply(page([[id: 8, name: 'repo-extra']]))
        reply([id: 7, name: 'repo'], 201)
        imported()
        gate(true)

        runGate()

        assertEquals('{"name":"repo","description":"Repository"}', requests[1].body)
        assertEquals('/api/products/', requests[1].uri.path)
        assertFalse(requests.any { it.method in ['PATCH', 'PUT'] })
    }

    @Test
    void followsPagesAndSelectsExactCaseSensitiveProductAndBranch() {
        reply(page([[id: 8, name: 'repo-extra']], cfg['secobserve-url'] + '/api/products/?page=2'))
        product()
        imported()
        reply(page([[id: 13, product: 7, name: 'branch:feature/api-extra', security_gate_passed: false]],
            cfg['secobserve-url'] + '/api/branches/?page=2'))
        gate(true)

        runGate()

        assertEquals(5, requests.size())
        assertTrue(catches.empty)
    }

    @Test
    void pullRequestUsesSeparateIdentityEvenWhenBranchHasSameNumber() {
        environment.BRANCH_NAME = '42'
        environment.CHANGE_ID = '42'
        product()
        imported()
        gate(true, 'pr:42')

        runGate()

        assertEquals('product=7&name=pr:42', requests.last().uri.query)
        assertTrue(requests[1].body.contains('\r\n\r\npr:42\r\n'))
    }

    @Test
    void duplicateValidationRaceRepeatsExactLookupOnly() {
        reply(page([]))
        reply([name: ['product with this name already exists.']], 400)
        product()
        imported()
        gate(true)

        runGate()

        assertEquals(['GET', 'POST', 'GET', 'POST', 'GET'], requests*.method)
        assertEquals(requests[0].uri, requests[2].uri)
    }

    @ParameterizedTest
    @ValueSource(ints = [400, 401, 403, 409, 500])
    void arbitraryCreationFailuresNeverRetryLookup(int status) {
        cfg['security-gate-fail'] = false
        reply(page([]))
        reply([detail: 'creation failed'], status)

        assertThrows(IllegalStateException) { runGate() }

        assertEquals(2, requests.size())
        assertTrue(catches.empty)
    }

    @ParameterizedTest
    @ValueSource(strings = ['true', 'false', 'omitted'])
    void onlyValidFalseGateCanUseStageOnlyUnstable(String mode) {
        boolean strict = mode == 'true'
        if (mode != 'omitted') {
            cfg['security-gate-fail'] = strict
        }
        product()
        imported()
        gate(false)

        if (strict) {
            assertThrows(IllegalStateException) { runGate() }
            assertTrue(catches.empty)
        } else {
            runGate()
            assertEquals([[buildResult: 'SUCCESS', stageResult: 'UNSTABLE', catchInterruptions: false]], catches)
        }
        assertEquals(3, requests.size())
        assertEquals(['NONE', 'FAILURE'], checks*.conclusion)
        assertEquals('COMPLETED', checks.last().status)
    }

    @ParameterizedTest
    @ValueSource(strings = ['null', '"false"', '{}', '[]'])
    void disabledOrMalformedGateFailsEvenInAdvisoryMode(String passed) {
        cfg['security-gate-fail'] = false
        product()
        imported()
        raw('{"count":1,"next":null,"results":[{"id":12,"name":"branch:feature/api","product":7,"security_gate_passed":' +
            passed + '}]}')

        assertThrows(IllegalArgumentException) { runGate() }

        assertTrue(catches.empty)
    }

    @Test
    void missingBranchNeverReadsDefaultProductGate() {
        cfg['security-gate-fail'] = false
        product()
        imported()
        reply(page([[id: 12, name: 'branch:main', product: 7, security_gate_passed: true]]))

        assertThrows(IllegalStateException) { runGate() }

        assertTrue(catches.empty)
        assertEquals(3, requests.size())
    }

    @ParameterizedTest
    @ValueSource(strings = ['', 'not json', '{}', '[]', '{"observations_new":0}',
        '{"observations_new":-1,"observations_updated":0,"observations_resolved":0}'])
    void invalidImportStopsBeforeGateInAdvisoryMode(String body) {
        cfg['security-gate-fail'] = false
        product()
        raw(body)

        assertThrows(RuntimeException) { runGate() }

        assertEquals(2, requests.size())
        assertTrue(catches.empty)
    }

    @Test
    void laterImportFailureStopsBeforeGateEvenAfterFirstSucceeded() {
        cfg['security-gate-fail'] = false
        cfg.securityReports.add([path: 'scan.json', service: 'second-scanner'])
        product()
        imported()
        reply([detail: 'parser rejected report'], 400)

        assertThrows(IllegalStateException) { runGate() }

        assertEquals(3, requests.size())
        assertEquals('/api/import/file_upload_observations_by_name/', requests.last().uri.path)
        assertTrue(catches.empty)
        assertEquals(['NONE', 'FAILURE'], checks*.conclusion)
        assertEquals('COMPLETED', checks.last().status)
        assertTrue(checks.last().summary.contains('could not be evaluated'))
    }

    @ParameterizedTest
    @ValueSource(strings = ['missing', 'empty', 'malformed', 'outside'])
    void invalidExpectedReportFailsBeforeAnyApiWrite(String kind) {
        if (kind == 'missing') {
            cfg.securityReports.add([path: 'missing.json', service: 'second'])
        } else if (kind == 'empty') {
            new File(workspace, 'scan.json').text = ''
        } else if (kind == 'outside') {
            cfg.securityReports = [[path: '../scan.json', service: 'second']]
        } else {
            cfg.securityReports = [[path: 'scan.json']]
        }

        assertThrows(RuntimeException) { runGate() }

        assertTrue(requests.empty)
        assertTrue(catches.empty)
    }

    @Test
    void shellFailurePropagatesWithoutAdvisoryCatch() {
        cfg['security-gate-fail'] = false
        shellFailure = 28

        assertThrows(IllegalStateException) { runGate() }

        assertTrue(catches.empty)
        assertFalse(bound)
    }

    @Test
    void rejectsPaginationToAnotherServerBeforeSendingCredentials() {
        reply(page([], 'http://localhost:1/api/products/?page=2'))

        assertThrows(IllegalArgumentException) { runGate() }

        assertEquals(1, requests.size())
    }
}
