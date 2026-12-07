package dev.raulstechtips.jenkins.helpers

import com.cloudbees.groovy.cps.NonCPS
import groovy.json.JsonOutput
import groovy.json.JsonException
import groovy.json.JsonSlurperClassic

/** SecObserve v1.68.0 wire format. Secrets are supplied only by the shell environment. */
class SecObserveApi implements Serializable {
    @NonCPS
    static String text(Object value, String field, int limit = 255) {
        if (!(value instanceof String) || !value.trim() || value != value.trim() ||
            value.length() > limit || value.find(/[\x00-\x1f\x7f]/)) {
            throw new IllegalArgumentException("Invalid SecObserve ${field}")
        }
        return value
    }

    @NonCPS
    static String baseUrl(Object value) {
        String url = text(value, 'URL', 2048).replaceAll('/+$', '')
        URI uri = new URI(url)
        if (!(uri.scheme in ['https', 'http']) || !uri.host || uri.userInfo || uri.query || uri.fragment) {
            throw new IllegalArgumentException('Invalid SecObserve URL')
        }
        return url
    }

    @NonCPS
    static String branch(Map environment) {
        String change = environment.CHANGE_ID
        return text(change?.trim() ? 'pr:' + text(change, 'change ID') :
            'branch:' + text(environment.BRANCH_NAME, 'branch name'), 'branch identity')
    }

    @NonCPS
    static List reports(Object value) {
        if (!(value instanceof List) || value.isEmpty()) {
            throw new IllegalArgumentException('SecObserve requires securityReports')
        }
        List reports = value.collect { Object entry ->
            if (!(entry instanceof Map)) {
                throw new IllegalArgumentException('Invalid SecObserve report entry')
            }
            String path = text(entry.path, 'report path', 4096)
            if (path.startsWith('/') || path.tokenize('/').contains('..')) {
                throw new IllegalArgumentException('SecObserve report path must be relative')
            }
            Map report = [path: path, service: text(entry.service, 'report service')]
            if (entry.containsKey('docker_image_name_tag')) {
                report.docker_image_name_tag = text(entry.docker_image_name_tag, 'image origin', 513)
            }
            return report
        }
        if (reports.collect { it.service }.unique().size() != reports.size()) {
            throw new IllegalArgumentException('SecObserve reports require distinct stable services')
        }
        return reports
    }

    @NonCPS
    static String query(String value) {
        return URLEncoder.encode(value, 'UTF-8')
    }

    @NonCPS
    static String createArguments(String name, String description) {
        return '--header \'Content-Type: application/json\' --data-raw ' +
            ShellQuote.quote(JsonOutput.toJson([name: name, description: description]))
    }

    @NonCPS
    static String uploadArguments(Map report, String product, String branch) {
        // curl has its own quoting rules inside a multipart file argument.
        String filename = ('./' + report.path).replace('\\', '\\\\').replace('"', '\\"')
        // v1.68.0 resolves within (product, branch, service, upload_filename, api_configuration_name).
        // Never use a changing tag/digest-derived local basename as upload_filename.
        String extension = report.path.tokenize('.').last()
        if (!(extension in ['json', 'sarif', 'csv'])) {
            throw new IllegalArgumentException('SecObserve report must be JSON, SARIF or CSV')
        }
        Map fields = [product_name: product, branch_name: branch, service: report.service]
        if (report.containsKey('docker_image_name_tag')) {
            fields.docker_image_name_tag = report.docker_image_name_tag
        }
        return '--form ' + ShellQuote.quote('file=@"' + filename + '";filename=report.' + extension) + ' ' +
            fields.collect { key, value -> '--form-string ' + ShellQuote.quote(key + '=' + value) }.join(' ')
    }

    @NonCPS
    static String command(String url, String arguments = '') {
        // printf is a shell builtin: the token never appears in a process argument or file.
        return 'set +x\n' +
            'printf \'Authorization: APIToken %s\\n\' "$SECOBSERVE_TOKEN" | ' +
            'curl --disable --silent --show-error --connect-timeout 10 --max-time 300 ' +
            '--header @- --write-out \'\\n%{http_code}\' ' + arguments + ' --url ' + ShellQuote.quote(url)
    }

    @NonCPS
    static Map response(String output) {
        int split = output.lastIndexOf('\n')
        if (split < 0 || !(output.substring(split + 1) ==~ /[0-9]{3}/)) {
            throw new IllegalArgumentException('Malformed SecObserve HTTP response')
        }
        int status = output.substring(split + 1).toInteger()
        Object body
        try {
            body = new JsonSlurperClassic().parseText(output.substring(0, split))
        } catch (IllegalArgumentException | JsonException ignored) {
            throw new IllegalArgumentException('Malformed SecObserve JSON response')
        }
        if (!(body instanceof Map) || body.isEmpty()) {
            throw new IllegalArgumentException('Malformed SecObserve response object')
        }
        return [status: status, body: body]
    }

    @NonCPS
    static Map success(Map response, int status) {
        if (response.status != status) {
            throw new IllegalStateException("SecObserve request failed (HTTP ${response.status})")
        }
        return response.body
    }

    @NonCPS
    static Map page(Map response, String endpoint) {
        Map body = success(response, 200)
        if (!(body.results instanceof List) || !body.results.every {
            it instanceof Map && it.name instanceof String && it.name &&
                it.id instanceof Integer && it.id > 0
        } ||
            !(body.count instanceof Integer) || body.count < 0 || !body.containsKey('next') ||
            (body.next != null && (!(body.next instanceof String) || !body.next.startsWith(endpoint + '?')))) {
            throw new IllegalArgumentException('Malformed SecObserve list response')
        }
        return body
    }

    @NonCPS
    static Map product(Map record, String name) {
        if (record.name != name || !(record.id instanceof Integer) || record.id <= 0) {
            throw new IllegalArgumentException('Malformed SecObserve product')
        }
        return record
    }

    @NonCPS
    static boolean duplicate(Map response) {
        return response.status == 400 && response.body.keySet() == (['name'] as Set) &&
            response.body.name instanceof List && response.body.name.size() == 1 &&
            response.body.name[0] ==~ /(?i)product with this name already exists\./
    }

    @NonCPS
    static void imported(Map response) {
        Map body = success(response, 200)
        List groups = [
            ['observations_new', 'observations_updated', 'observations_resolved'],
            ['license_components_new', 'license_components_updated', 'license_components_deleted']
        ]
        boolean present = false
        groups.each { List keys ->
            if (keys.any { body.containsKey(it) }) {
                present = true
                if (!keys.every { body[it] instanceof Integer && body[it] >= 0 }) {
                    throw new IllegalArgumentException('Malformed SecObserve import counts')
                }
            }
        }
        if (!present) {
            throw new IllegalArgumentException('Missing SecObserve import counts')
        }
    }

    @NonCPS
    static boolean gate(Map record, int product) {
        if (record.product != product || !(record.security_gate_passed instanceof Boolean)) {
            throw new IllegalArgumentException('Missing, disabled or malformed SecObserve branch gate')
        }
        return record.security_gate_passed
    }
}
