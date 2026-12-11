/**
 * Reads the RELEASE_VERSION and RELEASE_NOTES parameters of a repository pipeline and checks that
 * the build may release.
 *
 * A release run is allowed only on the main job, not on a pull request, and only when the
 * platform-operations job Jobs/release started the build. That job calculates the version and
 * passes both parameters. The notes are returned only in a release run.
 *
 * @return a map with version (X.Y.Z, or empty when this is not a release run) and notes (the
 *     RELEASE_NOTES text, or empty)
 * @throws error (fails the build) when RELEASE_VERSION is set on a branch other than main, on a
 *     pull request, or in a build that Jobs/release did not start
 */
Map call() {
    String version = params.RELEASE_VERSION ?: ''
    if (!version) {
        return [version: '', notes: '']
    }
    if (env.BRANCH_NAME != 'main' || env.CHANGE_ID) {
        error('RELEASE_VERSION is only allowed on the main job.')
    }
    boolean fromReleaseJob = false
    // The class-name filter excludes subclasses such as Pipeline's BuildUpstreamCause.
    for (Map cause : currentBuild.getBuildCauses()) {
        if (cause.upstreamProject == 'Jobs/release') {
            fromReleaseJob = true
        }
    }
    if (!fromReleaseJob) {
        error('A release must be started from the platform-operations job Jobs/release.')
    }
    [version: version, notes: (params.RELEASE_NOTES ?: '') as String]
}
