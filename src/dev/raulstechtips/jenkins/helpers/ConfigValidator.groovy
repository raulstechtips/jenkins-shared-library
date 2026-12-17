package dev.raulstechtips.jenkins.helpers

import com.cloudbees.groovy.cps.NonCPS
import dev.raulstechtips.jenkins.config.ConfigSchema

/**
 * Checks a parsed project-pipeline-config.yaml against ConfigSchema and fills in the defaults.
 *
 * It collects every error it finds and reports them together, so one run shows all problems. An
 * unknown key gets a "Did you mean" hint when NearestKey finds a sibling within three edits.
 */
class ConfigValidator implements Serializable {
    /**
     * Validates a parsed config and returns its normalised project-config map.
     *
     * Besides the schema types and allowed values, it checks: the project-name format (a DNS label
     * of at most 53 characters) and the project-namespace format; that project-namespace is set
     * when helm-install or helm-clean-install is true; that test-command is set when unit-test is
     * true and build-command when build is true; that publish-targets has no duplicates and is not
     * empty when build-docker-image or helm-package-upload is true; that each argo-deploy-targets
     * and argo-release-targets entry has the project-name format and that each list has no duplicates;
     * that each vex-repos entry is an https URL with no spaces and that the list has no duplicates; the docker-image.name format
     * when build-docker-image is true; that docker-image.dockerfile and docker-image.context are
     * paths relative to the repo root, each helm-overrides entry is relative to charts/, and each
     * trivy-image-sources entry is a literal YAML file path relative to the repo root;
 * that each docker-image.build-args entry is NAME=VALUE with a valid argument name;
     * and that helm-image-tag-path starts
     * with '.' and needs build-docker-image. When docker-image.name is not given, it defaults to
     * project-name.
     *
     * @param raw the parsed YAML root. Any value is accepted, so a malformed root gets a validation
     *     error.
     * @param type the pipeline type, 'cluster', 'java', 'python' or 'node'
     * @return the project-config map, with every schema key present and missing values set to their
     *     defaults
     * @throws IllegalArgumentException when type is not cluster, java, python or node, when raw is not a map, or
     *     when any check fails. The message lists every error, one per line.
     */
    // Object deliberately accepts malformed YAML roots so they get validation errors.
    @NonCPS
    static Map validate(Object raw, String type) {
        if (!(type in ['cluster', 'java', 'python', 'node'])) {
            throw new IllegalArgumentException("Pipeline type must be 'cluster', 'java', 'python' or 'node'.")
        }
        if (!(raw instanceof Map)) {
            throw new IllegalArgumentException("Invalid type for 'root': expected map, found ${yamlType(raw)}.")
        }
        List<String> errors = []
        Map root = normalize(raw as Map, ConfigSchema.tree(type), '', errors)
        Map cfg = root['project-config'] as Map
        if (cfg != null) {
            Map steps = cfg['pipeline-steps'] ?: [:]
            Map image = cfg['docker-image']
            String name = cfg['project-name']
            String namespace = cfg['project-namespace']
            if (name != null && (!(name ==~ /^[a-z0-9]([-a-z0-9]*[a-z0-9])?$/) || name.length() > 53)) {
                errors.add("'project-config.project-name' must match ^[a-z0-9]([-a-z0-9]*[a-z0-9])?\$ and be at most 53 characters.")
            }
            if (namespace != null && !(namespace ==~ /^[a-z0-9]([-a-z0-9]*[a-z0-9])?$/)) {
                errors.add("'project-config.project-namespace' must match ^[a-z0-9]([-a-z0-9]*[a-z0-9])?\$.")
            }
            if ((steps['helm-install'] || steps['helm-clean-install']) && !namespace?.trim()) {
                errors.add("'project-config.project-namespace' is required when helm-install or helm-clean-install is true.")
            }
            if (steps['unit-test'] && !cfg['test-command']?.trim()) {
                errors.add("'project-config.test-command' is required when unit-test is true.")
            }
            if (steps.build && !cfg['build-command']?.trim()) {
                errors.add("'project-config.build-command' is required when build is true.")
            }
            List targets = cfg['publish-targets']
            if (targets != null && targets.unique(false).size() != targets.size()) {
                errors.add("'project-config.publish-targets' must not contain duplicates.")
            }
            if ((steps['build-docker-image'] || steps['helm-package-upload']) && !targets) {
                errors.add("'project-config.publish-targets' must be non-empty when build-docker-image or helm-package-upload is true.")
            }
            ['argo-deploy-targets', 'argo-release-targets'].each { String argoKey ->
                List argoTargets = cfg[argoKey]
                argoTargets?.eachWithIndex { String target, int index ->
                    if (target != null && (!(target ==~ /^[a-z0-9]([-a-z0-9]*[a-z0-9])?$/) || target.length() > 53)) {
                        errors.add("'project-config.${argoKey}[${index}]' must match ^[a-z0-9]([-a-z0-9]*[a-z0-9])?\$ and be at most 53 characters.")
                    }
                }
                if (argoTargets != null && argoTargets.unique(false).size() != argoTargets.size()) {
                    errors.add("'project-config.${argoKey}' must not contain duplicates.")
                }
            }
            List vexRepos = cfg['vex-repos']
            vexRepos?.eachWithIndex { String url, int index ->
                if (url != null && !(url ==~ /^https:\/\/\S+$/)) {
                    errors.add("'project-config.vex-repos[${index}]' must be an https:// URL with no spaces.")
                }
            }
            if (vexRepos != null && vexRepos.unique(false).size() != vexRepos.size()) {
                errors.add("'project-config.vex-repos' must not contain duplicates.")
            }
            if (image != null) {
                if (!(raw['project-config']['docker-image'] instanceof Map) ||
                    !raw['project-config']['docker-image'].containsKey('name')) {
                    image.name = name
                }
                if (steps['build-docker-image'] && image.name != null &&
                    !(image.name ==~ /^[a-z0-9]+([._-][a-z0-9]+)*$/)) {
                    errors.add("'project-config.docker-image.name' must match ^[a-z0-9]+([._-][a-z0-9]+)*\$.")
                }
                ['dockerfile', 'context'].each { String key ->
                    if (image[key] != null && !relativePath(image[key])) {
                        errors.add("'project-config.docker-image.${key}' must be a non-empty path relative to the repo root.")
                    }
                }
                image['build-args']?.eachWithIndex { String entry, int index ->
                    if (entry != null && !(entry ==~ /(?s)^[A-Za-z_][A-Za-z0-9_]*=.*$/)) {
                        errors.add("'project-config.docker-image.build-args[${index}]' must be NAME=VALUE, where NAME matches ^[A-Za-z_][A-Za-z0-9_]*\$.")
                    }
                }
            }
            cfg['helm-overrides']?.eachWithIndex { String path, int index ->
                if (path != null && !relativePath(path)) {
                    errors.add("'project-config.helm-overrides[${index}]' must be a non-empty path relative to charts/.")
                }
            }
            cfg['trivy-image-sources']?.eachWithIndex { String path, int index ->
                if (path != null && (!relativePath(path) ||
                    !(path ==~ /(?!-)(?:(?!\.\/)[A-Za-z0-9_.-]+\/)*[A-Za-z0-9_.-]+\.ya?ml/))) {
                    errors.add("'project-config.trivy-image-sources[${index}]' must be a literal .yaml or .yml path relative to the repo root.")
                }
            }
            String tagPath = cfg['helm-image-tag-path']
            if (tagPath) {
                if (!tagPath.startsWith('.')) {
                    errors.add("'project-config.helm-image-tag-path' must start with '.'.")
                }
                if (!steps['build-docker-image']) {
                    errors.add("'project-config.helm-image-tag-path' requires build-docker-image to be true.")
                }
            }
        }
        if (!errors.empty) {
            throw new IllegalArgumentException(errors.join('\n'))
        }
        cfg
    }

    @NonCPS
    private static Map normalize(Map raw, Map schema, String prefix, List<String> errors) {
        Map result = [:]
        raw.keySet().each { key ->
            if (!schema.containsKey(key)) {
                String text = String.valueOf(key).replace('\n', '\\n').replace('\r', '\\r')
                String path = prefix ? "${prefix}.${text}" : text
                String suggestion = NearestKey.suggest(text, schema.keySet())
                errors.add("Unknown key '${path}'." + (suggestion ? " Did you mean '${suggestion}'?" : ''))
            }
        }
        schema.each { String key, Map spec ->
            String path = prefix ? "${prefix}.${key}" : key
            if (!raw.containsKey(key)) {
                if (spec.required) {
                    errors.add("Missing required key '${path}'.")
                }
                result[key] = spec.type == 'map' && !spec.required ?
                    normalize([:], spec.children, path, errors) : spec.defaultValue
            } else {
                Object value = raw[key]
                if (yamlType(value) != spec.type) {
                    errors.add("Invalid type for '${path}': expected ${spec.type}, found ${yamlType(value)}.")
                    result[key] = null
                } else if (spec.type == 'map') {
                    result[key] = normalize(value as Map, spec.children, path, errors)
                } else if (spec.type == 'list') {
                    result[key] = []
                    value.eachWithIndex { Object item, int index ->
                        if (!(item instanceof String)) {
                            errors.add("Invalid type for '${path}[${index}]': expected string, found ${yamlType(item)}.")
                            result[key].add(null)
                        } else {
                            result[key].add(item)
                            if (spec.choices != null && !spec.choices.contains(item)) {
                                errors.add("Invalid value for '${path}[${index}]': expected one of ${spec.choices.join(', ')}.")
                            }
                        }
                    }
                } else {
                    result[key] = value
                }
            }
        }
        result
    }

    @NonCPS
    private static String yamlType(Object value) {
        if (value == null) { return 'null' }
        if (value instanceof Map) { return 'map' }
        if (value instanceof List) { return 'list' }
        if (value instanceof Boolean) { return 'boolean' }
        if (value instanceof String) { return 'string' }
        if (value instanceof Number) { return 'number' }
        if (value instanceof Date) { return 'timestamp' }
        value.getClass().simpleName
    }

    @NonCPS
    private static boolean relativePath(String path) {
        path.trim() && !path.startsWith('/') && !path.tokenize('/').contains('..')
    }
}
