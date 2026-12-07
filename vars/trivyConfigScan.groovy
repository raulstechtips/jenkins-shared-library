import dev.raulstechtips.jenkins.helpers.ShellQuote

/**
 * Runs trivy config on one file or directory and registers its native SARIF report.
 *
 * @param target the file or directory to scan
 * @param label the name used in the report file and the log
 * @param cfg the loaded config with securityReports initialized by the pipeline
 * @throws error (fails the build) when trivy fails
 */
def call(String target, String label, Map cfg) {
    String report = ".pipeline/reports/trivy-config-${label}.sarif"
    container('trivy') {
        sh 'mkdir -p .pipeline/reports'
        String ignore = fileExists('.trivyignore.yaml') ? ' --ignorefile .trivyignore.yaml' :
            (fileExists('.trivyignore') ? ' --ignorefile .trivyignore' : '')
        sh 'trivy config --format sarif --output ' + ShellQuote.quote(report) + ' --exit-code 0' + ignore + ' ' + ShellQuote.quote(target)
        sh 'test -s ' + ShellQuote.quote(report)
    }
    cfg.securityReports.add([path: report, service: "trivy-config:${label}".toString()])
}
