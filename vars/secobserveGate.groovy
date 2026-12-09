import dev.raulstechtips.jenkins.helpers.SecObserveApi
import dev.raulstechtips.jenkins.helpers.ShellQuote

/**
 * Imports every expected scanner report, then checks the exact branch or PR security gate.
 * Only a valid false gate can make the stage unstable. All operational errors fail the build.
 */
def call(Map cfg) {
    String base = SecObserveApi.baseUrl(cfg['secobserve-url'])
    String credentials = SecObserveApi.text(cfg['secobserve-credentials-id'], 'credentials ID')
    String name = SecObserveApi.text(cfg['project-name'], 'product name')
    String description = cfg['project-description'] ?: ''
    if (description.length() > 2048) {
        error('SecObserve product description exceeds 2048 characters')
    }
    String branch = SecObserveApi.branch([BRANCH_NAME: env.BRANCH_NAME, CHANGE_ID: env.CHANGE_ID])
    List reports = SecObserveApi.reports(cfg.securityReports)
    Object strict = cfg.containsKey('security-gate-fail') ?
        cfg['security-gate-fail'] : false
    if (!(strict instanceof Boolean)) {
        error('security-gate-fail must be a boolean')
    }

    publishChecks(name: 'SecObserve security gate', status: 'IN_PROGRESS', conclusion: 'NONE',
        detailsURL: base, summary: "Evaluating ${name} / ${branch}.")
    Boolean passed = null
    try {
        container('tools') {
            // Check all expected files before the first API write.
            reports.each { Map report ->
                if (!fileExists(report.path)) {
                    error("Missing SecObserve report: ${report.path}")
                }
                sh(script: 'test -s ' + ShellQuote.quote(report.path))
            }
            withCredentials([string(credentialsId: credentials, variable: 'SECOBSERVE_TOKEN')]) {
                Map product = findExact(base + '/api/products/', [name: name])
                if (product == null) {
                    Map created = request(base + '/api/products/', SecObserveApi.createArguments(name, description))
                    if (SecObserveApi.duplicate(created)) {
                        product = findExact(base + '/api/products/', [name: name])
                        if (product == null) {
                            error('SecObserve duplicate product could not be found')
                        }
                    } else {
                        product = SecObserveApi.success(created, 201)
                    }
                }
                product = SecObserveApi.product(product, name)
                reports.each { Map report ->
                    SecObserveApi.imported(request(base + '/api/import/file_upload_observations_by_name/',
                        SecObserveApi.uploadArguments(report, name, branch)))
                }
                Map record = findExact(base + '/api/branches/', [product: product.id.toString(), name: branch])
                if (record == null) {
                    error('SecObserve branch gate was not found')
                }
                passed = SecObserveApi.gate(record, product.id)
            }
        }
    } finally {
        publishChecks(name: 'SecObserve security gate', status: 'COMPLETED',
            conclusion: passed == true ? 'SUCCESS' : 'FAILURE', detailsURL: base,
            summary: passed == null ? "Security gate could not be evaluated for ${name} / ${branch}." :
                "Security gate ${passed ? 'passed' : 'failed'} for ${name} / ${branch}.")
    }
    if (!passed) {
        if (strict) {
            error("SecObserve security gate failed for ${branch}")
        } else {
            catchError(buildResult: 'SUCCESS', stageResult: 'UNSTABLE', catchInterruptions: false) {
                error("SecObserve security gate failed for ${branch}")
            }
        }
    }
}

private Map request(String url, String arguments = '') {
    return SecObserveApi.response(sh(script: SecObserveApi.command(url, arguments), returnStdout: true))
}

private Map findExact(String endpoint, Map filters) {
    String url = endpoint + '?' +
        filters.collect { key, value -> key + '=' + SecObserveApi.query(value) }.join('&')
    List seen = []
    Map match = null
    while (url != null) {
        if (seen.contains(url)) {
            error('SecObserve pagination contains a cycle')
        }
        seen.add(url)
        Map page = SecObserveApi.page(request(url), endpoint)
        page.results.each { Map record ->
            if (record.name == filters.name) {
                if (match != null) {
                    error('SecObserve returned multiple exact name matches')
                }
                match = record
            }
        }
        url = page.next
    }
    return match
}
