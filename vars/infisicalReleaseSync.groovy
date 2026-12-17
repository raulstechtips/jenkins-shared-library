import dev.raulstechtips.jenkins.helpers.InfisicalReleases
import dev.raulstechtips.jenkins.helpers.JenkinsBot

/**
 * Creates the missing release/vX.Y.Z branches in raulstechtips/secrets-manager.
 *
 * It lists remote refs and plans the work before downloading history. When there are newer tags,
 * it fetches the previous branch, its upstream tag and the selected tags. For each tag it runs
 * InfisicalReleases.BRANCH_SCRIPT, which cuts the branch from the tag, cherry-picks the commits of
 * the previous release branch after its tag, and pushes. The next tag starts from the branch just
 * created. Each push starts the build of that branch; this step does not wait for builds.
 *
 * It runs in the tools container. Only github.com/raulstechtips/ URLs get the github-app token,
 * through the environment of each git process; upstream is fetched without credentials.
 *
 * @param mode 'next' for one branch, or 'all' for every missing branch
 * @return the tags whose branches were created, oldest first
 * @throws error (fails the build) when no release branch exists, mode is unknown, a source branch
 *     has a merge commit, a cherry-pick does not apply, or a push fails. Branches created before the
 *     failure stay.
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
                withEnv(['BASE=' + plan.base, 'TAGS=' + plan.tags.join(' ')]) {
                    sh(InfisicalReleases.FORK_AUTH + InfisicalReleases.FETCH_SCRIPT)
                }
                String previous = plan.base
                plan.tags.each { String tag ->
                    echo("Creating release/${tag} from ${tag} with the commits of release/${previous}")
                    withEnv(['PREV=' + previous, 'TAG=' + tag,
                        'SOURCE=refs/remotes/origin/release/' + previous]) {
                        sh(InfisicalReleases.FORK_AUTH + InfisicalReleases.BRANCH_SCRIPT)
                    }
                    created << tag
                    previous = tag
                }
            }
        }
    }
    return created
}
