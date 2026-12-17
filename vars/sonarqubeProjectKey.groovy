import com.cloudbees.groovy.cps.NonCPS
import dev.raulstechtips.jenkins.helpers.ShellQuote
import groovy.json.JsonException
import groovy.json.JsonOutput
import groovy.json.JsonSlurperClassic

/**
 * Resolve the GitHub checkout, never a project name or a repository-supplied key.
 *
 * jenkins-sonarqube is the same user token used for analysis. Grant Browse and
 * Execute Analysis on the projects Jenkins scans, including private projects.
 * Do not grant it Create Projects or Administer System. A PR can establish only
 * uniqueness within its visible projects. Maintain Browse via permission templates.
 *
 * For automatic import, restrict jenkins-sonarqube-provision to trusted main jobs
 * in Jenkins. It needs Administer System for the global projects/search inventory,
 * Create Projects for import, and GitHub authorization configured in SonarQube
 * for the single github.com integration. Otherwise import manually before scanning.
 * Serialize imports for each repository: the inventory and POST are not atomic.
 */
String call(Map cfg) {
    if (env.CHANGE_FORK) {
        error('SonarQube: fork builds cannot resolve projects')
    }
    String repo = repository(cfg.gitUrl)
    return container('tools') {
        String existing = withCredentials([string(credentialsId: 'jenkins-sonarqube', variable: 'SONAR_API_TOKEN')]) {
            String url = URLEncoder.encode('https://github.com/' + repo, 'UTF-8')
            directMatch(request('v2/dop-translation/project-bindings?repositoryUrl=' + url), repo)
        }
        if (existing) {
            return existing
        }
        if (env.BRANCH_NAME != 'main' || cfg.buildKind != 'main' || env.CHANGE_ID ||
            env.CHANGE_BRANCH || env.CHANGE_TARGET || env.TAG_NAME || cfg.releaseVersion) {
            error("SonarQube: no visible binding for ${repo}. Check Browse permission or import on trusted main.")
        }

        // An empty Browse-filtered result is not proof that a project can be created.
        Set visible = []
        existing = lookup(repo, visible)
        if (existing) {
            return existing
        }
        String key = 'github:' + repo.toLowerCase(Locale.ROOT).replace('/', ':')
        withCredentials([string(credentialsId: 'jenkins-sonarqube-provision', variable: 'SONAR_API_TOKEN')]) {
            Set global = projects('projects/search')
            if (global != visible) {
                error('SonarQube: project inventories differ. Check Browse on every project before import.')
            }
            if (global.any { it.equalsIgnoreCase(key) }) {
                error('SonarQube: import key already exists without a matching GitHub binding')
            }
            String setting = githubSetting(request('v2/dop-translation/dop-settings'))
            String payload = JsonOutput.toJson([projectKey: key, projectName: repo,
                devOpsPlatformSettingId: setting, repositoryIdentifier: repo, monorepo: false])
            Map created = request('v2/dop-translation/bound-projects', null, payload)
            if (!(created.projectId instanceof String) || !created.projectId.trim() ||
                !(created.bindingId instanceof String) || !created.bindingId.trim() ||
                (created.containsKey('newProjectCreated') && created.newProjectCreated != true)) {
                error('SonarQube: invalid project import response')
            }
        }
        Set after = []
        String imported = lookup(repo, after)
        if (imported != key || after != visible + key) {
            error('SonarQube: cannot verify the imported binding and project visibility')
        }
        return imported
    }
}

@NonCPS
private String directMatch(Map result, String repo) {
    def page = result.page
    def rows = result.projectBindings
    if (!(page instanceof Map) || page.pageIndex != 1 || !(page.total instanceof Integer) ||
        page.total < 0 || !(rows instanceof List) || page.total != rows.size() || page.total > 1) {
        throw new IllegalStateException('SonarQube: ambiguous or incomplete binding search')
    }
    if (rows.isEmpty()) {
        return null
    }
    def row = rows[0]
    if (!(row instanceof Map) || !repo.equalsIgnoreCase(row.repository as String) ||
        !(row.projectKey instanceof String) || row.projectKey.length() > 400 ||
        !(row.projectKey ==~ /[A-Za-z0-9_.:-]+/) || row.projectKey ==~ /[0-9]+/) {
        throw new IllegalStateException('SonarQube: invalid repository binding')
    }
    return row.projectKey
}

private String lookup(String repo, Set visible) {
    return withCredentials([string(credentialsId: 'jenkins-sonarqube', variable: 'SONAR_API_TOKEN')]) {
        visible.addAll(projects('components/search'))
        String match = null
        for (String key in visible) {
            Map record = request('alm_settings/get_binding?project=' + URLEncoder.encode(key, 'UTF-8'), key)
            if (record != null && matchesRepository(record, repo)) {
                if (match != null) {
                    error("SonarQube: ambiguous GitHub binding for ${repo}")
                }
                match = key
            }
        }
        return match
    }
}

private Set projects(String endpoint) {
    Set keys = []
    int page = 1
    int total = -1
    while (total < 0 || keys.size() < total) {
        Map result = request(endpoint + '?qualifiers=TRK&ps=100&p=' + page)
        def paging = result.paging
        if (!(paging instanceof Map) || paging.pageIndex != page || paging.pageSize != 100 ||
            !(paging.total instanceof Integer) || paging.total < 0 || (total >= 0 && total != paging.total) ||
            !(result.components instanceof List) || result.components.size() != Math.min(100, paging.total - keys.size())) {
            error('SonarQube: incomplete or inconsistent project inventory')
        }
        total = paging.total
        for (def entry in result.components) {
            if (!(entry instanceof Map) || entry.qualifier != 'TRK' || !(entry.key instanceof String) ||
                entry.key.length() > 400 || !(entry.key ==~ /[A-Za-z0-9_.:-]+/) || entry.key ==~ /[0-9]+/ ||
                !keys.add(entry.key)) {
                error('SonarQube: invalid or duplicate project in inventory')
            }
        }
        page++
    }
    return keys
}

@NonCPS
private String repository(Object url) {
    if (!(url instanceof String) ||
        !(url ==~ /(?i)(?:https:\/\/github\.com\/|git@github\.com:|ssh:\/\/git@github\.com\/)[a-z0-9][a-z0-9-]{0,38}\/[a-z0-9_.-]+\/?/)) {
        throw new IllegalArgumentException('SonarQube: expected a github.com checkout URL')
    }
    String repo = url.replaceFirst(/(?i)^.*github\.com[\/:]/, '').replaceFirst(/\/$/, '').replaceFirst(/\.git$/, '')
    String name = repo.substring(repo.indexOf('/') + 1)
    if (!name || name in ['.', '..'] || name.length() > 100) {
        throw new IllegalArgumentException('SonarQube: invalid GitHub repository name')
    }
    return repo
}

@NonCPS
private boolean matchesRepository(Map record, String repo) {
    if (!(record.key instanceof String) || !record.key.trim() ||
        !(record.alm in ['github', 'gitlab', 'azure', 'bitbucket', 'bitbucketcloud'])) {
        throw new IllegalArgumentException('SonarQube: invalid DevOps binding')
    }
    if (record.alm != 'github') {
        return false
    }
    if (!(record.repository instanceof String) || !(record.repository ==~ /[A-Za-z0-9-]+\/[A-Za-z0-9_.-]+/) ||
        !(record.url instanceof String) || !(record.url ==~ /(?i)https:\/\/api\.github\.com\/?/) ||
        (record.containsKey('slug') && !record.repository.equalsIgnoreCase(record.slug)) ||
        (record.containsKey('repositoryUrl') &&
            !('https://github.com/' + record.repository).equalsIgnoreCase(record.repositoryUrl))) {
        throw new IllegalArgumentException('SonarQube: incomplete or inconsistent github.com binding')
    }
    return repo.equalsIgnoreCase(record.repository)
}

@NonCPS
private String githubSetting(Map result) {
    if (!(result.dopSettings instanceof List) || !(result.page instanceof Map) ||
        result.page.pageIndex != 1 || result.page.total != result.dopSettings.size() ||
        result.page.pageSize != result.page.total) {
        throw new IllegalArgumentException('SonarQube: incomplete DevOps settings')
    }
    List github = result.dopSettings.findAll { setting ->
        if (!(setting instanceof Map) || !(setting.type instanceof String) || !setting.type.trim() ||
            !(setting.id instanceof String) || !setting.id.trim()) {
            throw new IllegalArgumentException('SonarQube: invalid DevOps setting')
        }
        setting.type == 'github'
    }
    if (github.size() != 1 || !(github[0].url ==~ /(?i)https:\/\/api\.github\.com\/?/)) {
        throw new IllegalArgumentException('SonarQube: expected one github.com integration')
    }
    return github[0].id
}

private Map request(String path, String project = null, String payload = null) {
    String command = 'set +x\nset -eu\n: "${SONAR_API_TOKEN:?}"\n' +
        'printf \'Authorization: Bearer %s\\n\' "$SONAR_API_TOKEN" | ' +
        'curl --disable --silent --show-error --connect-timeout 10 --max-time 60 ' +
        '--header @- --write-out \'\\n%{http_code}\' ' +
        (payload ? '--header \'Content-Type: application/json\' --data-raw ' + ShellQuote.quote(payload) + ' ' : '') +
        '--url ' + ShellQuote.quote('https://sonar.prod.raulstechtips.dev/api/' + path)
    String output = sh(returnStdout: true, script: command)
    return response(output, project, payload ? '201' : '200')
}

@NonCPS
private Map response(String output, String project, String expected) {
    int split = output.lastIndexOf('\n')
    if (split < 0 || !(output.substring(split + 1) ==~ /[0-9]{3}/)) {
        throw new IllegalArgumentException('SonarQube: malformed HTTP response')
    }
    String status = output.substring(split + 1)
    if (status != expected && !(project && status == '404')) {
        throw new IllegalStateException("SonarQube: request failed (HTTP ${status})")
    }
    Object body
    try {
        body = new JsonSlurperClassic().parseText(output.substring(0, split))
    } catch (IllegalArgumentException | JsonException ignored) {
        throw new IllegalArgumentException('SonarQube: malformed JSON response')
    }
    if (status == '404') {
        if (body == [errors: [[msg: "Project '${project}' is not bound to any DevOps Platform".toString()]]]) {
            return null
        }
        throw new IllegalStateException('SonarQube: binding lookup failed (HTTP 404)')
    }
    if (!(body instanceof Map) || body.containsKey('errors')) {
        throw new IllegalArgumentException('SonarQube: invalid API response')
    }
    return body
}
