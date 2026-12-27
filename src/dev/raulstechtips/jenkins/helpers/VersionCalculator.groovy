package dev.raulstechtips.jenkins.helpers

import com.cloudbees.groovy.cps.NonCPS

class VersionCalculator implements Serializable {
    /**
     * The board keys a branch name can use. Add the key of a new board here.
     */
    static final List<String> PROJECT_KEYS = ['DEVSECOPS', 'SWEALTH'].asImmutable()

    /**
     * Calculates the build version from the latest release.
     *
     * The base is the latest release with the minor number increased by one and the patch number
     * set to 0, for example 0.0.0 becomes 0.1.0 and 1.2.3 becomes 1.3.0. A main push returns
     * BASE-main-HEAD5-BUILD. A branch push or a pull request returns BASE-TYPE-NUMBER-HEAD5-BUILD,
     * or BASE-TYPE-HEAD5-BUILD when the branch name has no number. A Renovate branch, renovate/TEXT,
     * has no key and no number, so its version is BASE-renovate-HEAD5-BUILD. HEAD5 comes from
     * shortHash.
     *
     * @param latestRelease the highest X.Y.Z release tag, or 0.0.0 when there is no release
     * @param environment BRANCH_NAME, CHANGE_ID, CHANGE_BRANCH and BUILD_NUMBER
     * @param revision the head commit
     * @param releaseVersion the requested release version, returned unchanged when set
     * @return the version string
     * @throws IllegalArgumentException when latestRelease is not X.Y.Z, the branch name is invalid,
     *     or the pull request head commit is missing
     */
    @NonCPS
    String calculate(String latestRelease, Map environment, Map revision, String releaseVersion = null) {
        if (releaseVersion) {
            return releaseVersion
        }
        SemVer parsed
        try {
            parsed = SemVer.parse(latestRelease)
        } catch (IllegalArgumentException ignored) {
            throw new IllegalArgumentException("Latest release ${latestRelease} must be X.Y.Z".toString())
        }
        String base = parsed.bumpMinor().toString()
        boolean pullRequest = !!environment.CHANGE_ID
        String name = (pullRequest ? environment.CHANGE_BRANCH : environment.BRANCH_NAME) as String
        if (!pullRequest && name == 'main') {
            return "${base}-main-${shortHash(revision.head as String)}-${environment.BUILD_NUMBER}".toString()
        }
        String suffix = 'renovate'
        if (!(name ==~ /renovate\/.+/)) {
            def branch = name =~ ('^(feature|bugfix|hotfix|release)/(?:' + PROJECT_KEYS.join('|') +
                ')(?:-([0-9]+)(?=-|$))?(?:-.*)?$')
            if (!branch.matches()) {
                throw new IllegalArgumentException(
                    ("Branch \"${name}\" must be <type>/<KEY>[-<number>][-text] or renovate/<text>. " +
                        'The type must be feature, bugfix, hotfix or release. ' +
                        "The KEY must be one of: ${PROJECT_KEYS.join(', ')}. Example: feature/DEVSECOPS-54-argocd-chart.").toString())
            }
            suffix = branch.group(2) ? "${branch.group(1)}-${branch.group(2)}".toString() : branch.group(1)
        }
        if (pullRequest && !revision.head) {
            throw new IllegalArgumentException('Cannot read the PR head and base commits from the build.')
        }
        "${base}-${suffix}-${shortHash(revision.head as String)}-${environment.BUILD_NUMBER}".toString()
    }

    /**
     * Returns the first 5 characters of a commit. When they are all digits and start with 0, the
     * first character becomes the letter o, because SemVer does not allow a numeric pre-release
     * part with a leading zero. For example 0123456 becomes o1234 and 01a2b3c stays 01a2b.
     *
     * @param commit the commit hash
     * @return the 5-character hash
     */
    @NonCPS
    static String shortHash(String commit) {
        String hash = commit.take(5)
        hash ==~ /0[0-9]*/ ? 'o' + hash.substring(1) : hash
    }
}
