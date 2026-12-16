import com.cloudbees.groovy.cps.NonCPS
import groovy.json.JsonOutput
import dev.raulstechtips.jenkins.helpers.RegistryCatalog
import dev.raulstechtips.jenkins.helpers.ShellQuote
import java.security.MessageDigest

/**
 * Scans built and rendered images into CycloneDX reports for SecObserve.
 * Findings with no fixed version are left out. Trivy applies the VEX repositories of
 * project-config.vex-repos first, then the global list in trivy-vex-repos.yaml.
 * cfg.securityReports is initialized by the pipeline. Scanner errors fail the build.
 */
def call(Map cfg, String builtImageRef) {
    List upstream = cfg.containsKey('upstreamImages') ? cfg.upstreamImages : upstreamImages(cfg)
    Map registries = readYaml(text: libraryResource('dev/raulstechtips/jenkins/registries.yaml'))
    List globalVexRepos = readYaml(text: libraryResource('dev/raulstechtips/jenkins/trivy-vex-repos.yaml')).repositories
    // Trivy reads VEX repositories only from <XDG_DATA_HOME>/.trivy/vex/repository.yaml.
    writeFile(file: '.pipeline/trivy-home/.trivy/vex/repository.yaml',
        text: vexRepositoryConfig(cfg['vex-repos'] + globalVexRepos))
    Set seen = [] as Set
    Map builtAliases = [:]
    if (builtImageRef) {
        String digest = builtImageRef.contains('@') ? builtImageRef.split('@', 2)[1] : null
        if (digest) {
            // Kaniko pushes the same build to each configured destination.
            cfg['publish-targets'].each { String name ->
                Map target = new RegistryCatalog(registries).target(name)
                builtAliases[target['image-prefix'] + '/' + cfg['docker-image'].name + ':' + cfg.version] = digest
            }
        }
        seen.add(digest ?: builtImageRef)
        scanImage([ref: builtImageRef, service: 'trivy-image:built:' + cfg['docker-image'].name,
            origin: imageOrigin(builtImageRef)], cfg, registries)
    }
    Map slots = [:]
    upstream.each { String ref ->
        String identity = ref.contains('@') ? ref.split('@', 2)[1] : (builtAliases[ref] ?: ref)
        if (seen.add(identity)) {
            String origin = imageOrigin(ref)
            // Separate repeated repository uses without putting changing versions in the service.
            int slot = (slots[origin] ?: 0) + 1
            slots[origin] = slot
            scanImage([ref: ref, service: "trivy-image:chart:${origin}:${slot}".toString(),
                origin: origin], cfg, registries)
        }
    }
}

/**
 * Lists all distinct image references, including internal dependencies, from the rendered chart.
 *
 * @param cfg the loaded config. The method does not read it.
 * @return the image references, or an empty list when nothing was rendered
 */
List upstreamImages(Map cfg) {
    List upstream = []
    List rendered = findFiles(glob: '.pipeline/render/*.yaml').collect { it.path }
    if (!rendered.isEmpty()) {
        String images
        container('tools') {
            images = sh(script: 'yq eval-all \'((.. | select(has("image")) | .image), ' +
                '(.. | select(tag == "!!map") | ' +
                'select(.apiVersion == "postgresql.cnpg.io/v1" and .kind == "Cluster") | .spec.imageName)) ' +
                '| select(tag == "!!str")\' ' +
                rendered.collect { ShellQuote.quote(it) }.join(' '), returnStdout: true)
        }
        images.readLines().each { String line ->
            String ref = line.trim()
            if (ref && ref != '---' && !upstream.contains(ref)) {
                upstream.add(ref)
            }
        }
    }
    return upstream
}

private void scanImage(Map image, Map cfg, Map registries) {
    String ref = image.ref
    String target = registries.find { name, registry -> ref.startsWith(registry.host + '/') }?.key
    String report = '.pipeline/reports/trivy-image-' + slug(ref) + '.cyclonedx.json'
    container('trivy') {
        sh 'mkdir -p .pipeline/reports'
        String ignore = fileExists('.trivyignore.yaml') ? ' --ignorefile .trivyignore.yaml' :
            (fileExists('.trivyignore') ? ' --ignorefile .trivyignore' : '')
        String command = 'XDG_DATA_HOME="$PWD/.pipeline/trivy-home" trivy image --scanners vuln ' +
            '--vex repo --ignore-unfixed --format cyclonedx --output ' + ShellQuote.quote(report) +
            ' --exit-code 0' + ignore + ' ' + ShellQuote.quote(ref)
        if (target) {
            withRegistryLogin(target) {
                sh 'set +x\nTRIVY_USERNAME="$REG_USER" TRIVY_PASSWORD="$REG_PASS" ' + command
            }
        } else {
            sh command
        }
        sh 'test -s ' + ShellQuote.quote(report)
    }
    cfg.securityReports.add([path: report, service: image.service, docker_image_name_tag: image.origin])
}

@NonCPS
private String vexRepositoryConfig(List urls) {
    // Trivy uses the name as the cache directory of the repository, so it must be unique.
    JsonOutput.toJson([repositories: urls.unique(false).collect { String url ->
        [name: url.replaceFirst('^https://', '').replaceAll('[^A-Za-z0-9._-]', '-'), url: url, enabled: true]
    }])
}

@NonCPS
private String imageOrigin(String ref) {
    String repository = ref.split('@', 2)[0]
    int tag = repository.lastIndexOf(':')
    return tag > repository.lastIndexOf('/') ? repository.substring(0, tag) : repository
}

@NonCPS
private String slug(String ref) {
    String safe = ref.replaceAll('[^A-Za-z0-9._-]', '-').take(96)
    String hash = MessageDigest.getInstance('SHA-256').digest(ref.getBytes('UTF-8')).encodeHex().toString()
    return safe + '-' + hash
}
