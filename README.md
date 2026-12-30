# jenkins-shared-library

Jenkins shared library of CI/CD steps.

## 1. Purpose

This library gives each repo a full CI/CD pipeline from one config file.
The library has four repository pipelines:

- `clusterConfigurablePipeline()` is for repos that ship a Helm chart and an optional image.
- `javaConfigurablePipeline()` is for Gradle (Java or Groovy) repos.
- `pythonConfigurablePipeline()` is for uv (Python 3.13) repos.
- `nodeConfigurablePipeline()` is for pnpm (Node.js 24) repos.

The java, python and node pipelines share one stage body, `languageConfigurablePipeline`.

`infisicalConfigurablePipeline()` builds the Infisical fork (`raulstechtips/secrets-manager`) on
`release/vX.Y.Z` branches only. See [infisicalConfigurablePipeline](#infisicalconfigurablepipeline).

`releaseConfigurablePipeline()` only releases. It is for repos whose checks run somewhere else,
for example the Terraform and Packer module repos, whose checks stay in GitHub Actions. It reads no
config file. See [releaseConfigurablePipeline](#releaseconfigurablepipeline).

Each pipeline reads `project-pipeline-config.yaml` from the repo root.
The library validates the file and stops the build on any error.
Flags in the file enable the steps.
The library calculates the version, runs the scans, publishes the artifacts and deploys.
A release run tags and pushes the release commit.
Only the platform-operations job `Jobs/release` (`releaseJobPipeline()`) can start a release run. See [Release](#7-release).

The separate `updateInfisicalAuthPipeline()` is a manual operational
pipeline. It takes optional client ID, client secret and URL build parameters,
and updates only the supplied fields in existing Kubernetes resources.
The library fixes the credentials target to `infisical/universal-auth-credentials`
and the connection namespace to `default`. The `INFISICAL_CONNECTION_NAME`
build parameter selects the connection, with `infisical-prod` as its default.
The implementation follows the same step and helper pattern:
`vars/updateInfisicalAuth.groovy` runs commands built by
`InfisicalAuthCommands`. It does not read project pipeline configuration or
change Git. See the `platform-operations` README for setup and use.

`renovatePipeline()` runs [Renovate](https://docs.renovatebot.com/) on every repository
that has the Renovate GitHub App installed. A repository does not need a `renovate.json`. Renovate opens
the PRs that update dependency versions. The job runs hourly. To only log the planned branches
and PRs, select `DRY_RUN` in **Build with Parameters**; the timer stays in place. The first build
of a new job is always a dry run, because Jenkins registers the parameters during that build.

`resources/dev/raulstechtips/jenkins/renovate/config.json` is the global Renovate configuration.
It permits only two commands, `changelog.sh` and `bash plugins/lock.sh`. The second one is the script of the
`jenkins` repository that writes `plugins/plugins.lock.txt`. The rule that runs it belongs in the
`renovate.json` of that repository. Before each commit, `changelog.sh` starts from
`CHANGELOG.md` on `main` and adds one `Dependency updates` block at the top of `### Changed` in
`[Unreleased]`, with one line for each update in the branch. It never changes a block that is
already on `main`. A repository without `CHANGELOG.md` gets no entry. The update rules are not in
this library. Every repository gets the rules of `renovate/default.json` in `platform-operations`.
If Renovate cannot read that file, it stops with an error and opens no PRs without the rules.
A repository adds a `renovate.json` only for its own rules, which come after the shared rules, or to
turn Renovate off with `"enabled": false`. It does not need an `extends` for the shared rules.

Renovate does not give its token to every package manager. `customEnvVariables` in `config.json`
makes git use the token for all GitHub URLs in the commands that Renovate starts, so pnpm can update a
lockfile that has a dependency from a private GitHub repo. The Renovate GitHub App installation must
include that repo.

The `renovate.json` of this repository reads `tools.yaml`. `groovy-all` gets only patch updates, because
the Jenkins controller runs Groovy 2.4. `eclipse-temurin` gets no major updates and stays on
Java 21, because the Java 25 image has no `curl`, which the tests need. `mc` has its own
datasource in `renovate.json`, because its file name has the release date in another format than its
tag. Its versions are dates, so all its updates are non-major.

`infisicalReleaseSyncPipeline()` creates at most one `release/vX.Y.Z` branch in
`raulstechtips/secrets-manager` per run. Set the mode in the Jenkinsfile:

- `mode: 'next'` (default) runs manually, with no timer.
- `mode: 'auto'` runs on the supplied cron schedule, for example
  `infisicalReleaseSyncPipeline(mode: 'auto', schedule: 'TZ=UTC\n0 6 * * *')`.
  To catch up between scheduled runs, select `MODE=next` in **Build with Parameters**.
  A manual run leaves the timer in place.

Both modes select the first upstream platform tag newer than the latest fork
release branch. The job lists refs with `git ls-remote` and stops without
downloading history if the fork is current. Otherwise, it fetches the full
history of the latest fork release branch, its upstream tag and the next tag.
It cuts the branch from the next tag, cherry-picks the commits of the previous release
branch after that branch's tag (`git cherry-pick --empty=drop vPREV..release/vPREV`),
and pushes. The cherry-picked commits keep their author, and the committer is
`infisical-release-jenkins[bot]`. The job stops when the previous branch has a
merge commit after its tag or a cherry-pick does not apply, and it never changes
a branch that exists. It does not wait for the branch builds. Only
`github.com/raulstechtips/` URLs get the `github-app` token; upstream is fetched
without credentials.

Its unit tests run with `./gradlew test`.

`discoverJobsPipeline()` is the discovery entry point for `platform-operations`.
On `main` only, it checks out that repository on the generic agent and finds
`pipelines/*.Jenkinsfile`. `discoverJobs` passes filename-derived IDs and
display names to a fixed Job DSL script in `JobDiscovery`.
The script creates manual SCM jobs under the root `Jobs` folder. It uses the
checked-out repository's URL and credential, branch `*/main`, and each file's
script path. It preserves runtime job properties (including the triggers that
a pipeline declares) and tracking actions. Discovery itself adds no trigger.
It never reads or executes operational Jenkinsfile contents.
Feature branches, pull requests, and tags do not modify generated jobs.

Removed files disable their jobs without deleting history. Restoring the same
filename re-enables its job. Filenames must use lowercase words separated by
hyphens; `update-infisical-auth.Jenkinsfile` displays as `Update Infisical Auth`.
The fixed Job DSL script requires administrator script approval before its
first use; adding files does not change that script. The `platform-operations`
README contains the initial discovery and approval steps.
No project pipeline configuration or per-job metadata file is needed.

Four manual operational pipelines manage MinIO buckets and access keys.
`platform-operations` calls each one from a file in `pipelines/`:

| Pipeline | `platform-operations` file | Build parameters |
|---|---|---|
| `createMinioBucketPipeline()` | `pipelines/create-minio-bucket.Jenkinsfile` | `NAME`, `ENVIRONMENT`, `RO`, `RW` |
| `createMinioUserPipeline()` | `pipelines/create-minio-user.Jenkinsfile` | `USER_NAME`, `RO`, `RW`, `BUCKETS`, `ENVIRONMENT` |
| `rotateMinioKeysPipeline()` | `pipelines/rotate-minio-keys.Jenkinsfile` | `NAME`, `ENVIRONMENT`, `RO`, `RW` |
| `deleteMinioUserPipeline()` | `pipelines/delete-minio-user.Jenkinsfile` | `NAME`, `ENVIRONMENT`, `RO`, `RW`, `CONFIRM_NAME` |

`ENVIRONMENT` is `dev`, `staging` or `prod`. `RO` and `RW` are checkboxes, one
for each level in `levels.yaml`, and they are not checked by default. The
pipeline uses only the checked levels. You must check at least one. `BUCKETS` is a list of bucket names, separated by commas, spaces or new
lines. An empty or invalid parameter stops the build before any MinIO or
Infisical call, so the first build after discovery changes nothing.

The pipelines make these names from `NAME` (or `USER_NAME`), the environment
`E` and the level `L`:

- Bucket: `NAME-E`. Only `createMinioBucketPipeline()` creates a bucket.
- MinIO policy and MinIO user: `NAME-E-L`.
- Infisical folder: `/minio/users/NAME/L` in the Infisical environment `E`.
  It holds `AWS_ACCESS_KEY_ID` and `AWS_SECRET_ACCESS_KEY`.

`createMinioBucketPipeline()` creates the bucket and gives the checked levels
access to that bucket. `createMinioUserPipeline()` gives the selected levels
access to the `BUCKETS` list. Before the first change, both pipelines check
the MinIO resources that they create: the bucket (bucket pipeline only) and
the policy and the user of each level. If one or more of them exist, the build
fails, shows all existing resources and creates nothing. Then, for each level,
the pipelines create the policy, the user, the policy attachment and the
access key. They write the key to Infisical and overwrite an existing key
there.
`rotateMinioKeysPipeline()` creates a new access key, writes it to Infisical
and removes all other access keys of the user. The user must exist.
`deleteMinioUserPipeline()` requires `CONFIRM_NAME` to be equal to `NAME`.
It removes the access keys, the user, the policy and the Infisical folder.
It does not remove the bucket.

The settings are in `resources/dev/raulstechtips/jenkins/minio/settings.yaml`.
The pipelines use two Jenkins username and password credentials:

- `jenkins-minio`: the MinIO access key and secret key.
- `jenkins-infisical`: the Infisical universal-auth client ID and client secret.

The pipelines run on the `generic` agent with `minioAgentPodYaml()`.
`installMinioTools` downloads the pinned `mc` and `infisical` binaries from
`resources/dev/raulstechtips/jenkins/tools.yaml` into
`WORKSPACE/.minio-tools/bin` and checks their SHA-256.
The steps are `minioCreateBucket`, `minioCreateAccess`, `minioRotateKeys` and
`minioDeleteAccess`. They run commands built by `MinioCommands` inside
`minioSession`.

### Add an access level

1. Add one JSON policy template to
   `resources/dev/raulstechtips/jenkins/minio/policies/`. Use the level as the
   filename, for example `admin.json`. Put `"__BUCKET_ARNS__"` and
   `"__OBJECT_ARNS__"` where the bucket and object ARN lists go.
2. Add the level to `levels` in
   `resources/dev/raulstechtips/jenkins/minio/levels.yaml`.

3. Add one checkbox for the level to the `parameters` block of each of the
   four MinIO pipelines in `vars/`, for example
   `booleanParam(name: 'ADMIN', defaultValue: false, description: '...')`.
   The name is the level in uppercase. Declarative Pipeline does not accept a
   loop in `parameters`, so each checkbox must be written out. The steps read
   the checked levels from `levels.yaml`, so no other code changes.

## 2. How a repo uses the library

A repo needs two files in its root.

The `Jenkinsfile` has two lines:

```groovy
@Library('jenkins-shared-library@1.0.0') _
clusterConfigurablePipeline()
```

Use `javaConfigurablePipeline()` for a Gradle repo, `pythonConfigurablePipeline()` for a uv repo and
`nodeConfigurablePipeline()` for a pnpm repo.
Pin the library to a release tag.
This repo builds itself with `@Library('jenkins-shared-library@main') _` until its first release.

The `project-pipeline-config.yaml` file sets the project data and the flags.
These are the real files of the three consumer repos.

`argocd` (a chart, no image):

```yaml
project-config:
  project-name: argocd
  project-description: "Helm chart that installs Argo CD in the cluster"
  project-namespace: argocd
  publish-targets: [ghcr]
  argo-deploy-targets: [argocd]
  argo-release-targets: [argocd]
  pipeline-steps:
    helm-test: true
    unit-test: false
    trivy-scan: true
    opengrep-scan: true
    build-docker-image: false
    helm-package-upload: true
    helm-install: false
    helm-clean-install: false
    argo-deploy: true
```

`jenkins` (a chart and an image):

```yaml
project-config:
  project-name: jenkins
  project-description: "Jenkins wrapper chart and baked controller image"
  project-namespace: jenkins
  publish-targets: [ghcr]
  test-command: "bash plugins/lock.sh --check"
  docker-image:
    name: jenkins-controller
    dockerfile: plugins/Dockerfile
    context: plugins
  helm-image-tag-path: .jenkins.controller.image.tag
  pipeline-steps:
    helm-test: true
    unit-test: true
    trivy-scan: true
    opengrep-scan: true
    build-docker-image: true
    helm-package-upload: true
    helm-install: false
    helm-clean-install: false
    argo-deploy: true
```

`jenkins-shared-library` (this repo, the java pipeline):

```yaml
project-config:
  project-name: jenkins-shared-library
  project-description: "Jenkins shared library of CI/CD steps"
  build-command: "./gradlew build -x test"
  test-command: "./gradlew test"
  pipeline-steps:
    trivy-scan: true
    opengrep-scan: true
    build: true
    unit-test: true
```

`serenewealth-backend-service` (the python pipeline, no chart):

```yaml
project-config:
  project-name: serenewealth-backend-service
  project-description: Serene Wealth API and research workers
  project-namespace: serenewealth-dev
  publish-targets:
    - harbor
  build-command: bash scripts/build-image-context.sh
  test-command: uv sync --frozen --extra dev && uv run --frozen pytest -m "not storage and not live"
  pipeline-steps:
    build: true
    unit-test: true
    trivy-scan: true
    opengrep-scan: true
    build-docker-image: true
```

The build command writes `build/wheelhouse`, and the Dockerfile only copies it.

`serenewealth-front-end` (the node pipeline, a chart and an image):

```yaml
project-config:
  project-name: serenewealth-front-end
  project-description: Serene Wealth web app
  project-namespace: serenewealth-dev
  publish-targets:
    - harbor
  build-command: pnpm install --frozen-lockfile --ignore-scripts && pnpm build
  test-command: pnpm typecheck && pnpm lint && pnpm test
  helm-image-tag-path: .image.tag
  helm-overrides:
    - overrides.yaml
  pipeline-steps:
    build: true
    unit-test: true
    helm-test: true
    trivy-scan: true
    opengrep-scan: true
    build-docker-image: true
    helm-package-upload: true
    helm-install: true
```

The build command writes `.next/standalone` and `.next/static` (Next.js `output: "standalone"`), and the
Dockerfile only copies them with `public`.

The tests use copies of these files in `test/resources/fixtures/config/`.

## 3. Config key reference

The root key `project-config` is required.
It's the only root key that's allowed.
All keys are kebab-case.
The table shows each key under `project-config`.

| Key | Type | Default | Rules |
| --- | --- | --- | --- |
| `project-name` | string | none | Required. Must match `^[a-z0-9]([-a-z0-9]*[a-z0-9])?$`. Maximum 53 characters. The library uses it as the Helm release name, the default image name and in the name of the prod pull request branch. |
| `project-description` | string | `""` | Optional. The build description shows it. |
| `project-namespace` | string | null | Must match the `project-name` pattern when set. Required when `helm-install` or `helm-clean-install` is true. |
| `publish-targets` | list of `ghcr`, `harbor` | `[]` | No duplicates. Must not be empty when `build-docker-image` or `helm-package-upload` is true. |
| `test-command` | string | null | Required (not blank) when `unit-test` is true. One shell string. The library runs it with `sh` from the repo root. |
| `build-command` | string | null | Java, python and node pipelines only. Required (not blank) when `build` is true. One shell string, run with `sh` from the repo root. |
| `helm-overrides` | list of string | `[]` | Each item must be a non-empty path relative to `charts/`. The library passes each path as `-f <path>` to `helm upgrade -i` from `charts/`, in list order. It also renders and, with `helm-test`, lints the combined overrides in that same order. |
| `argo-deploy-targets` | list of string | `[]` | Each item must match the `project-name` pattern. Maximum 53 characters. No duplicates. The dev apps `argo/dev/<name>.yaml` that a `main` build updates. When the list is empty, nothing is updated. See [Argo deploy targets](#argo-deploy-targets). |
| `argo-release-targets` | list of string | `[]` | The same rules as `argo-deploy-targets`. The prod apps `argo/prod/<name>.yaml` that a release run updates through pull requests. When the list is empty, nothing is updated. See [Argo deploy targets](#argo-deploy-targets). |
| `argo-all-chart-sources` | boolean | `false` | When `true`, `argoDeploy` updates every source with the chart in each target file, not exactly one. Example: `infisical-gateway`, where one Argo app has one source for each gateway. |
| `secobserve-url` | string | `https://sec.prod.raulstechtips.dev` | SecObserve base URL. |
| `secobserve-credentials-id` | string | `jenkins-secobserve` | Jenkins secret-text credential containing the SecObserve API token. |
| `security-gate-fail` | boolean | `false` | A failed SecObserve gate marks only the gate stage unstable and continues, while the separate GitHub check fails. Set `true` to fail the build and block chart version updates, release publication and Argo deployment. Operational errors always fail. |
| `vex-repos` | list of string | `[]` | Each item must be an `https://` URL with no spaces. No duplicates. More Trivy VEX repositories for the image scan of this repo. Trivy uses them before the global list. See [Image-scan gate](#image-scan-gate). |
| `trivy-image-sources` | list of string | `[]` | Paths to YAML files in the checked-out repository. The image scan includes string `image:` values from those files, even when the project builds no image and has no chart. |
| `docker-image` | map | see the child keys | Allowed child keys: `name`, `dockerfile`, `context`, `build-args`. |
| `docker-image.name` | string | value of `project-name` | Must match `^[a-z0-9]+([._-][a-z0-9]+)*$`. The library checks the pattern only when `build-docker-image` is true. |
| `docker-image.dockerfile` | string | `Dockerfile` | Must be a non-empty path relative to the repo root. |
| `docker-image.context` | string | `.` | Must be a non-empty path relative to the repo root. |
| `docker-image.build-args` | list of strings | `[]` | Each entry is `NAME=VALUE`, where `NAME` matches `^[A-Za-z_][A-Za-z0-9_]*$`. Each entry becomes one Kaniko `--build-arg`. In `VALUE`, `${VERSION}`, `${GIT_COMMIT}` and `${GIT_URL}` become the build version, the checked-out commit and the repo URL. All other text stays literal. A placeholder with no value in the build fails the image build. |
| `helm-image-tag-path` | string | `""` | When set, it must start with `.` and `build-docker-image` must be true. Example: `.jenkins.controller.image.tag`. The library writes `<version>` to this path in `charts/values.yaml` before `helm package` and before `helm install`. When it's empty, the library writes nothing. |
| `pipeline-steps` | map | all flags `false` | Allowed child keys: the flags of section 4. |
| `pipeline-steps.<flag>` | boolean | `false` | `build` is allowed only in the java, python and node pipelines. In the cluster pipeline, `build` is an unknown key. |

A relative path is not blank, doesn't start with `/` and has no `..` part.

### Argo deploy targets

`argo-deploy-targets` lists the dev apps and `argo-release-targets` lists the prod apps that use the chart. A target name is the Argo file name in `cluster-config` without `.yaml`. There is no default target. When `argo-deploy` is true and the list for the build is empty, `argoDeploy` logs one line and changes nothing.
Example for the `gha-runners` chart, which deploys two dev apps:

```yaml
project-config:
  project-name: gha-runners
  argo-deploy-targets:
    - gha-runners
    - gha-runners-packer
  pipeline-steps:
    argo-deploy: true
```

`argoDeploy` does these steps:

1. It selects the targets. A `main` build uses `argo-deploy-targets` and the files `argo/dev/<name>.yaml`. A release run uses `argo-release-targets` and the files `argo/prod/<name>.yaml`. A release run doesn't change `argo/dev`.
2. It checks every target file. Each file must exist and must have exactly one source whose `chart` is the name in `charts/Chart.yaml`. With `argo-all-chart-sources: true`, the file must have at least one such source, and the step updates all of them. A target that fails this check is a bad target. The step skips it and updates the other targets.
3. It skips a target when its file already has the version.
4. For each other target, in list order, it sets `targetRevision` of the chart source to the version and commits only that file. The author is `raulstechtips-jenkins[bot]`. The message is `deploy(<name>): dev <version>` or `deploy(<name>): prod <version>`, with the Jenkins build URL in the body.
5. Dev: it pushes all the commits to `cluster-config` `main` in one push. No PR is opened. When `main` moved and the push is rejected, it fetches `main` again, makes the commits again and pushes. After 3 rejected pushes, the build fails.
6. Prod: for each target it pushes the branch `release/<project-name>-<name>-<version>`, made from `main`, and opens one pull request to `main`. It never pushes to `main` and never merges. A failed branch push or pull request fails the build.
7. When there is a bad target, the stage is `UNSTABLE` with one warning that lists every bad target. The build result stays `SUCCESS`.

The GitHub App must be on the bypass list of the `cluster-config` `main` ruleset for the dev push, and must be able to open pull requests for prod.
Argo CD Applications with automatic sync deploy the new version at once. For prod, that happens when you merge the pull request.

### Validation rules

`ConfigValidator` applies these rules:

- An unknown key at any level is an error. Example: `Unknown key 'project-config.pipeline-steps.trivy-scna'. Did you mean 'trivy-scan'?` The suggestion is the known sibling key with the smallest Levenshtein distance. You get a suggestion only when that distance is 3 or less.
- A missing required key is an error: `Missing required key '<path>'.`
- A wrong type is an error that names the key, the expected type and the YAML type found. A quoted `"true"` is a string, not a boolean. A key with an empty value is `null`, and that's a type error too.
- Each item of a list must be a string. An item of `publish-targets` must be one of the allowed values.
- The root of the file must be a map.
- The validator collects all errors and reports them together, one line for each error.
- A missing optional key gets its default.
- The result is a new map that holds every key of the table. The `project-config` root key isn't in it.

## 4. Flags and branch rules

Put the flags under `pipeline-steps`. `trivy-secret-scan` and `sonarqube` default to `true`. The other flags default to `false`.

| Flag | Vars that run | Pipelines | Branch rule |
| --- | --- | --- | --- |
| (none, when `charts/Chart.yaml` exists) | `renderChart` | all | all |
| `helm-test` | `helmTest`, which runs `helmDependencyBuild`, `helmLint`, `helmUnitTest` and `kubeconformCheck` | all | all |
| `trivy-secret-scan` | `trivySecretScan`, early. **`true` by default.** Set it to `false` for a repo that you do not own, where test fixtures contain keys. | all | all |
| `trivy-scan` | `trivyImageScan` after publication | all | all |
| `opengrep-scan` | Run OpenGrep once. The following SonarQube stage imports its validated SARIF report. Skipped when `sonarqube` is `false`, because the report has no other destination. | all | branch and PR builds, but not fork PRs |
| `sonarqube` | Submit analysis to production SonarQube. Set to `false` to skip it and OpenGrep. | all | branch and PR builds |
| `build` | `runBuildCommand` | java, python, node | all |
| `unit-test` | `runTestCommand` | all | all |
| `build-docker-image` | `buildDockerImage` | all | all |
| `helm-package-upload` | `helmPackageUpload` | all | all |
| `helm-install` | `helmInstall` | all | Branch, PR and `main` builds. Never in a release run. Skipped when `helm-clean-install` is also true. |
| `helm-clean-install` | `helmCleanInstall` | all | Never on `main`. Never in a release run. |
| `argo-deploy` | `argoDeploy` | all | Only on `main` builds and in release runs. A PR build never deploys. |

OpenGrep and SonarQube scan a separate checkout of the branch commit or PR head. So they
do not scan build output in the workspace, such as `.next`. SonarQube analyzes the Helm
chart in the repository with its default `values.yaml`.

SonarQube uses the GitHub repository from the Jenkins checkout to find the bound
project. No `sonar-project.properties` file is required. Fork PRs skip before
Jenkins binds any Sonar credential. The scanner submits the PR head or
branch to `https://sonar.prod.raulstechtips.dev`; Jenkins does not wait for the
quality gate. Check the Sonar result in GitHub. Analyze the target branch before
using its PR results to make merge decisions.

Use the existing `jenkins-sonarqube` Secret Text credential for lookup and
analysis. Store a Sonar User Token issued by a non-admin Jenkins account with
Browse and Execute Analysis on the projects it scans, including private projects.
If there is no visible binding, branch and PR builds stop without creating one.

For automatic import on trusted `main` builds only, scope
`jenkins-sonarqube-provision` to trusted jobs. Never expose it as a global
credential available to PR Jenkinsfiles. The provisioning identity needs
Administer System to verify the complete inventory, Create Projects, and GitHub
authorization configured in Sonar. If that credential cannot be isolated, leave
it unset and import new repositories in Sonar instead.

Image builds cache Kaniko `RUN` and `COPY` layers in the selected publish registry.
When `publish-targets` contains `ghcr`, the cache uses GHCR, including when Harbor is
also selected. With only `harbor`, the cache uses Harbor. List order does not change
this selection. The finished image still goes to every selected publish target.

The cache repository is `<image-prefix>/<docker-image.name>-build-cache`. It is
shared across branches and build versions for that image. The build uses the
existing registry credentials, which need pull and push access to this repository.
No new project config field is required. The first build populates the cache;
later builds reuse matching layers.

## 5. Stage order

### Before the `pipeline {}` block

Every repository pipeline does these steps first, without a node:

1. Load and validate the config with `loadProjectConfig`.
2. Compose the pod YAML with `agentPodYaml`.
3. Read `RELEASE_VERSION` and `RELEASE_NOTES` with `releaseRequest`. When `RELEASE_VERSION` is set on a branch build or a PR build, the build stops with `RELEASE_VERSION is only allowed on the main job.` When `Jobs/release` did not start the build, it stops with `A release must be started from the platform-operations job Jobs/release.`

Jenkins shows the `RELEASE_VERSION` and `RELEASE_NOTES` parameters only after the first build of the job.

Every repository pipeline uses `agent none`, a 60 minute timeout, no concurrent builds, and keep 20 builds (10 with artifacts).
All stages run inside one `Pipeline` stage on the main pod.
That pod inherits the `generic` template.
After all stages, the build archives `.pipeline/reports/**`.

### clusterConfigurablePipeline

1. `Checkout`. Runs `checkout scm`. Then it applies the bot-commit skip rule (see below). Else it calculates the version, sets it as the build name, and runs `releasePipeline.prepare` in a release run.
2. `Render`. Runs when `charts/Chart.yaml` exists. Runs `renderChart`. With `trivy-scan`, it also collects the upstream images from the render with the default values.
3. `Trivy secret scan` (`trivy-secret-scan`). This is a separate early stage. Any secret finding fails the build.
4. `Helm test` (`helm-test`).
5. `Unit test` (`unit-test`). Runs in the `shell` container before image publication.
6. `Prepare image context`, then `Build image` (`build-docker-image`). Stashes the prepared files and build outputs on the main pod, then restores them on a pod from the `builder` template.
7. `Package and upload chart` (`helm-package-upload`).
8. `Opengrep scan` (`opengrep-scan`).
9. `SonarQube scan` (`sonarqube`).
10. `Trivy image scan`. Runs with `trivy-scan` when the build has an image digest or the render has images.
11. `Helm clean install` (`helm-clean-install`) or `Helm install` (`helm-install`). Not in a release run. `Helm clean install` does not run on `main`. Runs on a pod from the `deployer` template.
12. `SecObserve security gate`. Ensures the product exists, imports the reports and checks the current branch or PR gate. Skipped when no applicable scanner produced a report.
13. `Update chart version`. On every `main` build where `charts/Chart.yaml` exists. It has no flag. Runs `updateChartVersion` (see below).
14. `Release`. Only in a release run. Runs `releasePipeline.publish`.
15. `Argo deploy` (`argo-deploy`). Only on a `main` build or in a release run. This is the last stage; a failed release push prevents it.

### javaConfigurablePipeline

1. `Checkout`. The same as the cluster pipeline. The version file is `gradle.properties`. Only a release run writes it.
2. `Render`. The same as the cluster pipeline.
3. `Trivy secret scan` (`trivy-secret-scan`), as a separate early stage.
4. `Build` (`build`). Runs `build-command` in the `jdk` container.
5. `Unit test` (`unit-test`). Runs `test-command` in the `jdk` container.
6. `Helm test`, `Prepare image context`, `Build image`, `Package and upload chart`, `Opengrep scan`, `SonarQube scan`, `Trivy image scan`, `Helm clean install` or `Helm install`, `SecObserve security gate`, `Update chart version`, `Release`, then `Argo deploy`. These have the same rules as in the cluster pipeline.

### pythonConfigurablePipeline

The same stages as the java pipeline, with these differences:

- `Build` and `Unit test` run `build-command` and `test-command` in the `python` container. It has uv, Python 3.13 and git.
- Both commands run inside `withCredentials` with the `github-app` credentials. The script exports `GIT_CONFIG_*` variables that make git use `https://x-access-token:$GH_TOKEN@github.com/` for `https://github.com/`, `git@github.com:` and `ssh://git@github.com/` URLs. So uv and pip fetch private GitHub dependencies, such as `ssh://git@github.com/raulstechtips/agentloop.git`, over HTTPS. The token stays in the environment of that one process: the script turns tracing off while it exports the variables, and nothing writes it to a git config or a workspace file.
- `Prepare image context` leaves out the root `.venv` instead of `.gradle`.
- A release run writes no Python version file.

### nodeConfigurablePipeline

The same stages as the java pipeline, with these differences:

- `Build` and `Unit test` run `build-command` and `test-command` in the `node` container. It has Node.js 26 and git.
- Both commands run inside `withCredentials` with the `github-app` credentials and start with the same git URL rewrite as the python pipeline. So pnpm fetches git dependencies from private GitHub repos, such as `github:raulstechtips/glass-chrome-design-library`, over HTTPS. The token stays in the environment of that one process and is not written to any file.
- Each command then installs Corepack, because the Node.js image does not include it. It runs `corepack enable` with the shims in `$HOME/.local/bin` and puts that directory first on `PATH`. So `pnpm` is the version in the `packageManager` field of `package.json`. Corepack downloads it on first use. The pnpm store is under `$HOME`, outside the workspace.
- `Prepare image context` leaves out the root `node_modules` and `.next/cache` instead of `.gradle`. It keeps `.next/standalone`, `.next/static` and `public`.
- A release run writes the version to the top-level `version` of the root `package.json`, and adds the field when it is missing. The packages of a monorepo keep their own versions.

### infisicalConfigurablePipeline

For `raulstechtips/secrets-manager` only. It loads the config with the cluster shape and runs:

1. `Checkout`. The version is `<tag>-release-<hash5>-<build number>` from the branch
   `release/<tag>`, for example `v0.162.21-release-3e32d-1`. Any other branch and every
   pull request fail here.
2. `Unpin apt packages`. In the workspace copy of `docker-image.dockerfile`, each
   `package=version` argument of an `apt-get install` command becomes `package`, except
   `infisical` (the Infisical CLI), whose pin stays. Debian keeps only the newest version of
   a package, so an old pin stops the build. Nothing is committed. Each removed pin is
   logged and written to `.pipeline/reports/apt-unpin.txt`.
3. `Trivy secret scan` (`trivy-secret-scan`).
4. `Prepare image context`, then `Build image` (`build-docker-image`) on the `builder-large`
   agent from the `jenkins` chart, whose Kaniko container requests 10Gi of memory with a 12Gi limit.
5. `Opengrep scan` (`opengrep-scan`), then `Trivy image scan` (`trivy-scan`) on the built image.
6. `SecObserve security gate`, when a scanner produced a report.

There are no unit tests, Helm steps or deploys. The build times out after 180 minutes.

### releaseConfigurablePipeline

For repos that only need the release. The `Jenkinsfile` is:

```groovy
@Library('jenkins-shared-library@main') _
releaseConfigurablePipeline()
```

The repo needs no `project-pipeline-config.yaml`. The pipeline does not read it.
Before the `pipeline {}` block, it reads `RELEASE_VERSION` and `RELEASE_NOTES` with `releaseRequest` and
stops with the same errors as the other pipelines. It has one stage:

1. `Release`. Only in a release run (`RELEASE_VERSION` set on `main`). Runs on a pod from the `generic`
   template with only the `tools` container. It runs `checkout scm`, sets the version as the build name, then
   `releasePipeline.prepare` and `releasePipeline.publish`. The result is the `release: <v>` commit with the
   released `CHANGELOG.md` and the tag `<v>`. No version file is changed, also when `charts/Chart.yaml` exists.

Every push and PR build still starts, because Jenkins starts a branch event build for each push and PR
(`overrideIndexTriggers` stops only indexing builds). Without `RELEASE_VERSION`, `Release` is skipped
before any agent starts (`beforeAgent true`), so the build ends with success, does nothing, and has the
description `No RELEASE_VERSION: nothing to release.` It does not calculate a version, so any branch name
is accepted. The build times out after 15 minutes and builds do not run concurrently. It keeps 20 builds.

### Image-scan gate

The `Trivy image scan` stage scans images from these inputs:

- the digest of an image that this build pushed,
- upstream images in the chart rendered with its default `values.yaml`, and
- image references in the checkout files listed in `trivy-image-sources`.

When there are no scan targets and no configured sources, the stage is skipped.
For example, to scan the library's pinned tool images, add this list to its
existing `project-config` after the shared library on `main` supports the key:

```yaml
project-config:
  trivy-image-sources:
    - resources/dev/raulstechtips/jenkins/tools.yaml
```

Use literal paths to tracked `.yaml` or `.yml` files. Discovery reads the
checked-out Git revision, not files generated by build steps. Download URLs
without an `image` field are not scan targets.
For a built image, the scan target is `<image-prefix of the first publish target>/<image name>:<version>@<digest>`.
Chart image discovery includes internal dependencies, container `image` fields, and
`spec.imageName` on CloudNativePG `Cluster` resources (`postgresql.cnpg.io/v1`).
The scanner skips images already scanned,
not every image under an organization registry prefix.
When chart publication updates `helm-image-tag-path`, the pipeline renders the chart again
and refreshes its image list before scanning. The `charts/ci/*-values.yaml` and
`helm-overrides` renders are only for `helm-test`, so an image that only they enable is
not scanned.

The image scan leaves out findings that have no fixed version (`--ignore-unfixed`).
It also applies VEX repositories (`--vex repo`). Trivy uses the first repository that has a
statement for the package, in this order:

1. The URLs in `vex-repos`, in list order.
2. The global list in `resources/dev/raulstechtips/jenkins/trivy-vex-repos.yaml`. It has only Aqua VEX Hub.

Add a vendor repository only to the repos that scan that vendor's images. Example: Longhorn uses the
SUSE Rancher repository, which SUSE limits to its own images.

```yaml
project-config:
  vex-repos:
    - https://github.com/rancher/vexhub
```

The library writes the Trivy file `.pipeline/trivy-home/.trivy/vex/repository.yaml` and sets
`XDG_DATA_HOME` to `.pipeline/trivy-home` for the scan. Trivy has no command-line option for
repository URLs.

### SecObserve security gate

Scanner stages produce reports after image and chart publication. The gate stage owns all
SecObserve calls: find the product named by `project-name`, create it only if absent, upload
the reports, then read the current branch's gate. It never resets an existing product's settings.
Branch records and PR records are separate, so a PR import cannot replace main's findings.
The stage reads the branch gate rather than the product's default-branch result.
Records are named `branch:<BRANCH_NAME>` or `pr:<CHANGE_ID>`.
SecObserve gets only image vulnerability reports, in CycloneDX. The gate does not
upload OpenGrep reports.
Each report source has a stable service name and upload filename so a later import can
resolve findings from the previous scan without replacing another source's findings.

The SecObserve policy owns severity thresholds. New products inherit the instance policy,
whose standard thresholds are zero Critical and zero High findings. Jenkins does not count
severities to make its own vulnerability decision.

Helm clean install and Helm install run before the gate on non-main branches, so a failed
gate does not prevent those dev/test deployments. By default, a failed gate marks only
the gate stage unstable. The overall build remains successful if its other stages succeed,
and deployment continues. To fail the build and block Update chart version, Release and
Argo deploy when the gate fails, set:

```yaml
project-config:
  project-name: example
  security-gate-fail: true
```

An explicit `false` keeps advisory behavior. Published artifacts remain available in either mode.
Scanner errors, missing or invalid reports, failed imports, unreadable gates and disabled
gates always fail the build, including in advisory mode.

The gate publishes a separate GitHub check named `SecObserve security gate`. It starts
in progress and finishes with success or failure from the exact branch or PR gate.
A failed gate produces a failed GitHub check even when `security-gate-fail: false`
keeps the build successful. An import or gate-read error completes the check as failed
and still fails the build. The check links to SecObserve and identifies the product
and branch in its summary. Stages skipped because no scanner produced a report do
not publish this check.

Jenkins needs the `github-checks` and `checks-api` plugins and a GitHub App credential
with Checks read and write permission. Leave `SecObserve security gate` out of the
required checks in GitHub branch protection and rulesets to keep merging optional.
This library does not change repository rules.

The early secret scan is separate and always fails on a secret finding. Dockerfile scanning
is removed. Keep chart configuration scanning for repositories that also build an image:
the chart scan checks Kubernetes configuration, while the image scan checks package vulnerabilities.

Before enabling scans, provide the Jenkins secret-text credential `jenkins-secobserve`.
The production Jenkins configuration reads it from Infisical `/jenkins/secobserve`, key
`API_TOKEN`. Use an internal SecObserve service account with product creation, import and
read permissions. Never put its token in project configuration.

Migration: rename `security-gate-fail-on-failure` to `security-gate-fail`; the old name is no longer accepted.
Remove `trivy-fail-on` and `opengrep-fail-on` from project configuration.
These keys are no longer accepted. Set thresholds in SecObserve and use
`security-gate-fail` only to choose blocking or advisory handling.

### Update chart version

On every `main` build, when `charts/Chart.yaml` exists, `updateChartVersion` writes the build version to `charts/Chart.yaml`.
When the repo has no `charts/Chart.yaml`, nothing is written.
There is no flag for this step.
Thus `charts/Chart.yaml` on `main` names the chart version of the last `main` build.
In the `tools` container, it:

1. Sets `version` in `charts/Chart.yaml` to the build version with `yq`.
2. Commits only `charts/Chart.yaml` with the message `chore: set chart version to <v>`. The author is `raulstechtips-jenkins[bot]`.
3. Pushes the commit to `main` with the `github-app` credentials.

When the commit or the push fails (for example, when `main` moved during the build), the build logs a warning and does not fail.
The next `main` build writes a newer version.
The GitHub App must be on the bypass list of the `main` ruleset of the repo.

### Bot-commit skip

The bot pushes commits to `main`: `chore: set chart version to <v>` and `release: <v>`.
Each push starts a new `main` build.
That build must not run, or the chart version commit would start a loop.
So, on a `main` build without `RELEASE_VERSION`, `Checkout` reads the author of the last commit.
When the author is `raulstechtips-jenkins[bot]` and the build has no `UserIdCause`, the build sets the result `NOT_BUILT` and the description `Commit by raulstechtips-jenkins[bot]: nothing to build.`
Every later stage is skipped.
Manual builds with `UserIdCause` bypass this check, so **Build Now** can rerun the current
`main` commit without a new source commit. Automatic builds still skip bot commits to prevent loops.
Branch builds, PR builds and release runs never skip.

### Agent stages

`Build image`, `Helm install` and `Helm clean install` use their own pod.
These stages use `beforeAgent true`, so a skipped stage never starts a pod.
The install stages run their own `checkout scm`.
`Build image` clears its builder workspace and restores the `image-context` stash instead of checking out the old source revision.
The stash includes the prepared release files and the build outputs. It excludes Git metadata and `.pipeline` reports. The java pipeline also excludes the root `.gradle` cache, the python pipeline the root `.venv`, and the node pipeline the root `node_modules` and `.next/cache`.

### Build containers

The main pod adds one build container for the pipeline type. Each one is pinned by digest in `tools.yaml`, runs as user 1000 with `HOME=/home/jenkins/agent` and `XDG_CACHE_HOME=/home/jenkins/agent/.cache`, and requests 10m CPU and 128Mi memory.

| Pipeline | Container | Image | Memory limit |
| --- | --- | --- | --- |
| java | `jdk` | `eclipse-temurin` | 2Gi |
| python | `python` | `ghcr.io/astral-sh/uv` | 2Gi |
| node | `node` | `node` | 3Gi |

The python and node images are the full Debian images because the slim ones have no git, which uv and pnpm need for git dependencies.
The uv and pnpm caches are under `$HOME`, outside the workspace, so the image context never holds them.

### Direct Helm deployment

`helmInstall` and `helmCleanInstall` set `version` in `charts/Chart.yaml` to the
build version before installation. This changes only the deployer workspace:
it does not commit the file or change `appVersion`. The installed chart metadata
therefore identifies the build that deployed it. When `helm-image-tag-path` is set,
the step also writes the clean `<version>` into `charts/values.yaml`.
Digests are used internally to scan the exact built image, not in chart image tags.

Both install steps pass all `helm-overrides` files together, in list order.
They use Jenkins `dir('charts')` in the `kubectl` container. They read `Chart.yaml`,
write `Chart.yaml` and, when needed, `values.yaml` there, then run
`helm dependency build .`. The install command puts all `-f` arguments before
`-n <namespace>`, followed by `--wait --timeout 10m`. Clean install first runs
`helm uninstall <release> -n <namespace> --wait --ignore-not-found`.

For example, with `project-name: redis`, `project-namespace: redis` and
`helm-overrides: [overrides.yaml]`, keep the file at `charts/overrides.yaml`.
The command runs from `charts/`:

```sh
helm upgrade -i redis . -f overrides.yaml -n redis --wait --timeout 10m
```

Both install steps install into the dev cluster, not into the cluster where Jenkins runs.
They run their commands inside `withDeployKubeconfig`. That step reads the settings in
`resources/dev/raulstechtips/jenkins/deploy/settings.yaml` and, with the `jenkins-infisical`
credential, reads `KUBECONFIG_ADMIN` from Infisical environment `dev`, path `/admin/kubernetes`.
It writes the kubeconfig to a mode 600 file in `/dev/shm` of the `kubectl` container, sets
`KUBECONFIG` to that file for the commands, and removes the file at the end, also when a
command fails. The credential is bound only while the step reads the secret. The install fails
when the login fails or the secret is missing or empty.

The library quotes each config value as one shell argument.
`renderChart` checks that same combination and writes
`.pipeline/render/deployment.yaml` when the list is not empty. With `helm-test`
enabled, `helmLint` checks the combined overrides and `kubeconformCheck` validates
the additional render. Default values and individual `charts/ci/*-values.yaml`
files are still checked. An empty override list adds no extra render or lint run.

Render and lint run from the repo root and add `charts/` to each override path.
For example, a repo can keep its deployment settings in `charts/overrides/`:

```yaml
project-config:
  helm-overrides:
    - overrides/common.yaml
    - overrides/development.yaml
```

This is a config fragment; the repo must also supply the required project keys.
For an existing config with `charts/` at the start of each override path, remove
that prefix. Move any override files outside `charts/` into `charts/`.
The render runs before the image build, so it validates the combined chart
configuration before image publication. An override can still
replace an image tag written into `charts/values.yaml`.

## 6. Version rules

A build that isn't a release reads the latest release from Git tags with `latestRelease`.
It runs `git ls-remote --tags origin` with the `github-app` credentials and takes the highest `X.Y.Z` tag.
Tags with a prefix (`v1.0.0`) or a pre-release part (`1.0.0-rc1`) are ignored.
When there is no release tag, the latest release is `0.0.0`.

The base is the latest release with the minor number increased by one and the patch number set to `0`: `X.(Y+1).0`.
For example, `0.0.0` gives `0.1.0`, and `1.2.3` gives `1.3.0`.
The version files (`charts/Chart.yaml`, `gradle.properties` and `package.json`) are not read.

The build kind sets the format:

| Build kind | Condition | Format |
| --- | --- | --- |
| PR | `CHANGE_ID` is set | `<base>-<type>[-<number>]-<hash5>-<n>` |
| main | `BRANCH_NAME` is `main` | `<base>-main-<hash5>-<n>` |
| branch | any other branch | `<base>-<type>[-<number>]-<hash5>-<n>` |
| release | `RELEASE_VERSION` is set | `RELEASE_VERSION`, unchanged |

- `<n>` is `BUILD_NUMBER`.
- `<hash5>` is the first 5 characters of the head commit. When these 5 characters are all digits and start with `0`, the `0` becomes the letter `o` (`01234` becomes `o1234`), because SemVer does not allow a numeric pre-release part with a leading zero.
- A push build reads the head commit with `git rev-parse HEAD`.
- A PR build reads the PR head commit with `scmRevision`. It doesn't use the merge commit. When Jenkins has no PR revision, the build stops with `Cannot read the PR head and base commits from the build.`

A branch name (or `CHANGE_BRANCH` for a PR) must be `<type>/<KEY>[-<number>][-text]`:

- `<type>` is `feature`, `bugfix`, `hotfix` or `release`.
- `<KEY>` is a board key from `VersionCalculator.PROJECT_KEYS`: `DEVSECOPS` or `SWEALTH`. To add a board, add its key to that list.
- `<number>` is optional. It counts only when it is a whole part between `-` characters, so `hotfix/DEVSECOPS-2fa-fix` has no number.

A branch from Renovate is `renovate/<text>`. It has no key and no number.

The version has the `<type>` and the `<number>`. It does not have the `<KEY>`.
Any other name stops the build with this error: `Branch "<name>" must be <type>/<KEY>[-<number>][-text] or renovate/<text>. The type must be feature, bugfix, hotfix or release. The KEY must be one of: DEVSECOPS, SWEALTH. Example: feature/DEVSECOPS-54-argocd-chart.`

Examples:

| Latest release tag | Build | Result |
| --- | --- | --- |
| none | `main`, SHA `a1b2c3d`, build 13 | `0.1.0-main-a1b2c-13` |
| `1.0.0` | `main`, SHA `0067101`, build 13 | `1.1.0-main-o0671-13` |
| `1.2.0` | branch `feature/DEVSECOPS-70-x`, SHA `e4f5a6b`, build 3 | `1.3.0-feature-70-e4f5a-3` |
| `1.2.0` | branch `hotfix/SWEALTH-login-timeout`, SHA `e4f5a6b`, build 3 | `1.3.0-hotfix-e4f5a-3` |
| `1.2.0` | branch `renovate/all-non-major`, SHA `e4f5a6b`, build 3 | `1.3.0-renovate-e4f5a-3` |
| `1.2.0` | PR from `bugfix/SWEALTH-1`, head `a1b2c3d`, build 2 | `1.3.0-bugfix-1-a1b2c-2` |
| `1.2.0` | branch `feature/ABC-1` | error: branch name |
| `1.2.0` | branch `wip/test` | error: branch name |
| any | release run with `RELEASE_VERSION=1.3.0` | `1.3.0` |

## 7. Release

### Run a release

1. If `CHANGELOG.md` exists, make sure it has at least one `- ` bullet under `## [Unreleased]`. If it is missing, the release creates it.
2. Open **Jenkins > Jobs > Release > Build with Parameters**. The job comes from `pipelines/release.Jenkinsfile` in platform-operations and calls `releaseJobPipeline()`.
3. Select the repository in `REPOSITORY`, and `Major`, `Minor` or `Patch` in `BUMP`.
4. Optionally write markdown in `RELEASE_NOTES`. Use `###` or lower headings.
5. Start the build.

The job reads the highest `X.Y.Z` tag of the repository (`0.0.0` when there is no release) and increases the selected part by 1. `Major` and `Minor` set the lower parts to 0. Then it starts the repository `main` job with `RELEASE_VERSION` and `RELEASE_NOTES`, waits for it, and takes its result.

`REPOSITORY` is an Active Choices list (plugin `uno-choice`). Its script lists the repositories in the `raulstechtips` folder whose `main` job has a `RELEASE_VERSION` parameter. The script runs outside the sandbox, so an administrator approves it one time in **Manage Jenkins > In-process Script Approval**. Before the approval, the list shows only an approval message.

A repository `main` job that `Jobs/release` did not start cannot release. A manual **Build with Parameters** with `RELEASE_VERSION` fails before any pod starts.

### What happens

In `Checkout`, `releasePipeline.prepare` runs in the `tools` container. It does these checks:

- `RELEASE_VERSION` must be `X.Y.Z`.
- The tag must not exist on `origin`.
- `RELEASE_VERSION` must be greater than the highest `X.Y.Z` tag on `origin` (`0.0.0` when there is no release). The version file is not compared, because on `main` it holds the last build version.
- An existing `CHANGELOG.md` must have entries in `[Unreleased]`. Missing categories are allowed. A missing file is bootstrapped instead of rejected.

A failed check stops the build with the reason.

Then `prepare` does these steps on the local clone:

1. It moves the `[Unreleased]` entries under `## [<v>] - <YYYY-MM-DD>` (UTC date). Empty subsections of that release are removed. `RELEASE_NOTES`, when set, goes directly under that heading, before the subsections. Windows line endings in the notes become LF. Notes with a `#` or `##` heading fail the build.
2. It adds a new empty `[Unreleased]` section with `### Added`, `### Changed` and `### Fixed`.
3. It updates the compare links at the bottom. The previous version is the highest `X.Y.Z` tag on `origin`.
4. It writes `<v>` to `charts/Chart.yaml` when the repo has a chart, to `gradle.properties` for Java repos, and to the root `package.json` for Node repos. A Java or Node repo with a chart gets both updates. Upstream `appVersion` values are not changed.
5. When `helm-image-tag-path` is configured, it writes `<v>` to that field in `charts/values.yaml`. It does not append a digest.

For a missing changelog, it creates the standard introduction, all three empty Unreleased headings, and a dated release heading with no categories or invented entries. It adds the same release and comparison links as for an existing changelog. It does not invent historical release sections.

Nothing is committed, tagged or pushed during preparation.
All later stages use the version `<v>`. The image builder receives the prepared source and build outputs from the main pod.

After the artifact uploads and checks, `Release` runs `releasePipeline.publish`:

1. Commit only the prepared changelog, version files and configured chart image values as `release: <v>`, authored by `raulstechtips-jenkins[bot]`.
2. Create the annotated tag `<v>` on that commit. Checking out the tag shows the updated changelog and clean chart image tag.
3. Push `main` and the tag in one atomic push.

Only after that push succeeds does `Argo deploy` update cluster-config.
The image is uploaded before its image scan, and the chart is uploaded before its chart scan. These scans block release publication and deployment, but a failed scan can leave uploaded artifacts.

### Re-run a failed release

If a release fails before the atomic source push succeeds, its release commit and tag are not published. Images or charts can already have been uploaded. Check the failed stage before retrying.

1. Find the cause in the build log.
2. Fix the cause on `main` with a normal PR, if a fix is needed.
3. Run `Jobs/release` again with the same `BUMP`. No tag was pushed, so it calculates the same version.

When `main` moves during the release build, the atomic push is rejected.
Then the build fails and nothing is tagged.
Run the release again after checking any uploaded artifacts.

If only `Argo deploy` fails after the source push succeeds, the release already exists. Do not rebuild or overwrite that release version: `prepare` rejects an existing tag. Retry only the cluster-config update to the verified chart version, through the existing deployment process. This change does not add a separate deployment retry job.

## 8. Registries and credentials

`resources/dev/raulstechtips/jenkins/registries.yaml` defines the publish targets.
Each target has `host`, `image-prefix`, `chart-repo` and `credentials-id`.

| Target | Credentials ID | Use |
| --- | --- | --- |
| `ghcr` | `ghcr-push` | Push and pull images and charts on GHCR. |
| `harbor` | `harbor-push` | Push and pull images and charts on Harbor. |
| (none) | `github-app` | Release tag check and push, the latest release lookup, the chart version commit, the Argo deploy commit to `cluster-config`, and the git dependencies of python and node build and test commands. The GitHub App installation must include every private repo that a python or node project depends on. |
| (none) | `renovate-github-app` | Renovate branches and PRs. It is a separate GitHub App, because Jenkins does not build commits by `raulstechtips-jenkins[bot]`. Its installation selects the repositories that Renovate can read and change. |

Each credential is a Jenkins "username with password" credential.
`withRegistryLogin(target) { ... }` binds the credential of a target as `REG_USER` and `REG_PASS`.
Use these variables only inside single-quoted `sh` scripts.
Start each such script with `set +x`.
Never put a secret in a Groovy string.

## 9. Test a library branch from a consumer branch

1. Push your library branch.
2. In the consumer repo, make a branch with a valid name, for example `feature/DEVSECOPS-99-try-lib`.
3. Change the first line of its `Jenkinsfile` to the library branch:

   ```groovy
   @Library('jenkins-shared-library@<branch>') _
   clusterConfigurablePipeline()
   ```

4. Push the consumer branch and look at its Jenkins build.
5. Don't merge this change. Put back the release tag before you merge the consumer branch.

## 10. Add a new step

1. Add one var file, `vars/<stepName>.groovy`, with a `call(Map cfg)` method.
2. Add its test, `test/groovy/vars/<StepName>Test.groovy`. Every var must have a test with this name.
3. Add the flag or key to `ConfigSchema` in `src/dev/raulstechtips/jenkins/config/ConfigSchema.groovy`. Add any cross-key rule to `ConfigValidator`, with a test.
4. Add or reuse a step id in `PipelineSteps.RULES` in `src/dev/raulstechtips/jenkins/helpers/PipelineSteps.groovy`. Each immutable row can use `flag`, `alsoFlag`, `unlessFlag`, `on` (build kinds) and `needs` (a named precondition). Add its truth-table cases to `PipelineStepsTest`. Call the step from a declared stage with `when { expression { PipelineSteps.shouldRun(cfg, '<step-id>') } }`. The helper checks `skipAll`. Keep `beforeAgent true` on stages with their own agent. Add the id to the pipeline's Checkout `plan` list in stage order. The plan echo uses the inputs available at Checkout; later stages check the rules again with their current inputs.
5. Document the key in section 3 and the flag in section 4 of this README.
6. Add a bullet to `CHANGELOG.md` under `[Unreleased]`.

Follow these code rules:

- Keep `src/` classes pure. They don't call Jenkins steps, and they implement `Serializable`.
- Use only Groovy 2.4 syntax.
- A step var doesn't call another step var. The pipelines, `helmTest` and `withRegistryLogin` are the exceptions.

### Quoting rule

Each value from the config, a file, tool output or an API goes into `sh` as one POSIX single-quoted word.
This includes paths, names, namespaces, image refs, versions and `yq` paths.
Use `ShellQuote.quote(value)` from `dev.raulstechtips.jenkins.helpers.ShellQuote`.
It writes each embedded `'` as `'\''`.
A null value makes it throw an error.
You can also pass the value with `withEnv` and use `"$VAR"` in a single-quoted script.
Add a test that proves a space, `;`, `$(...)` or a quote in the value stays inert.

## 11. Local commands

The build uses Groovy 2.4.21 and a Java 21 toolchain.

Run the tests:

```sh
./gradlew test
```

Run the full build:

```sh
./gradlew build
```

Run the release integration checks on a machine with Git, yq v4 and Helm 3:

```sh
./gradlew releaseIntegrationTest
```

These checks run real release preparation, chart packaging and atomic Git pushes
against temporary local repositories. They do not contact GitHub or a registry.
They are separate from `test` because the Jenkins `jdk` container does not include
yq and Helm. Run both checks before changing the release process:

```sh
./gradlew build releaseIntegrationTest
```

Use `--no-daemon` when other Gradle builds run on the same machine.
