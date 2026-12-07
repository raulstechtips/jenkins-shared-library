package dev.raulstechtips.jenkins.helpers

import org.junit.jupiter.api.Test

import static org.junit.jupiter.api.Assertions.*

class FindingsEvaluatorTest {
    private final FindingsEvaluator evaluator = new FindingsEvaluator()

    private static String fixture(String name) {
        return new File("test/resources/fixtures/scan/${name}").text
    }

    @Test
    void realSecretReportCountsOneSecret() {
        Map result = evaluator.evaluateTrivy(fixture('trivy-secret.json'))
        assertEquals(1, result.secrets)
        assertEquals([CRITICAL: 0, HIGH: 1, MEDIUM: 0, LOW: 0, UNKNOWN: 0], result.counts)
    }

    @Test
    void committedSecretFixtureHoldsNoKeyBody() {
        String text = fixture('trivy-secret.json')
        assertEquals(null, text.find(/[A-Za-z0-9+\/]{40,}/), 'unmasked base64 run in secret fixture')
    }

    @Test
    void vulnerabilityAndConfigurationFindingsDoNotAffectTheSecretCheck() {
        for (String name : ['trivy-image.json', 'trivy-config.json']) {
            Map result = evaluator.evaluateTrivy(fixture(name))
            assertEquals(0, result.secrets)
            assertEquals([CRITICAL: 0, HIGH: 0, MEDIUM: 0, LOW: 0, UNKNOWN: 0], result.counts)
        }
    }

    @Test
    void absentSecretArraysAreEmptyButPresentSecretsStillCount() {
        String json = '{"Results":[{"Target":"a"},{"Secrets":null},{"Secrets":[{"Severity":"CRITICAL"}]}]}'
        Map result = evaluator.evaluateTrivy(json)
        assertEquals(1, result.secrets)
        assertEquals(1, result.counts.CRITICAL)
    }

    @Test
    void unknownOrMissingSeverityDoesNotHideSecrets() {
        String json = '{"Results":[{"Secrets":[{},{"Severity":"BOGUS"},{"Severity":null}]}]}'
        Map result = evaluator.evaluateTrivy(json)
        assertEquals(3, result.secrets)
        assertEquals(3, result.counts.UNKNOWN)
    }

    @Test
    void emptyResultsHaveNoSecrets() {
        Map result = evaluator.evaluateTrivy('{"Results":[]}')
        assertEquals(0, result.secrets)
        assertEquals([CRITICAL: 0, HIGH: 0, MEDIUM: 0, LOW: 0, UNKNOWN: 0], result.counts)
    }

    @Test
    void returnsPlainMapsForJenkinsPersistence() {
        Map result = evaluator.evaluateTrivy(fixture('trivy-secret.json'))
        assertEquals(LinkedHashMap, result.getClass())
        assertEquals(LinkedHashMap, result.counts.getClass())
        assertTrue(result.secrets instanceof Integer)
    }

    @Test
    void unparsableOrBlankInputIsRejectedInsteadOfPassing() {
        for (String json : ['not json', '', null, 'null', '[]',
            '{"Results":{}}', '{"Results":[null]}', '{"Results":[{"Secrets":{}}]}',
            '{"Results":[{"Secrets":[null]}]}']) {
            assertThrows(IllegalArgumentException) { evaluator.evaluateTrivy(json) }
        }
    }
}
