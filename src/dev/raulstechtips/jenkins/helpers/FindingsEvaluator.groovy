package dev.raulstechtips.jenkins.helpers

import com.cloudbees.groovy.cps.NonCPS
import groovy.json.JsonSlurper

/**
 * Counts Trivy secret findings for the early secret check.
 *
 * Returns plain maps containing severity counts and the number of secrets.
 *
 * Trivy secret findings are also counted in counts under their own severity.
 * Report content is untrusted: missing or null arrays are treated as empty, and
 * input that is not parsable JSON is rejected with IllegalArgumentException.
 */
class FindingsEvaluator implements Serializable {

    private static final long serialVersionUID = 1L

    /**
     * Counts secret findings in a Trivy JSON report.
     *
     * It counts secrets by severity. A
     * missing or unknown severity counts as UNKNOWN.
     *
     * @param json the report text
     * @return counts and secrets
     * @throws IllegalArgumentException when the report is empty or is not valid JSON
     */
    @NonCPS
    Map evaluateTrivy(String json) {
        Map counts = emptyCounts(['CRITICAL', 'HIGH', 'MEDIUM', 'LOW', 'UNKNOWN'])
        int secrets = 0
        Object root = parse(json)
        if (!(root instanceof Map)) {
            throw new IllegalArgumentException('Trivy report must be a JSON object')
        }
        List results = asList(((Map) root).get('Results'))
        for (Object result : results) {
            if (!(result instanceof Map)) {
                throw new IllegalArgumentException('Trivy result must be a JSON object')
            }
            Map r = (Map) result
            for (Object secret : asList(r.get('Secrets'))) {
                if (!(secret instanceof Map)) {
                    throw new IllegalArgumentException('Trivy secret must be a JSON object')
                }
                secrets++
                bump(counts, ((Map) secret).get('Severity'), 'UNKNOWN')
            }
        }
        return [counts: counts, secrets: secrets]
    }

    @NonCPS
    private Object parse(String json) {
        if (json == null || json.trim().isEmpty()) {
            throw new IllegalArgumentException('Findings report is empty')
        }
        try {
            return new JsonSlurper().parseText(json)
        } catch (Exception e) {
            throw new IllegalArgumentException('Findings report is not valid JSON: ' + e.getMessage())
        }
    }

    @NonCPS
    private List asList(Object value) {
        if (value == null) {
            return []
        }
        if (!(value instanceof List)) {
            throw new IllegalArgumentException('Trivy report entries must be JSON arrays')
        }
        return (List) value
    }

    @NonCPS
    private Map emptyCounts(List severities) {
        Map counts = new LinkedHashMap()
        for (Object s : severities) {
            counts.put(s, 0)
        }
        return counts
    }

    // Severities outside the known keys go to fallback; a null fallback ignores them.
    @NonCPS
    private void bump(Map counts, Object severity, String fallback) {
        String key = severity == null ? null : severity.toString().toUpperCase()
        if (key == null || !counts.containsKey(key)) {
            key = fallback
        }
        if (key != null) {
            counts.put(key, ((Integer) counts.get(key)) + 1)
        }
    }

}
