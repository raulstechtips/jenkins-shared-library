import com.cloudbees.groovy.cps.NonCPS
import dev.raulstechtips.jenkins.helpers.BuildArgs
import dev.raulstechtips.jenkins.helpers.RegistryCatalog

/**
 * Builds the project image with Kaniko and pushes it to every publish target.
 *
 * It restores the prepared image context from the pipeline stash, writes a Kaniko registry config with the credentials of each target, and
 * runs /kaniko/executor with one destination per target, tagged IMAGE-PREFIX/NAME:VERSION from
 * docker-image and the build version. Each docker-image.build-args entry becomes one --build-arg,
 * after BuildArgs fills ${VERSION}, ${GIT_COMMIT} and ${GIT_URL} from cfg.version, cfg.gitCommit and
 * cfg.gitUrl. It runs in the kaniko container, so the pipelines call it on
 * the builder agent. Kaniko runs as root, so after a successful build it makes .pipeline and the
 * digest file readable for the agent user that reads it. The registry config is deleted afterwards, also when
 * the build fails.
 * RUN and COPY layers use a shared registry cache at IMAGE-PREFIX/NAME-build-cache.
 * FF_KANIKO_SCOPED_DOCKERIGNORE=true keeps .dockerignore out of the cache key of COPY --from. Without it, an
 * allowlist .dockerignore (* or ** first) drops the copied stage files from the key, and Kaniko serves a stale layer.
 * GHCR takes priority when both publish targets are selected, regardless of their order.
 *
 * @param cfg the loaded config. Reads publish-targets, docker-image, version, gitCommit and gitUrl.
 * @return the pushed image digest, sha256: followed by 64 lowercase hex characters
 * @throws error (fails the build) when Kaniko writes an invalid digest or a shell command fails
 * @throws IllegalArgumentException when a publish target is not in registries.yaml, or a build
 *     argument uses a placeholder that has no value
 */
def call(Map cfg) {
    deleteDir()
    unstash 'image-context'
    Map registries = readYaml(text: libraryResource('dev/raulstechtips/jenkins/registries.yaml'))
    def catalog = new RegistryCatalog(registries)
    List targets = cfg['publish-targets'].collect { String name ->
        [name: name, registry: catalog.target(name)]
    }
    Map image = cfg['docker-image']
    Map cacheTarget = targets.find { it.name == 'ghcr' } ?: targets[0]
    List buildEnv = ['BUILD_CONTEXT=' + image.context, 'BUILD_DOCKERFILE=' + image.dockerfile,
        'FF_KANIKO_SCOPED_DOCKERIGNORE=true']
    buildEnv << 'BUILD_CACHE_REPO=' + cacheTarget.registry['image-prefix'] + '/' + image.name + '-build-cache'
    String command = '/kaniko/executor --context "$BUILD_CONTEXT" --dockerfile "$BUILD_DOCKERFILE"'
    List<String> buildArgs = BuildArgs.resolve(image['build-args'] as List,
        [VERSION: cfg.version, GIT_COMMIT: cfg.gitCommit, GIT_URL: cfg.gitUrl])
    buildArgs.eachWithIndex { String arg, int index ->
        buildEnv << 'BUILD_ARG_' + index + '=' + arg
        command += ' --build-arg "$BUILD_ARG_' + index + '"'
    }
    targets.eachWithIndex { Map target, int index ->
        buildEnv << 'BUILD_DESTINATION_' + index + '=' + target.registry['image-prefix'] +
            '/' + image.name + ':' + cfg.version
        command += ' --destination "$BUILD_DESTINATION_' + index + '"'
    }
    command += ' --cache=true --cache-repo "$BUILD_CACHE_REPO" --cache-run-layers=true --cache-copy-layers=true'
    command += ' --digest-file .pipeline/image.digest'

    container('kaniko') {
        try {
            withEnv(buildEnv) {
                publish(targets, 0, command)
            }
            sh 'chmod -R a+rX .pipeline'
        } finally {
            sh 'set +x\nrm -f /kaniko/.docker/config.json'
        }
    }
    String digest = readFile('.pipeline/image.digest').trim()
    if (!validDigest(digest)) {
        error('Kaniko returned an invalid image digest; expected sha256 followed by 64 lowercase hex characters.')
    }
    return digest
}

/**
 * Adds the login for targets[index] to the Kaniko registry config, then calls itself for the next
 * target inside that target's withRegistryLogin block.
 *
 * At the last target it closes the config and runs the Kaniko command. call uses it; it is not
 * meant to be called directly.
 *
 * @param targets the publish targets, each a map with name and registry
 * @param index the target to add
 * @param command the Kaniko command to run after the last target
 */
def publish(List targets, int index, String command) {
    Map target = targets[index]
    withRegistryLogin(target.name as String) {
        if (index == 0) {
            sh '''set +x
umask 077
mkdir -p /kaniko/.docker .pipeline
printf '{"auths":{' > /kaniko/.docker/config.json'''
        }
        // Append before nesting: the next binding shadows REG_USER / REG_PASS.
        // Base64 is JSON-safe; BusyBox printf needs no jq in the builder image.
        withEnv(['REG_HOST=' + target.registry.host, 'REG_SEPARATOR=' + (index == 0 ? '' : ',')]) {
            sh '''set +x
AUTH=$(printf '%s:%s' "$REG_USER" "$REG_PASS" | base64 | tr -d '\\n')
printf '%s"%s":{"auth":"%s"}' "$REG_SEPARATOR" "$REG_HOST" "$AUTH" >> /kaniko/.docker/config.json'''
        }
        if (index + 1 < targets.size()) {
            publish(targets, index + 1, command)
        } else {
            sh '''set +x
printf '}}\\n' >> /kaniko/.docker/config.json'''
            sh 'set +x\n' + command
        }
    }
}

/**
 * Tells whether digest is sha256: followed by 64 lowercase hex characters.
 *
 * @param digest the digest Kaniko wrote
 * @return true when the digest is valid
 */
@NonCPS
boolean validDigest(String digest) {
    return digest ==~ /^sha256:[0-9a-f]{64}$/
}
