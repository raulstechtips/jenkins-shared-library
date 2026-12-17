import dev.raulstechtips.jenkins.helpers.InfisicalReleases
import dev.raulstechtips.jenkins.helpers.JenkinsBot

/**
 * Creates the next release/vX.Y.Z branch in raulstechtips/secrets-manager.
 *
 * It lists remote refs and plans the work before downloading history. When there are newer tags,
 * it fetches the previous branch, its upstream tag and the next tag. The push starts the
 * branch build; this step does not wait for that build.
 *
 * It runs in the tools container. Only github.com/raulstechtips/ URLs get the github-app token,
 * through the environment of each git process; upstream is fetched without credentials.
 *
 * @param mode 'next' or 'auto'
 * @return the tag of the new branch in a list, or an empty list if already current
 * @throws error (fails the build) when no release branch exists, mode is unknown, a source branch
 *     has a merge commit, a cherry-pick does not apply, or a push fails
 */
List<String> call(String mode) {
    List<String> created = []
    container('tools') {
        withCredentials([usernamePassword(credentialsId: 'github-app',
            usernameVariable: 'GH_USER', passwordVariable: 'GH_TOKEN')]) {
            withEnv(['WORKDIR=.pipeline/secrets-manager',
                'REPO_URL=https://github.com/raulstechtips/secrets-manager.git',
                'UPSTREAM_URL=https://github.com/Infisical/infisical.git',
                'COMMITTER_NAME=' + JenkinsBot.INFISICAL_RELEASE_NAME,
                'COMMITTER_EMAIL=' + JenkinsBot.INFISICAL_RELEASE_EMAIL]) {
                List<String> tags = sh(script: 'git ls-remote --refs "$UPSTREAM_URL" "refs/tags/v*"',
                    returnStdout: true).readLines().collect { it.split('\t')[1] - 'refs/tags/' }
                List<String> branches = sh(script: InfisicalReleases.FORK_AUTH +
                    'git ls-remote --refs "$REPO_URL" "refs/heads/release/*"',
                    returnStdout: true).readLines().collect { it.split('\t')[1] - 'refs/heads/' }
                Map plan
                try {
                    plan = InfisicalReleases.plan(tags, branches, mode)
                } catch (IllegalArgumentException invalid) {
                    error(invalid.message)
                }
                if (plan.tags.isEmpty()) {
                    echo("No upstream release newer than ${plan.base}.")
                    return
                }
                String tag = plan.tags[0]
                withEnv(['BASE=' + plan.base, 'TAGS=' + tag]) {
                    sh(InfisicalReleases.FORK_AUTH + InfisicalReleases.FETCH_SCRIPT)
                }
                echo("Creating release/${tag} from ${tag} with the commits of release/${plan.base}")
                withEnv(['PREV=' + plan.base, 'TAG=' + tag,
                    'SOURCE=refs/remotes/origin/release/' + plan.base]) {
                    sh(InfisicalReleases.FORK_AUTH + InfisicalReleases.BRANCH_SCRIPT)
                }
                created << tag
            }
        }
    }
    return created
}
