package dev.raulstechtips.jenkins.helpers

import org.junit.jupiter.api.Test
import static org.junit.jupiter.api.Assertions.*

class VersionCalculatorTest {
    private static final String BRANCH_ERROR = ' must be <type>/<KEY>[-<number>][-text] or renovate/<text>. The type must be feature, bugfix, hotfix or release. The KEY must be one of: DEVSECOPS, SWEALTH. Example: feature/DEVSECOPS-54-argocd-chart.'

    private final VersionCalculator calculator = new VersionCalculator()

    @Test
    void mainVector() {
        assertEquals('1.1.0-main-a1b2c-13', calculator.calculate(
            '1.0.0', [BRANCH_NAME: 'main', BUILD_NUMBER: '13'], [head: 'a1b2c3d']))
    }

    @Test
    void noReleaseStartsAtZeroAndIncreasesMinor() {
        assertEquals('0.1.0-main-a1b2c-1', calculator.calculate(
            '0.0.0', [BRANCH_NAME: 'main', BUILD_NUMBER: '1'], [head: 'a1b2c3d']))
    }

    @Test
    void minorIncreaseResetsPatch() {
        assertEquals('1.3.0-main-a1b2c-2', calculator.calculate(
            '1.2.3', [BRANCH_NAME: 'main', BUILD_NUMBER: '2'], [head: 'a1b2c3d']))
    }

    @Test
    void branchVector() {
        assertEquals('1.3.0-feature-70-e4f5a-3', calculator.calculate(
            '1.2.0', [BRANCH_NAME: 'feature/DEVSECOPS-70-x', BUILD_NUMBER: '3'], [head: 'e4f5a6b']))
    }

    @Test
    void branchWithoutNumberVector() {
        assertEquals('1.3.0-hotfix-e4f5a-3', calculator.calculate(
            '1.2.0', [BRANCH_NAME: 'hotfix/SWEALTH-login-timeout', BUILD_NUMBER: '3'], [head: 'e4f5a6b']))
        assertEquals('1.3.0-hotfix-e4f5a-3', calculator.calculate(
            '1.2.0', [BRANCH_NAME: 'hotfix/SWEALTH', BUILD_NUMBER: '3'], [head: 'e4f5a6b']))
    }

    @Test
    void numberMustBeAWholePart() {
        assertEquals('1.3.0-bugfix-e4f5a-3', calculator.calculate(
            '1.2.0', [BRANCH_NAME: 'bugfix/DEVSECOPS-2fa-fix', BUILD_NUMBER: '3'], [head: 'e4f5a6b']))
    }

    @Test
    void pullRequestVector() {
        assertEquals('1.3.0-bugfix-1-a1b2c-2', calculator.calculate(
            '1.2.0', [BRANCH_NAME: 'PR-1', CHANGE_ID: '1', CHANGE_BRANCH: 'bugfix/SWEALTH-1', BUILD_NUMBER: '2'],
            [head: 'a1b2c3d012345', base: '9f8e7d6012345']))
    }

    @Test
    void renovateBranchNeedsNoProjectKey() {
        assertEquals('1.3.0-renovate-e4f5a-3', calculator.calculate(
            '1.2.0', [BRANCH_NAME: 'renovate/all-non-major', BUILD_NUMBER: '3'], [head: 'e4f5a6b']))
        assertEquals('1.3.0-renovate-a1b2c-2', calculator.calculate(
            '1.2.0', [BRANCH_NAME: 'PR-1', CHANGE_ID: '1', CHANGE_BRANCH: 'renovate/oauth2-proxy-10.x', BUILD_NUMBER: '2'],
            [head: 'a1b2c3d012345']))
    }

    @Test
    void missingPullRequestRevisionVector() {
        def error = assertThrows(IllegalArgumentException) {
            calculator.calculate('1.2.0', [CHANGE_ID: '1', CHANGE_BRANCH: 'bugfix/SWEALTH-1', BUILD_NUMBER: '2'], [:])
        }
        assertEquals('Cannot read the PR head and base commits from the build.', error.message)
    }

    @Test
    void invalidBranchVector() {
        ['wip/test', 'feature/ABC-1', 'feature/devsecops-1', 'feature/DEVSECOPSX-1', 'feature/-1', 'renovate/', 'renovate-x'].each { String name ->
            def error = assertThrows(IllegalArgumentException) {
                calculator.calculate('1.2.0', [BRANCH_NAME: name, BUILD_NUMBER: '2'], [head: 'abcdef0'])
            }
            assertEquals("Branch \"${name}\"${BRANCH_ERROR}".toString(), error.message)
        }
    }

    @Test
    void invalidLatestReleaseVector() {
        def error = assertThrows(IllegalArgumentException) {
            calculator.calculate('1.0', [BRANCH_NAME: 'main', BUILD_NUMBER: '1'], [head: 'abcdef0'])
        }
        assertEquals('Latest release 1.0 must be X.Y.Z', error.message)
    }

    @Test
    void releaseVector() {
        assertEquals('1.3.0', calculator.calculate(null, [:], [:], '1.3.0'))
    }

    @Test
    void acceptsEveryBranchTypeAndProjectKey() {
        ['feature', 'bugfix', 'hotfix', 'release'].each { type ->
            VersionCalculator.PROJECT_KEYS.each { key ->
                assertEquals("0.2.0-${type}-12-abcde-8".toString(), calculator.calculate(
                    '0.1.0', [BRANCH_NAME: "${type}/${key}-12-text".toString(), BUILD_NUMBER: '8'],
                    [head: 'abcdef012345']))
            }
        }
    }

    @Test
    void shortHashReplacesLeadingZeroOfAllDigitHash() {
        assertEquals('o0671', VersionCalculator.shortHash('0067101abc'))
        assertEquals('o1234', VersionCalculator.shortHash('0123456'))
        assertEquals('12345', VersionCalculator.shortHash('1234567'))
        assertEquals('01a2b', VersionCalculator.shortHash('01a2b3c'))
        assertEquals('a1b2c', VersionCalculator.shortHash('a1b2c3d'))
    }

    @Test
    void mainUsesShortHash() {
        assertEquals('1.1.0-main-o0671-13', calculator.calculate(
            '1.0.0', [BRANCH_NAME: 'main', BUILD_NUMBER: '13'], [head: '0067101']))
    }
}
