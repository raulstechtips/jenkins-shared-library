package dev.raulstechtips.jenkins.config

import com.cloudbees.groovy.cps.NonCPS

/**
 * Describes the keys, types and defaults allowed in project-pipeline-config.yaml.
 *
 * ConfigValidator reads this tree to check and normalise a parsed config. Each node is a map with a
 * type (string, boolean, list or map) and, where they apply, required, defaultValue, choices (the
 * allowed list values) and children (the keys of a nested map).
 */
class ConfigSchema implements Serializable {
    /**
     * Returns the schema tree for one pipeline type.
     *
     * The root has one required map key, project-config. The java, python and node types also get the
     * build step flag and the build-command key. Any other type value gets the cluster shape.
     *
     * @param type the pipeline type, 'cluster', 'java', 'python' or 'node'
     * @return a new map of key name to node spec, rooted at project-config
     */
    @NonCPS
    static Map tree(String type) {
        Map flags = [:]
        ['helm-test', 'trivy-scan', 'opengrep-scan', 'unit-test',
            'build-docker-image', 'helm-package-upload', 'helm-install',
            'helm-clean-install', 'argo-deploy'].each { String flag ->
            flags[flag] = [type: 'boolean', defaultValue: false]
        }
        // The only flag that is on by default, so repos that do not set it keep the secret scan.
        flags['trivy-secret-scan'] = [type: 'boolean', defaultValue: true]
        if (type in ['java', 'python', 'node']) {
            flags.build = [type: 'boolean', defaultValue: false]
        }
        Map keys = [
            'project-name': [type: 'string', required: true],
            'project-description': [type: 'string', defaultValue: ''],
            'project-namespace': [type: 'string', defaultValue: null],
            'publish-targets': [type: 'list', defaultValue: [], choices: ['ghcr', 'harbor']],
            'test-command': [type: 'string', defaultValue: null],
            // Override paths are relative to charts/, in deployment order.
            'helm-overrides': [type: 'list', defaultValue: []],
            'argo-deploy-targets': [type: 'list', defaultValue: []],
            'argo-release-targets': [type: 'list', defaultValue: []],
            'argo-all-chart-sources': [type: 'boolean', defaultValue: false],
            'secobserve-url': [type: 'string', defaultValue: 'https://sec.prod.raulstechtips.dev'],
            'secobserve-credentials-id': [type: 'string', defaultValue: 'jenkins-secobserve'],
            'security-gate-fail': [type: 'boolean', defaultValue: false],
            // Extra Trivy VEX repository URLs, tried before the global list in trivy-vex-repos.yaml.
            'vex-repos': [type: 'list', defaultValue: []],
            // Literal YAML file paths relative to the repo root.
            'trivy-image-sources': [type: 'list', defaultValue: []],
            'helm-image-tag-path': [type: 'string', defaultValue: ''],
            'docker-image': [type: 'map', children: [
                name: [type: 'string', defaultValue: null],
                dockerfile: [type: 'string', defaultValue: 'Dockerfile'],
                context: [type: 'string', defaultValue: '.'],
                // NAME=VALUE entries for Kaniko --build-arg; BuildArgs fills the placeholders.
                'build-args': [type: 'list', defaultValue: []]
            ]],
            'pipeline-steps': [type: 'map', children: flags]
        ]
        if (type in ['java', 'python', 'node']) {
            keys['build-command'] = [type: 'string', defaultValue: null]
        }
        ['project-config': [type: 'map', required: true, children: keys]]
    }
}
