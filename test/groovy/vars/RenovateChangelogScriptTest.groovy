package vars

import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

import java.util.concurrent.TimeUnit

import static org.junit.jupiter.api.Assertions.*

// Runs the real script. A git stub serves main.md as origin/main:CHANGELOG.md, because the Jenkins
// jdk container has no git.
class RenovateChangelogScriptTest {
    private static final String HEADER = '# Changelog\n\n## [Unreleased]\n\n'
    private static final String RELEASED = '## [1.0.0] - 2026-12-12\n\n### Changed\n\n- Old entry\n\n[Unreleased]: https://example.invalid\n'
    private static final String HELM = 'helmv3\thelm\toauth2-proxy\t8.5.0\t8.5.1\n'
    private static final String BLOCK = '- Dependency updates\n  - Upgrade the `oauth2-proxy` chart from `8.5.0` to `8.5.1`.\n'

    @TempDir
    public File directory

    @BeforeEach
    void setUp() {
        File git = new File(directory, 'bin/git')
        git.parentFile.mkdirs()
        git.text = '''#!/bin/sh
case "$1" in
  rev-parse) exit 0 ;;
  cat-file) test -f "$MAIN" ;;
  show) cat "$MAIN" ;;
  *) exit 64 ;;
esac
'''
        assertTrue(git.setExecutable(true))
    }

    private Map run(String main, String updates) {
        File mainFile = new File(directory, 'main.md')
        if (main != null) {
            mainFile.text = main
        }
        File data = new File(directory, 'updates.tsv')
        data.text = updates
        File output = new File(directory, 'output')
        ProcessBuilder builder = new ProcessBuilder('/bin/sh',
            new File('resources/dev/raulstechtips/jenkins/renovate/changelog.sh').absolutePath)
        builder.directory(directory)
        builder.environment().put('PATH', new File(directory, 'bin').path + ':' + System.getenv('PATH'))
        builder.environment().put('MAIN', mainFile.path)
        builder.environment().put('RENOVATE_POST_UPGRADE_COMMAND_DATA_FILE', data.path)
        builder.redirectErrorStream(true)
        builder.redirectOutput(output)
        Process process = builder.start()
        if (!process.waitFor(10, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            fail('changelog script timed out')
        }
        [exit: process.exitValue(), output: output.text]
    }

    private String changelog(String main, String updates) {
        Map result = run(main, updates)
        assertEquals(0, result.exit, result.output)
        new File(directory, 'CHANGELOG.md').text
    }

    @Test
    void groupsEveryUpdateOfTheBranchInOneBlock() {
        String updates = HELM +
            'custom.regex\tdocker\taquasec/trivy\t0.77.0\t0.78.0\n' +
            'pep621\tpypi\thttpx\t0.28.0\t0.28.1\n' +
            'pep621\tpypi\thttpx\t0.28.0\t0.28.1\n'
        assertEquals(HEADER + '### Added\n\n### Changed\n\n' + BLOCK +
            '  - Upgrade the `aquasec/trivy` image from `0.77.0` to `0.78.0`.\n' +
            '  - Upgrade `httpx` from `0.28.0` to `0.28.1`.\n\n### Fixed\n\n' + RELEASED,
            changelog(HEADER + '### Added\n\n### Changed\n\n### Fixed\n\n' + RELEASED, updates))
    }

    @Test
    void newBlockGoesAboveTheEntriesOfMainAndKeepsThem() {
        String existing = '- Dependency updates\n  - Upgrade `httpx` from `0.27.0` to `0.28.0`.\n\n- Hotfix: Something.\n\n'
        assertEquals(HEADER + '### Changed\n\n' + BLOCK + '\n' + existing + RELEASED,
            changelog(HEADER + '### Changed\n' + existing + RELEASED, HELM))
    }

    @Test
    void secondRunReplacesTheBlockOfTheBranch() {
        String main = HEADER + '### Changed\n\n' + RELEASED
        changelog(main, HELM)
        assertEquals(HEADER + '### Changed\n\n' + BLOCK.replace('8.5.1', '8.5.2') + '\n' + RELEASED,
            changelog(main, HELM.replace('8.5.1', '8.5.2')))
    }

    @Test
    void missingChangedHeadingIsAddedAfterAdded() {
        assertEquals(HEADER + '### Added\n\n- New\n\n### Changed\n\n' + BLOCK + '\n### Fixed\n\n- Bug\n\n' + RELEASED,
            changelog(HEADER + '### Added\n\n- New\n\n### Fixed\n\n- Bug\n\n' + RELEASED, HELM))
        assertEquals(HEADER + '### Changed\n\n' + BLOCK + '\n' + RELEASED, changelog(HEADER + RELEASED, HELM))
        assertEquals(HEADER + '### Changed\n\n' + BLOCK, changelog(HEADER, HELM))
    }

    @Test
    void missingUnreleasedHeadingFails() {
        Map result = run('# Changelog\n\n' + RELEASED, HELM)
        assertNotEquals(0, result.exit)
        assertTrue(result.output.contains('no "## [Unreleased]" heading'), result.output)
        assertFalse(new File(directory, 'CHANGELOG.md').exists())
    }

    @Test
    void repositoryWithoutAChangelogGetsNone() {
        assertEquals(0, run(null, HELM).exit)
        assertFalse(new File(directory, 'CHANGELOG.md').exists())
    }
}
