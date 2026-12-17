package dev.raulstechtips.jenkins.helpers

import dev.raulstechtips.jenkins.config.ConfigSchema
import org.junit.jupiter.api.Test
import org.yaml.snakeyaml.Yaml

import static org.junit.jupiter.api.Assertions.*

class ConfigValidatorTest {
    private Object fixture(String name) {
        getClass().getResourceAsStream("/fixtures/config/${name}.yaml").withCloseable {
            new Yaml().load(it)
        }
    }

    private Map valid(String name, String type) {
        Object raw = fixture(name)
        Map cfg = ConfigValidator.validate(raw, type)
        Set expected = ['project-name', 'project-description', 'project-namespace',
            'publish-targets', 'test-command', 'helm-overrides', 'argo-deploy-targets', 'argo-release-targets', 'argo-all-chart-sources', 'secobserve-url',
            'secobserve-credentials-id', 'security-gate-fail', 'vex-repos', 'trivy-image-sources',
            'helm-image-tag-path', 'docker-image', 'pipeline-steps'] as Set
        if (type in ['java', 'python', 'node']) {
            expected.add('build-command')
        }
        assertEquals(expected, cfg.keySet())
        assertEquals(['name', 'dockerfile', 'context', 'build-args'] as Set, cfg['docker-image'].keySet())
        assertEquals([], cfg['vex-repos'])
        assertEquals([], cfg['trivy-image-sources'])
        assertEquals([], cfg['docker-image']['build-args'])
        Set flags = ['helm-test', 'trivy-scan', 'opengrep-scan', 'unit-test',
            'build-docker-image', 'helm-package-upload', 'helm-install',
            'helm-clean-install', 'argo-deploy', 'trivy-secret-scan', 'sonarqube'] as Set
        if (type in ['java', 'python', 'node']) {
            flags.add('build')
        }
        assertEquals(flags, cfg['pipeline-steps'].keySet())
        assertTrue(cfg['pipeline-steps'].values().every { it instanceof Boolean })
        assertTrue(cfg['pipeline-steps']['trivy-secret-scan'])
        assertTrue(cfg['pipeline-steps'].sonarqube)
        assertNotSame(raw['project-config'], cfg)
        cfg
    }

    private String invalid(String name, String path, String type = 'cluster') {
        def ex = assertThrows(IllegalArgumentException) {
            ConfigValidator.validate(fixture(name), type)
        }
        assertTrue(ex.message.contains(path), ex.message)
        ex.message
    }

    @Test void argocdExampleIsValidAndNormalized() { valid('argocd', 'cluster') }
    @Test void jenkinsExampleIsValidAndNormalized() { valid('jenkins', 'cluster') }
    @Test void libraryExampleIsValidAndNormalized() { valid('jenkins-shared-library', 'java') }
    @Test void backendExampleIsValidAndNormalized() {
        Map cfg = valid('serenewealth-backend-service', 'python')
        assertEquals('bash scripts/build-image-context.sh', cfg['build-command'])
        assertTrue(cfg['pipeline-steps'].build)
    }
    @Test void frontEndExampleIsValidAndNormalized() {
        Map cfg = valid('serenewealth-front-end', 'node')
        assertEquals('pnpm install --frozen-lockfile --ignore-scripts && pnpm build', cfg['build-command'])
        assertEquals(['overrides.yaml'], cfg['helm-overrides'])
    }
    @Test void pythonAndNodeBuildNeedCommand() {
        ['python', 'node'].each { String type -> invalid('build-without-command', 'project-config.build-command', type) }
    }
    @Test void suggestsNearestFlagForTypo() {
        assertEquals("Unknown key 'project-config.pipeline-steps.trivy-scna'. Did you mean 'trivy-scan'?",
            invalid('unknown-flag', 'project-config.pipeline-steps.trivy-scna'))
    }
    @Test void quotedTrueIsNotBoolean() {
        String message = invalid('quoted-true', 'project-config.pipeline-steps.helm-test')
        assertTrue(message.contains('boolean'), message)
        assertTrue(message.contains('string'), message)
    }
    @Test void projectNameIsRequired() { invalid('missing-project-name', 'project-config.project-name') }
    @Test void installNeedsNamespace() { invalid('install-without-namespace', 'project-config.project-namespace') }
    @Test void unitTestNeedsCommand() { invalid('unit-test-without-command', 'project-config.test-command') }
    @Test void clusterRejectsBuildFlag() { invalid('cluster-build', 'project-config.pipeline-steps.build') }
    @Test void tagPathNeedsImageBuild() { invalid('tag-without-image', 'project-config.helm-image-tag-path') }
    @Test void targetsMustBeUnique() { invalid('duplicate-targets', 'project-config.publish-targets') }
    @Test void vexReposMustBeUniqueHttpsUrls() {
        String url = 'https://github.com/rancher/vexhub'
        Map cfg = ConfigValidator.validate(['project-config': ['project-name': 'demo', 'vex-repos': [url]]], 'cluster')
        assertEquals([url], cfg['vex-repos'])
        def ex = assertThrows(IllegalArgumentException) {
            ConfigValidator.validate(['project-config': ['project-name': 'demo',
                'vex-repos': ['http://example.com/vex', 'https://a b', url, url]]], 'cluster')
        }
        assertEquals(["'project-config.vex-repos[0]' must be an https:// URL with no spaces.",
            "'project-config.vex-repos[1]' must be an https:// URL with no spaces.",
            "'project-config.vex-repos' must not contain duplicates."], ex.message.readLines())
    }
    @Test void chartPublishNeedsTargets() { invalid('chart-without-targets', 'project-config.publish-targets') }
    @Test void rejectsRemovedTrivySeverityPolicy() { invalid('trivy-severity', 'project-config.trivy-fail-on') }
    @Test void collectsEveryErrorOnSeparateLines() {
        String message = invalid('two-errors', 'project-config.project-name')
        assertTrue(message.contains('project-config.pipeline-steps.helm-test'), message)
        assertEquals(2, message.readLines().size())
    }

    @Test void rejectsUnknownRootKey() { invalid('unknown-root', 'project-confgi') }
    @Test void rejectsUnknownProjectKey() { invalid('unknown-project-key', 'project-config.project-nam') }
    @Test void rejectsUnknownDockerKey() { invalid('unknown-docker-key', 'project-config.docker-image.dockerfil') }
    @Test void omitsSuggestionBeyondThreeEdits() {
        assertFalse(invalid('distant-key', 'project-config.unrecognizable').contains('Did you mean'))
    }
    @Test void rootKeyIsRequired() { invalid('missing-root', 'project-config') }
    @Test void projectNameMustMatchPattern() { invalid('invalid-name', 'project-config.project-name') }
    @Test void projectNameHasHelmLengthLimit() { invalid('long-name', 'project-config.project-name') }
    @Test void namespaceMustMatchPattern() { invalid('invalid-namespace', 'project-config.project-namespace') }
    @Test void targetsMustBeKnown() { invalid('unknown-target', 'project-config.publish-targets') }
    @Test void imagePublishNeedsTargets() { invalid('image-without-targets', 'project-config.publish-targets') }
    @Test void cleanInstallNeedsNamespace() { invalid('clean-without-namespace', 'project-config.project-namespace') }
    @Test void javaBuildNeedsCommand() { invalid('build-without-command', 'project-config.build-command', 'java') }
    @Test void clusterRejectsBuildCommand() { invalid('cluster-build-command', 'project-config.build-command') }
    @Test void rejectsRemovedOpengrepSeverityPolicy() { invalid('opengrep-severity', 'project-config.opengrep-fail-on') }

    @Test void gateIsAdvisoryByDefaultAndAllowsAnExplicitStrictOverride() {
        Map project = ['project-name': 'demo']
        Map defaults = ConfigValidator.validate(['project-config': project], 'cluster')
        assertEquals(false, defaults['security-gate-fail'])
        assertEquals('https://sec.prod.raulstechtips.dev', defaults['secobserve-url'])
        assertEquals('jenkins-secobserve', defaults['secobserve-credentials-id'])

        Map strict = ConfigValidator.validate(['project-config': project + [
            'security-gate-fail': true,
            'secobserve-url': 'https://security.example.test',
            'secobserve-credentials-id': 'custom-security'
        ]], 'cluster')
        assertEquals(true, strict['security-gate-fail'])
        assertEquals('https://security.example.test', strict['secobserve-url'])
        assertEquals('custom-security', strict['secobserve-credentials-id'])
        assertThrows(IllegalArgumentException) {
            ConfigValidator.validate(['project-config': project + [
                'security-gate-fail': 'false'
            ]], 'cluster')
        }
    }
    @Test void enabledImageNameMustMatchPattern() { invalid('invalid-image-name', 'project-config.docker-image.name') }
    @Test void disabledImageNameDoesNotApplyPattern() {
        Map cfg = ConfigValidator.validate(['project-config': ['project-name': 'demo',
            'docker-image': [name: 'Ignored/WHEN-disabled']]], 'cluster')
        assertEquals('Ignored/WHEN-disabled', cfg['docker-image'].name)
    }
    @Test void tagPathMustStartWithDot() { invalid('invalid-tag-path', 'project-config.helm-image-tag-path') }
    @Test void overridePathsMustBeRelative() { invalid('absolute-override', 'project-config.helm-overrides') }
    @Test void overridePathsStayInsideCharts() {
        ['', '  ', '../overrides.yaml', 'ci/../../overrides.yaml'].each { String path ->
            assertThrows(IllegalArgumentException) {
                ConfigValidator.validate(['project-config': ['project-name': 'demo',
                    'helm-overrides': [path]]], 'cluster')
            }
        }
    }
    @Test void acceptsLiteralTrivyImageSourcesInOrder() {
        List<String> paths = ['compose.yaml', '.ci/image_sources/app-1.2.yml']
        Map cfg = ConfigValidator.validate(['project-config': ['project-name': 'demo',
            'trivy-image-sources': paths]], 'cluster')
        assertEquals(paths, cfg['trivy-image-sources'])
    }
    @Test void rejectsUnsafeOrNonYamlTrivyImageSourcesByIndex() {
        List<String> paths = ['', '/compose.yaml', 'C:/compose.yaml', 'ci\\compose.yaml',
            '../compose.yml', 'ci/../compose.yaml', './compose.yaml', 'ci//compose.yaml',
            '-compose.yaml', 'ci/*.yml', 'ci/[ab].yaml', 'ci/has space.yaml', 'ci/a\nb.yaml',
            'ci/a;b.yaml', 'ci/${FILE}.yaml', 'compose.json', 'compose.YAML', 'compose.yaml.bak']
        def ex = assertThrows(IllegalArgumentException) {
            ConfigValidator.validate(['project-config': ['project-name': 'demo',
                'trivy-image-sources': ['compose.yaml'] + paths]], 'cluster')
        }
        assertEquals((1..paths.size()).collect { "'project-config.trivy-image-sources[${it}]'".toString() },
            ex.message.readLines().collect { it.split(' ', 2)[0] })
    }
    @Test void trivyImageSourcesMustBeAListOfStrings() {
        def scalar = assertThrows(IllegalArgumentException) {
            ConfigValidator.validate(['project-config': ['project-name': 'demo',
                'trivy-image-sources': 'compose.yaml']], 'cluster')
        }
        assertTrue(scalar.message.contains("'project-config.trivy-image-sources': expected list, found string"))
        def items = assertThrows(IllegalArgumentException) {
            ConfigValidator.validate(['project-config': ['project-name': 'demo',
                'trivy-image-sources': ['compose.yaml', 7, null, [path: 'other.yml']]]], 'cluster')
        }
        assertEquals(['number', 'null', 'map'].withIndex().collect { String type, int index ->
            "Invalid type for 'project-config.trivy-image-sources[${index + 1}]': expected string, found ${type}.".toString()
        }, items.message.readLines())
    }
    @Test void buildArgsAcceptNameValueEntries() {
        Map cfg = ConfigValidator.validate(['project-config': ['project-name': 'example',
            'docker-image': ['build-args': ['VERSION=${VERSION}', 'EMPTY=', 'URL=a=b']]]], 'cluster')
        assertEquals(['VERSION=${VERSION}', 'EMPTY=', 'URL=a=b'], cfg['docker-image']['build-args'])
    }
    @Test void buildArgsNeedValidName() {
        ['NO_EQUALS', '=value', '1NAME=value', 'BAD-NAME=value'].each { String entry ->
            def failure = assertThrows(IllegalArgumentException) {
                ConfigValidator.validate(['project-config': ['project-name': 'example',
                    'docker-image': ['build-args': [entry]]]], 'cluster')
            }
            assertTrue(failure.message.contains("'project-config.docker-image.build-args[0]' must be NAME=VALUE"), entry)
        }
    }
    @Test void dockerfileMustBeRelative() { invalid('absolute-dockerfile', 'project-config.docker-image.dockerfile') }
    @Test void contextMustStayUnderRepositoryRoot() { invalid('parent-context', 'project-config.docker-image.context') }
    @Test void emptyRequiredCommandIsRejected() { invalid('empty-command', 'project-config.test-command') }

    @Test void malformedRootIsNotMap() { invalid('root-list', 'root') }
    @Test void malformedProjectConfigIsList() { invalid('project-list', 'project-config') }
    @Test void malformedPipelineStepsIsString() { invalid('steps-string', 'project-config.pipeline-steps') }
    @Test void malformedEmptyFile() { invalid('empty', 'root') }
    @Test void malformedNullValuesAreRejected() {
        String message = invalid('null-values', 'project-config.project-name')
        assertTrue(message.contains('project-config.pipeline-steps'), message)
        assertTrue(message.contains('null'), message)
    }
    @Test void wrongStringTypeNamesExpectedAndFoundTypes() {
        String message = invalid('name-number', 'project-config.project-name')
        assertTrue(message.contains('string'), message)
        assertTrue(message.contains('number'), message)
    }
    @Test void listMustBeList() { invalid('targets-string', 'project-config.publish-targets') }
    @Test void dockerImageMustBeMap() { invalid('docker-list', 'project-config.docker-image') }
    @Test void listItemsMustBeStrings() { invalid('override-number', 'project-config.helm-overrides[0]') }
    @Test void allOptionalScalarTypesAreChecked() {
        ['project-description', 'project-namespace', 'test-command', 'helm-image-tag-path'].each { key ->
            def ex = assertThrows(IllegalArgumentException) {
                ConfigValidator.validate(['project-config': ['project-name': 'demo', (key): false]], 'cluster')
            }
            assertTrue(ex.message.contains("project-config.${key}"), ex.message)
        }
    }
    @Test void everySuppliedNullIsRejectedRatherThanDefaulted() {
        ConfigSchema.tree('java')['project-config'].children.keySet().each { String key ->
            def ex = assertThrows(IllegalArgumentException) {
                ConfigValidator.validate(['project-config': ['project-name': 'demo', (key): null]], 'java')
            }
            assertTrue(ex.message.contains("project-config.${key}"), ex.message)
            assertTrue(ex.message.contains('found null'), ex.message)
        }
    }
    @Test void malformedNestedNullValuesNeverCauseNullPointerExceptions() {
        ['docker-image': ['name', 'dockerfile', 'context'], 'pipeline-steps': ['helm-test']].each { key, fields ->
            fields.each { field ->
                def ex = assertThrows(IllegalArgumentException) {
                    ConfigValidator.validate(['project-config': ['project-name': 'demo', (key): [(field): null]]], 'java')
                }
                assertTrue(ex.message.contains("project-config.${key}.${field}"), ex.message)
            }
        }
    }
    @Test void listEnumsRejectNonStringItems() {
        ['publish-targets'].each { String key ->
            def ex = assertThrows(IllegalArgumentException) {
                ConfigValidator.validate(['project-config': ['project-name': 'demo', (key): [true]]], 'cluster')
            }
            assertTrue(ex.message.contains("project-config.${key}[0]"), ex.message)
            assertTrue(ex.message.contains('found boolean'), ex.message)
        }
    }
    @Test void acceptsEveryEnumAndPreservesOverrideOrder() {
        Map cfg = ConfigValidator.validate(['project-config': [
            'project-name': 'a',
            'project-namespace': 'ns-1',
            'publish-targets': ['ghcr', 'harbor'],
            'helm-overrides': ['overrides.yaml', 'ci/all-on-values.yaml'],
            'test-command': './test.sh',
            'build-command': './build.sh',
            'helm-image-tag-path': '.image.tag',
            'pipeline-steps': ['helm-install': true, 'helm-clean-install': true,
                'unit-test': true, build: true, 'build-docker-image': true, 'helm-package-upload': true]
        ]], 'java')
        assertEquals(['overrides.yaml', 'ci/all-on-values.yaml'], cfg['helm-overrides'])
        assertEquals(['ghcr', 'harbor'], cfg['publish-targets'])
    }
    @Test void acceptsArgoDeployTargetsInOrder() {
        Map cfg = ConfigValidator.validate(['project-config': ['project-name': 'gha-runners',
            'argo-deploy-targets': ['gha-runners', 'gha-runners-packer', 'a' * 53]]], 'cluster')
        assertEquals(['gha-runners', 'gha-runners-packer', 'a' * 53], cfg['argo-deploy-targets'])
    }
    @Test void argoDeployTargetsMustUseProjectNameFormat() {
        ['Gha_Runners', '-gha', 'a' * 54, ''].each { String target ->
            def ex = assertThrows(IllegalArgumentException) {
                ConfigValidator.validate(['project-config': ['project-name': 'demo',
                    'argo-deploy-targets': ['ok', target]]], 'cluster')
            }
            assertEquals("'project-config.argo-deploy-targets[1]' must match ^[a-z0-9]([-a-z0-9]*[a-z0-9])?\$ and be at most 53 characters.",
                ex.message)
        }
    }
    @Test void argoDeployTargetsMustBeUnique() {
        def ex = assertThrows(IllegalArgumentException) {
            ConfigValidator.validate(['project-config': ['project-name': 'demo',
                'argo-deploy-targets': ['gha-runners', 'gha-runners']]], 'cluster')
        }
        assertEquals("'project-config.argo-deploy-targets' must not contain duplicates.", ex.message)
    }
    @Test void acceptsArgoReleaseTargetsInOrder() {
        Map cfg = ConfigValidator.validate(['project-config': ['project-name': 'infisical',
            'argo-release-targets': ['infisical', 'infisical-gateway']]], 'cluster')
        assertEquals(['infisical', 'infisical-gateway'], cfg['argo-release-targets'])
    }
    @Test void argoReleaseTargetsMustUseProjectNameFormat() {
        def ex = assertThrows(IllegalArgumentException) {
            ConfigValidator.validate(['project-config': ['project-name': 'demo',
                'argo-release-targets': ['ok', 'Bad_Name']]], 'cluster')
        }
        assertEquals("'project-config.argo-release-targets[1]' must match ^[a-z0-9]([-a-z0-9]*[a-z0-9])?\$ and be at most 53 characters.",
            ex.message)
    }
    @Test void argoReleaseTargetsMustBeUnique() {
        def ex = assertThrows(IllegalArgumentException) {
            ConfigValidator.validate(['project-config': ['project-name': 'demo',
                'argo-release-targets': ['harbor', 'harbor']]], 'cluster')
        }
        assertEquals("'project-config.argo-release-targets' must not contain duplicates.", ex.message)
    }
    @Test void argoDeployTargetsMustBeAListOfStrings() {
        invalid('argo-targets-string', 'project-config.argo-deploy-targets')
        def ex = assertThrows(IllegalArgumentException) {
            ConfigValidator.validate(['project-config': ['project-name': 'demo', 'argo-deploy-targets': [true]]], 'cluster')
        }
        assertTrue(ex.message.contains('project-config.argo-deploy-targets[0]'), ex.message)
    }
    @Test void acceptsMaximumProjectNameLength() {
        assertEquals('a' * 53, ConfigValidator.validate(['project-config': ['project-name': 'a' * 53]], 'cluster')['project-name'])
    }
    @Test void allDockerScalarTypesAreChecked() {
        ['name', 'dockerfile', 'context'].each { key ->
            def ex = assertThrows(IllegalArgumentException) {
                ConfigValidator.validate(['project-config': ['project-name': 'demo',
                    'docker-image': [(key): []]]], 'cluster')
            }
            assertTrue(ex.message.contains("project-config.docker-image.${key}"), ex.message)
        }
    }
    @Test void defaultsAreCompleteAndIndependentOfInputsAndOtherCalls() {
        Map raw = ['project-config': ['project-name': 'demo', 'publish-targets': ['ghcr'],
            'docker-image': [context: 'image'], 'pipeline-steps': ['trivy-scan': true]]]
        Map cfg = ConfigValidator.validate(raw, 'java')
        assertEquals('', cfg['project-description'])
        assertNull(cfg['project-namespace'])
        assertNull(cfg['test-command'])
        assertNull(cfg['build-command'])
        assertEquals([], cfg['helm-overrides'])
        assertEquals([], cfg['argo-deploy-targets'])
        assertEquals([], cfg['argo-release-targets'])
        assertEquals(false, cfg['argo-all-chart-sources'])
        assertEquals(false, cfg['security-gate-fail'])
        assertEquals('https://sec.prod.raulstechtips.dev', cfg['secobserve-url'])
        assertEquals('jenkins-secobserve', cfg['secobserve-credentials-id'])
        assertEquals('', cfg['helm-image-tag-path'])
        assertEquals([name: 'demo', dockerfile: 'Dockerfile', context: 'image', 'build-args': []], cfg['docker-image'])
        assertEquals(false, cfg['pipeline-steps'].build)
        cfg['publish-targets'].add('harbor')
        cfg['docker-image'].context = 'changed'
        cfg['pipeline-steps']['trivy-scan'] = false
        cfg['helm-overrides'].add('values.yaml')
        assertEquals(['ghcr'], raw['project-config']['publish-targets'])
        assertEquals('image', raw['project-config']['docker-image'].context)
        assertTrue(raw['project-config']['pipeline-steps']['trivy-scan'])
        assertEquals([], ConfigValidator.validate(['project-config': ['project-name': 'next']], 'java')['helm-overrides'])
    }
    @Test void nearestKeyUsesSmallestDistanceAndThreshold() {
        assertEquals('trivy-scan', NearestKey.suggest('trivy-scna', ['unit-test', 'trivy-scan']))
        assertNull(NearestKey.suggest('zzzzzzzzzz', ['unit-test', 'trivy-scan']))
        assertEquals('abc', NearestKey.suggest('abcdef', ['abc']))
        assertNull(NearestKey.suggest('abcdefg', ['abc']))
    }
    @Test void unsupportedPipelineTypeIsClearError() {
        def ex = assertThrows(IllegalArgumentException) {
            ConfigValidator.validate(['project-config': ['project-name': 'demo']], 'ruby')
        }
        assertTrue(ex.message.contains('type'), ex.message)
    }
}
