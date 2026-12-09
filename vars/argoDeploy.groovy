/**
 * Sets this build's chart version in the project's Argo CD apps in cluster-config.
 *
 * A main build uses argo-deploy-targets and the files argo/dev/NAME.yaml. A release run (cfg.releaseVersion
 * set) uses argo-release-targets and the files argo/prod/NAME.yaml. There is no default target: when the
 * list is empty, the step logs one line and does nothing.
 *
 * In the tools container, with the github-app credentials, it clones cluster-config main into
 * .pipeline/cluster-config. Then it checks every target file: the file must exist and have exactly one
 * source whose chart is the name in charts/Chart.yaml. When argo-all-chart-sources is true, the file must
 * have at least one such source, and the step updates all of them. A target that fails this check is a bad target. The
 * step skips it, updates the other targets, and at the end marks the stage UNSTABLE with one warning that
 * lists every bad target. The build result stays SUCCESS. A target whose file already has cfg.version is
 * skipped.
 *
 * dev: for each other target, in list order, it sets that source's targetRevision to cfg.version and
 * commits only that file as the Jenkins bot, with the message "deploy(NAME): dev VERSION". Then it pushes
 * all commits to main in one push. When main moved and the push is rejected, it fetches main again, makes
 * the commits again and pushes, up to 3 attempts. No pull request is opened.
 *
 * prod: for each other target, in list order, it makes the branch release/PROJECT-TARGET-VERSION (project-name,
 * target name, version) from the cloned main, commits the same one-line change with the message "deploy(NAME): prod VERSION", pushes the
 * branch and opens a pull request to main. It never pushes to main and never merges.
 *
 * @param cfg the loaded config. Reads project-name, argo-deploy-targets, argo-release-targets,
 *     argo-all-chart-sources, releaseVersion and version.
 * @throws error (fails the build) when an edit does not change exactly the expected lines, when the dev push fails
 *     3 times, when a prod branch push or pull request fails, or when a git, yq or curl command fails
 */
def call(Map cfg) {
    boolean release = cfg.releaseVersion as boolean
    String key = release ? 'argo-release-targets' : 'argo-deploy-targets'
    String stage = release ? 'prod' : 'dev'
    List<String> targets = cfg[key] ?: []
    if (!targets) {
        echo "${key} is empty. No Argo target to update."
        return
    }
    String chart = readYaml(file: 'charts/Chart.yaml').name
    String version = cfg.version
    boolean allSources = cfg['argo-all-chart-sources'] as boolean
    List<String> warnings = []
    container('tools') {
        withEnv(["CHART=${chart}", "VERSION=${version}"]) {
            sh 'mkdir -p .pipeline\nrm -rf .pipeline/cluster-config'
            withCredentials([usernamePassword(credentialsId: 'github-app',
                usernameVariable: 'GH_USER', passwordVariable: 'GH_TOKEN')]) {
                sh '''set +x
set -eu
git clone --depth 1 --branch main "https://x-access-token:$GH_TOKEN@github.com/raulstechtips/cluster-config.git" .pipeline/cluster-config
git -C .pipeline/cluster-config remote set-url origin https://github.com/raulstechtips/cluster-config.git
'''
            }
            dir('.pipeline/cluster-config') {
                List<String> pending = []
                Map<String, Integer> changes = [:]
                for (String target : targets) {
                    String file = "argo/${stage}/${target}.yaml"
                    if (!fileExists(file)) {
                        warnings.add("${file} is missing".toString())
                        continue
                    }
                    String revision
                    withEnv(["FILE=${file}"]) {
                        revision = sh(script: '''yq '(.spec.sources[] | select(.chart == strenv(CHART))).targetRevision' "$FILE"''',
                            returnStdout: true).trim()
                    }
                    List<String> revisions = revision ? (revision.split('\n') as List<String>) : []
                    int outdated = 0
                    for (String current : revisions) {
                        if (current.trim() != version) {
                            outdated++
                        }
                    }
                    if (!revision) {
                        warnings.add("No source with chart ${chart} in ${file}".toString())
                    } else if (revisions.size() > 1 && !allSources) {
                        warnings.add("More than one source with chart ${chart} in ${file}. Set argo-all-chart-sources to update all of them.".toString())
                    } else if (outdated == 0) {
                        echo "${file} is already at ${version}. No commit."
                    } else {
                        pending.add(target)
                        changes[target] = outdated
                    }
                }
                if (pending) {
                    sh '''git config user.name 'raulstechtips-jenkins[bot]'
git config user.email 'raulstechtips-jenkins[bot]@users.noreply.github.com'
'''
                    if (release) {
                        openPullRequests(cfg['project-name'] as String, pending, changes, version)
                    } else {
                        pushToMain(pending, changes, version)
                    }
                }
            }
        }
    }
    if (warnings) {
        catchError(buildResult: 'SUCCESS', stageResult: 'UNSTABLE', catchInterruptions: false) {
            error("Argo deploy skipped bad ${key}:\n" + warnings.join('\n'))
        }
    }
}

/**
 * Commits each dev target and pushes all commits to cluster-config main, with up to 3 attempts.
 *
 * Runs in the cluster-config clone with CHART and VERSION in the environment.
 *
 * @param pending the target names to update, in list order
 * @param changes the number of targetRevision lines to change, by target name
 * @param version the chart version
 * @throws error (fails the build) when the push fails 3 times
 */
void pushToMain(List<String> pending, Map<String, Integer> changes, String version) {
    for (int attempt = 1; attempt <= 3; attempt++) {
        if (attempt > 1) {
            echo "cluster-config main moved. Attempt ${attempt} of 3."
            withCredentials([usernamePassword(credentialsId: 'github-app',
                usernameVariable: 'GH_USER', passwordVariable: 'GH_TOKEN')]) {
                sh '''set +x
set -eu
git fetch --depth 1 "https://x-access-token:$GH_TOKEN@github.com/raulstechtips/cluster-config.git" main
git reset --hard FETCH_HEAD
'''
            }
        }
        for (String target : pending) {
            String file = "argo/dev/${target}.yaml"
            withEnv(["FILE=${file}", "TITLE=deploy(${target}): dev ${version}"]) {
                commitTarget(file, changes[target])
            }
        }
        int status
        withCredentials([usernamePassword(credentialsId: 'github-app',
            usernameVariable: 'GH_USER', passwordVariable: 'GH_TOKEN')]) {
            status = sh(script: '''set +x
git push "https://x-access-token:$GH_TOKEN@github.com/raulstechtips/cluster-config.git" HEAD:refs/heads/main
''', returnStatus: true)
        }
        if (status == 0) {
            echo "Pushed ${pending.size()} deploy commit(s) for ${version} to cluster-config main."
            return
        }
    }
    error("Could not push the deploy commits for ${version} to cluster-config main after 3 attempts.")
}

/**
 * Opens one cluster-config pull request for each prod target. Each branch starts at the cloned main.
 *
 * Runs in the cluster-config clone with CHART and VERSION in the environment.
 *
 * @param project the project-name, used in the branch name
 * @param pending the target names to update, in list order
 * @param changes the number of targetRevision lines to change, by target name
 * @param version the release version
 * @throws error (fails the build) when a branch push or a pull request call fails
 */
void openPullRequests(String project, List<String> pending, Map<String, Integer> changes, String version) {
    String base = sh(script: 'git rev-parse HEAD', returnStdout: true).trim()
    for (String target : pending) {
        String file = "argo/prod/${target}.yaml"
        withEnv(["FILE=${file}", "TITLE=deploy(${target}): prod ${version}",
            "BRANCH=release/${project}-${target}-${version}", "BASE=${base}"]) {
            sh 'git checkout -q -B "$BRANCH" "$BASE"'
            commitTarget(file, changes[target])
            String url
            withCredentials([usernamePassword(credentialsId: 'github-app',
                usernameVariable: 'GH_USER', passwordVariable: 'GH_TOKEN')]) {
                url = sh(script: '''set +x
set -eu
git push "https://x-access-token:$GH_TOKEN@github.com/raulstechtips/cluster-config.git" "HEAD:refs/heads/$BRANCH"
body="$(jq -n '{title: env.TITLE, head: env.BRANCH, base: "main", body: ("Jenkins build: " + env.BUILD_URL)}')"
response="$(printf 'Authorization: Bearer %s\\n' "$GH_TOKEN" | curl -fsS -X POST -H @- -H 'Accept: application/vnd.github+json' --data "$body" https://api.github.com/repos/raulstechtips/cluster-config/pulls)"
printf '%s' "$response" | jq -r '.html_url'
''', returnStdout: true).trim()
            }
            echo "Opened ${url} for ${file}."
        }
    }
}

/**
 * Sets targetRevision of every chart source in one target file and commits only that file.
 *
 * Runs in the cluster-config clone with FILE, TITLE, CHART and VERSION in the environment.
 *
 * @param file the target file, the same value as FILE
 * @param lines the number of targetRevision lines that must change
 * @throws error (fails the build) when the edit does not change exactly that many lines in file
 */
void commitTarget(String file, int lines) {
    sh '''yq -i '(.spec.sources[] | select(.chart == strenv(CHART))).targetRevision = strenv(VERSION)' "$FILE"'''
    String numstat = sh(script: 'git diff --numstat', returnStdout: true)
    String expected = "${lines}\t${lines}\t${file}"
    if (numstat != expected && numstat != expected + '\n') {
        error("Expected exactly ${lines} targetRevision change(s) in ${file}; got: ${numstat}")
    }
    sh 'git commit -m "$TITLE" -m "Jenkins build: $BUILD_URL" -- "$FILE"'
}
