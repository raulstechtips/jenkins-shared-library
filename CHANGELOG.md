# Changelog

All notable changes to this project are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

### Added

### Changed

- Dependency updates
  - Upgrade `com.cloudbees:groovy-cps` from `4412.v58130db_d7092` to `4414.v5ce20cc6438e`.

- Dependency updates
  - Upgrade `pgsty/mc` from `RELEASE.2026-12-16T00-00-00Z` to `RELEASE.2026-12-26T00-00-00Z`.
  - Upgrade the `renovate/renovate` image from `45.51.1` to `45.56.2`.

### Fixed

- Hotfix: Give the Renovate GitHub App token to git in the commands that Renovate starts, so pnpm can update lockfiles that have dependencies from private GitHub repositories.

## [2.1.1] - 2026-12-30

### Changed

- Hotfix: Write the release version to the top-level `version` of the root `package.json` in Node release runs, and add the field when it is missing.

## [2.1.0] - 2026-12-30

### Changed

- Hotfix: Run `helm-install` on `main` builds, so a `main` build redeploys the service to dev. Release runs still skip it.

- [DEVSECOPS-251](https://raulstechtips.atlassian.net/browse/DEVSECOPS-251)
  - Run OpenGrep only when SonarQube imports its report. It no longer runs when `sonarqube` is `false` or in a fork PR.
  - Scan only the chart images that the default `values.yaml` enables. The `charts/ci` and `helm-overrides` renders are now only for `helm-test`.

### Fixed

- [DEVSECOPS-251](https://raulstechtips.atlassian.net/browse/DEVSECOPS-251)
  - Scan a separate checkout of the commit with OpenGrep and SonarQube on branch builds, as on PR builds. OpenGrep scanned the `.next` build output of `serenewealth-front-end`, and its rule timeouts failed the build.

### Removed

- [DEVSECOPS-251](https://raulstechtips.atlassian.net/browse/DEVSECOPS-251)
  - Remove the `Trivy chart scan` stage, `trivyChartScan` and `trivyConfigScan`. SecObserve now gets only image vulnerability reports. A repository without images skips the SecObserve security gate.

## [2.0.0] - 2026-12-28

Major dependency upgrades and bug fixes

### Changed

- Dependency updates
  - Upgrade the `renovate/renovate` image from `45.50.1` to `45.51.1`.

- Dependency updates
  - Upgrade the `alpine/k8s` image from `1.30.14` to `1.37.4`.
  - Upgrade `pgsty/mc` from `RELEASE.2026-11-12T00-00-00Z` to `RELEASE.2026-12-16T00-00-00Z`.

- Dependency updates
  - Upgrade the `renovate/renovate` image from `45.50.0` to `45.50.1`.

- Dependency updates
  - Upgrade the `node` image from `24.24.0-bookworm` to `26.15.1-bookworm`.

- Dependency updates
  - Upgrade `gradle` from `8.14.9` to `9.9.4`.

- [DEVSECOPS-31](https://raulstechtips.atlassian.net/browse/DEVSECOPS-31)
  - Permit Renovate to run `plugins/lock.sh`, which writes the plugin lock of the `jenkins` repository. The rule that runs it belongs in the `renovate.json` of that repository.
  - Run Renovate on every repository of its GitHub App, also without a `renovate.json`. All repositories get the shared rules of `platform-operations`, and Renovate stops if it cannot read them.
  - Let Renovate update `mc` in `tools.yaml`. It reads the versions and checksums from the GitHub releases of `pgsty/mc`, and all updates are non-major.
  - Let Renovate update `alpine/k8s` to new minor versions. The image stayed on Kubernetes `1.30`, but the clusters run `1.37`.
  - Keep `eclipse-temurin` on Java 21 in `renovate.json`.
  - Return the `jdk` image from Java 25 to `21.0.13.1_2-jdk`. The Java 25 image has no `curl`, which the SecObserve tests need.

- Dependency updates
  - Upgrade the `eclipse-temurin` image from `21.0.13.1_2-jdk` to `25.0.5.1_2-jdk`.

- Dependency updates
  - Upgrade `org.junit.jupiter:junit-jupiter` from `5.14.5` to `6.1.3`.

- Dependency updates
  - Upgrade `com.cloudbees:groovy-cps` from `4177.vb_203fe395445` to `4412.v58130db_d7092`.

- Dependency updates
  -  Upgrade the `alpine/helm` image from `3.22.2` to `4.3.3`.

- Dependency updates
  - Upgrade `Infisical/cli` from `v0.45.14` to `v0.46.4`.
  - Upgrade the `alpine/helm` image from `3.18.4` to `3.22.2`.
  - Upgrade the `debian` image from `a717a33` to `09afc60`.
  - Upgrade the `eclipse-temurin` image from `21.0.12.1_1-jdk` to `21.0.13.1_2-jdk`.
  - Upgrade the `ghcr.io/astral-sh/uv` image from `0.13.8-python3.13-trixie` to `0.14.0-python3.13-trixie`.
  - Upgrade the `ghcr.io/yannh/kubeconform` image from `v0.6.7-alpine` to `v0.8.0-alpine`.
  - Upgrade `gradle` from `8.14.3` to `8.14.9`.
  - Upgrade the `martizih/kaniko` image from `v1.28.6-debug` to `v1.29.4-debug`.
  - Upgrade the `node` image from `24.22.3-bookworm` to `24.24.0-bookworm`.
  - Upgrade `opengrep/opengrep` from `v1.32.0` to `v1.33.1`.
  - Upgrade the `renovate/renovate` image from `45.49.6` to `45.50.0`.
  - Upgrade the `sonarsource/sonar-scanner-cli` image from `12.1.0.3225_8.0.1` to `12.5.0.4351_8.5.0`.
  - Upgrade `org.junit.jupiter:junit-jupiter` from `5.14.4` to `5.14.5`.
  - Upgrade `org.yaml:snakeyaml` from `2.5` to `2.7`.
  - Upgrade `com.lesfurets:jenkins-pipeline-unit` from `1.29` to `1.32`.

### Fixed

- [DEVSECOPS-31](https://raulstechtips.atlassian.net/browse/DEVSECOPS-31)
  - Install Corepack before `pnpm` runs. The Node.js 26 image does not include it, so `node` builds failed.
  - Remove `HELM_PLUGINS` from `helmUnitTest`. Helm 4 installed the plugin in another folder, so `helm unittest` was an unknown command.

## [1.3.0] - 2026-12-27

### Added

- [DEVSECOPS-31](https://raulstechtips.atlassian.net/browse/DEVSECOPS-31)
  - Add `renovate.json`, so Renovate updates the tools in `tools.yaml`, except `mc`.
  - Write one `Dependency updates` block in the `CHANGELOG.md` of each Renovate PR. The block starts from `main` on every run, so it has no duplicates and no conflicts.
  - Add `renovatePipeline()`, which opens dependency update PRs with Renovate every hour. Select `DRY_RUN` to only log the plan.

### Changed

- [DEVSECOPS-31](https://raulstechtips.atlassian.net/browse/DEVSECOPS-31)
  - Accept `renovate/<text>` branches. Their build version is `X.(Y+1).0-renovate-<hash5>-<n>`.

## [1.2.1] - 2026-12-18

Minor fixes

### Changed

- [DEVSECOPS-220](https://raulstechtips.atlassian.net/browse/DEVSECOPS-220)
  - Replace Infisical release sync mode `all` with `auto`. Each scheduled run creates at most one release branch. Manual `next` runs remain available between scheduled runs.

### Fixed

- [DEVSECOPS-220](https://raulstechtips.atlassian.net/browse/DEVSECOPS-220)
  - Increase the Jenkins Sonar scanner container memory limit from 4Gi to 6Gi.
  - Raise the Jenkins Sonar scanner container memory limit from 2Gi to 4Gi for large scans.
  - Prevent missing Git objects during Infisical release pushes. Check remote refs first, then fetch full history only for the base release and selected tags.

## [1.2.0] - 2026-12-17

Added SonarQube analysis

### Added

- [DEVSECOPS-250](https://raulstechtips.atlassian.net/browse/DEVSECOPS-250)
  - Resolve an existing SonarQube project with one lookup by GitHub repository URL instead of requiring a project key in each repository.
  - Run SonarQube analysis by default for branch and pull request builds. Set `pipeline-steps.sonarqube: false` to disable it.

### Changed

- [DEVSECOPS-250](https://raulstechtips.atlassian.net/browse/DEVSECOPS-250)
  - Import the validated OpenGrep report in SonarQube instead of sending it to SecObserve. Other scanner reports keep their existing destinations.

- Hotfix: Include images from `project-config.trivy-image-sources` in the existing Trivy image scan, even without a built image or chart, and enable it for the library's `tools.yaml`.

## [1.1.0] - 2026-12-16

Fixed build caching and minor scanning updates

### Changed

- Hotfix: Update Trivy from 0.70.0 to 0.77.0, which no longer crashes on the CSAF documents of the Rancher VEX repository, and run the Trivy image scan with `--ignore-unfixed` and `--vex repo`, with the repositories of the new `project-config.vex-repos` list first and the global Aqua VEX Hub from `trivy-vex-repos.yaml` last.

- [DEVSECOPS-220](https://raulstechtips.atlassian.net/browse/DEVSECOPS-220)
  - Separate the Trivy secret scan from the other Trivy scans with its own step flag, `pipeline-steps.trivy-secret-scan` (default `true`). The `Trivy secret scan` stage runs only on this flag, and `trivy-scan` now controls only the Trivy image and chart scans. The agent pod gets the `trivy` container when either flag is `true`. All pipelines, including `infisicalConfigurablePipeline`, use it, so the Infisical fork can set it to `false`, because upstream test fixtures contain keys.

### Fixed

- Hotfix: Run Kaniko with `FF_KANIKO_SCOPED_DOCKERIGNORE=true`, so an allowlist `.dockerignore` (`*` or `**` first) no longer drops `COPY --from` files from the layer cache key and publishes images with stale application code.

## [1.0.0] - 2026-12-11

### Added

- [DEVSECOPS-238](https://raulstechtips.atlassian.net/browse/DEVSECOPS-238)
  - Add `releaseJobPipeline` for the platform-operations job `Jobs/release`. It has an Active Choices drop-down list of the repositories whose `main` job has `RELEASE_VERSION`, `Major`, `Minor` and `Patch` radio buttons, and optional markdown `RELEASE_NOTES`. It bumps the highest `X.Y.Z` tag of the repository with the new `SemVer.bumpMajor` and `SemVer.bump`, then starts `raulstechtips/<repository>/main` with `RELEASE_VERSION` and `RELEASE_NOTES` and waits for it.
  - Add the `RELEASE_NOTES` parameter to the cluster, language and release pipelines. `releasePipeline.prepare` puts the notes under the release heading in `CHANGELOG.md` through `ChangelogUpdater.release`.

- [DEVSECOPS-242](https://raulstechtips.atlassian.net/browse/DEVSECOPS-242)
  - Publish a separate `SecObserve security gate` GitHub check with the branch or PR result, including a failed check in advisory mode without changing the build policy.
 
- [DEVSECOPS-219](https://raulstechtips.atlassian.net/browse/DEVSECOPS-219)
  - Add `releaseConfigurablePipeline()` for repos that only need the release, for example the Terraform and Packer module repos. It reads no config file. With `RELEASE_VERSION` on `main` it releases `CHANGELOG.md`, commits `release: X.Y.Z` and pushes `main` and the tag `X.Y.Z` from a pod with only the `tools` container. Push and PR builds skip the release stage before any agent starts and end with success.

- [DEVSECOPS-208](https://raulstechtips.atlassian.net/browse/DEVSECOPS-208)
  - Add `infisicalConfigurablePipeline()` for the Infisical fork. It builds only `release/vX.Y.Z` branches, with the version `<tag>-release-<head7>-<build number>`, removes the apt version pins from the image Dockerfile in the workspace (the Infisical CLI pin stays), runs the Trivy Dockerfile and image scans, and builds with Kaniko on the `builder-large` agent (10Gi memory request, 12Gi limit, from the `jenkins` chart). The build times out after 180 minutes.
  - Add `infisicalReleaseSyncPipeline(mode:, schedule:)` with the `MODE` parameter `next` or `all` (default from `mode`) and an optional cron `schedule`. It creates the missing `release/vX.Y.Z` branches in `raulstechtips/secrets-manager` from the upstream Infisical tags, and cherry-picks the commits of the previous release branch with `infisical-release-jenkins[bot]` as committer.
  - Add the optional `docker-image.build-args` list. Each `NAME=VALUE` entry becomes a Kaniko `--build-arg`, with the placeholders `${VERSION}`, `${GIT_COMMIT}` and `${GIT_URL}`. The cluster and language pipelines now record the checked-out commit and repo URL for these placeholders.

- [DEVSECOPS-193](https://raulstechtips.atlassian.net/browse/DEVSECOPS-193)
  - Add `createMinioBucketPipeline()` to create the MinIO bucket `NAME-ENVIRONMENT` with `ro` and `rw` users, policies and access keys. The keys go to Infisical under `/minio/users`. A second run changes nothing
  - Add `createMinioUserPipeline()` to create MinIO users and policies for the `BUCKETS` list, with the access keys in Infisical.
  - Add `rotateMinioKeysPipeline()` to create a new access key, write it to Infisical and remove the old keys.
  - Add `deleteMinioUserPipeline()` to remove the MinIO users, policies, access keys and Infisical folders after `CONFIRM_NAME` matches. The bucket stays.
  - Add extensible MinIO access levels. A new level needs one JSON template in `resources/dev/raulstechtips/jenkins/minio/policies/` and one line in `levels.yaml`, with no code change.

- [SWEALTH-333](https://raulstechtips.atlassian.net/browse/SWEALTH-333)
  - Add `pythonConfigurablePipeline()` and `nodeConfigurablePipeline()`, which share the stage body of `javaConfigurablePipeline()` through `languageConfigurablePipeline`. They accept the `python` and `node` config types with `build` and `build-command`, and run the build and test commands in a pinned uv (Python 3.13) or Node.js 24 container. Python commands fetch private GitHub dependencies with the `github-app` token through process-only git URL rewrites; node commands get pnpm from Corepack.

- [DEVSECOPS-62](https://raulstechtips.atlassian.net/browse/DEVSECOPS-62)
  - Add `updateInfisicalAuthPipeline()` for manual, selective updates to the existing Infisical credentials Secret and connection. Leave omitted fields unchanged, reject empty requests, and allow the connection name to be selected with `infisical-prod` as the default. The operation does not update Git.
  - Add `discoverJobsPipeline()` to discover `pipelines/*.Jenkinsfile` on `main` and create manual SCM jobs in the root `Jobs` folder. Derive display names from filenames, preserve runtime parameters and build history, disable jobs for removed files, and re-enable them when the files return. The fixed Job DSL script requires initial administrator approval; adding pipeline files does not require another approval.

- [DEVSECOPS-47](https://raulstechtips.atlassian.net/browse/DEVSECOPS-47)
  - Add the `argo-deploy-targets` config key, so that `argoDeploy` opens one dev deploy PR for each listed Argo file instead of only `argo/dev/<project-name>.yaml`.

- [DEVSECOPS-34](https://raulstechtips.atlassian.net/browse/DEVSECOPS-34)
  - Add the first shared library, including its pipelines, steps, release flow, config validation, and reference README.

### Changed

- [DEVSECOPS-238](https://raulstechtips.atlassian.net/browse/DEVSECOPS-238)
  - A release run is allowed only when `Jobs/release` started the build. The new `releaseRequest` var reads `RELEASE_VERSION` and `RELEASE_NOTES` and stops any other release build, also a manual one on `main`.

- [DEVSECOPS-243](https://raulstechtips.atlassian.net/browse/DEVSECOPS-243)
  - Build versions use one 5-character head commit hash. A pull request build no longer adds the base commit hash, and the Infisical release builds also use 5 characters. When the 5 characters are all digits and start with `0`, the `0` becomes the letter `o`, because SemVer does not allow a numeric pre-release part with a leading zero. Branch names are now `<type>/<KEY>[-<number>][-text]`, where `<KEY>` must be in `VersionCalculator.PROJECT_KEYS` (`DEVSECOPS`, `SWEALTH`) and the number is optional. The version has the type and the number, but not the key: `X.Y.Z-feature-243-abcde-7`, or `X.Y.Z-hotfix-abcde-7` without a number.

- [DEVSECOPS-239](https://raulstechtips.atlassian.net/browse/DEVSECOPS-239)
  - `argoDeploy` has no default target. A `main` build updates only the dev apps in `argo-deploy-targets`. A release run updates only the prod apps in the new `argo-release-targets`, with one `cluster-config` pull request for each target on the branch `release/<project-name>-<target>-<version>`. It no longer writes the release version to `argo/dev`. An empty list skips the update. A bad target (missing file, no chart source, or more than one chart source) no longer fails the build: the other targets are updated and the stage is marked `UNSTABLE` with a warning. The new `argo-all-chart-sources` (default `false`) updates every source with the chart in a target file, for apps such as `infisical-gateway`.

- [DEVSECOPS-242](https://raulstechtips.atlassian.net/browse/DEVSECOPS-242)
  - Default `security-gate-fail` to `false`. Failed SecObserve gates remain visible as failed GitHub checks while builds and delivery continue. Set `true` explicitly to block delivery. Operational errors and secret findings still fail the build.

- [DEVSECOPS-218](https://raulstechtips.atlassian.net/browse/DEVSECOPS-218)
  - Run feature-branch Helm installs before the SecObserve gate. Keep chart version updates, release publication and Argo deployment after the gate. Rename `security-gate-fail-on-failure` to `security-gate-fail`, with the default still `true`.
  - Move OpenGrep, image vulnerability and chart configuration scans after artifact publication. Keep the secret scan as a separate early stage and remove Dockerfile scanning. Use a SecObserve product and branch gate instead of local severity lists; failed gates block by default, with a repository option for a stage-only warning. Include internal chart images and skip only images already scanned.

- [DEVSECOPS-235](https://raulstechtips.atlassian.net/browse/DEVSECOPS-235)
  - Run the Kaniko image build stages (`builder`, `builder-medium`, `builder-large`) in the `jenkins-builds` namespace with `namespace 'jenkins-builds'`. Kaniko runs as root, and the `jenkins` chart moves image builds there so the `jenkins` namespace can enforce Pod Security `restricted`. The Kubernetes plugin does not take the namespace from the `inheritFrom` template.

- [DEVSECOPS-232](https://raulstechtips.atlassian.net/browse/DEVSECOPS-232)
  - Push images and charts to, and scan them from, the production Harbor at `harbor.prod.raulstechtips.dev` after Harbor moved from dev to prod.

- [DEVSECOPS-229](https://raulstechtips.atlassian.net/browse/DEVSECOPS-229)
  - The MinIO jobs use the maintained `pgsty/mc` client `RELEASE.2026-11-12T00-00-00Z` instead of `minio/mc` `RELEASE.2025-08-13T08-35-41Z`. `installMinioTools` checks the SHA-256 of the `mcli` archive, unpacks it and installs `mcli` as `mc`, so the job scripts do not change.
  - The MinIO jobs use the PROD silo endpoint `https://s3-api.prod.raulstechtips.dev` instead of `https://s3-api.dev.raulstechtips.dev`.

- [DEVSECOPS-230](https://raulstechtips.atlassian.net/browse/DEVSECOPS-230)
  - `helmInstall` and `helmCleanInstall` install into the dev cluster with the kubeconfig in Infisical `dev:/admin/kubernetes/KUBECONFIG_ADMIN`, read with the `jenkins-infisical` credential by the new `withDeployKubeconfig` step, so they keep working after Jenkins moves to the PROD cluster. The kubeconfig stays in `/dev/shm` and is removed after the install.

- [DEVSECOPS-225](https://raulstechtips.atlassian.net/browse/DEVSECOPS-225)
  - Updated Infisical URL to Production Instance.

- [SWEALTH-380](https://raulstechtips.atlassian.net/browse/SWEALTH-380)
  - Build the image of the language pipelines (`pythonConfigurablePipeline`, `nodeConfigurablePipeline` and `javaConfigurablePipeline`) on the `builder-medium` agent (5Gi memory request, 7Gi limit, from the `jenkins` chart) instead of `builder` (4Gi limit), because Kaniko ran out of memory on the serenewealth-backend-service image.

- [DEVSECOPS-208](https://raulstechtips.atlassian.net/browse/DEVSECOPS-208)
  - `discoverJobsPipeline()` keeps the triggers that an operational pipeline declares, for example `triggers { cron(...) }`, when it refreshes the jobs. It no longer removes them. Discovery itself still adds no trigger, so jobs without a `triggers` block stay manual. The fixed Job DSL script changed, so it needs one new administrator approval.

- [DEVSECOPS-207](https://raulstechtips.atlassian.net/browse/DEVSECOPS-207)
  - Replace the MinIO `ACCESS` dropdown (`RO`, `RW`, `BOTH`) with one checkbox for each access level (`RO`, `RW`) in `createMinioBucketPipeline()`, `createMinioUserPipeline()`, `rotateMinioKeysPipeline()` and `deleteMinioUserPipeline()`. The checkboxes are not checked by default, and a build with no checked level fails before any MinIO or Infisical call. The bucket pipeline now creates only the checked levels, not always `ro` and `rw`. A new level needs one `booleanParam` line in each of the four pipelines.

- [SWEALTH-335](https://raulstechtips.atlassian.net/browse/SWEALTH-335)
  - Give node build and test commands the `github-app` token for git, as python commands have, and run them in the full `node:24.22.3-bookworm` image, which has git. pnpm can then install git dependencies from private GitHub repos.

- [DEVSECOPS-197](https://raulstechtips.atlassian.net/browse/DEVSECOPS-197)
  - Updated harbor from prod to dev. 

- [DEVSECOPS-192](https://raulstechtips.atlassian.net/browse/DEVSECOPS-192)
  - Prepare changelogs, chart and application versions, and clean image tags before builds. Bootstrap missing changelogs and publish the release commit and tag before updating cluster-config.
  - Transfer prepared source and Java build outputs to the image builder, run cluster unit tests before image publication, and remove digest pins from packaged and directly installed charts.

- [DEVSECOPS-190](https://raulstechtips.atlassian.net/browse/DEVSECOPS-190)
  - Resolve `helm-overrides` paths relative to `charts/` and run direct Helm installation from that directory, with override files before the namespace argument. Render and lint keep the combined override order from the repo root.

- [DEVSECOPS-191](https://raulstechtips.atlassian.net/browse/DEVSECOPS-191)
  - `argoDeploy` commits the new `targetRevision` straight to `cluster-config` `main` as the Jenkins bot, one commit for each target and one push, instead of opening a PR for each target. A rejected push is tried again, up to 3 times.
  - Calculate the build version from the highest `X.Y.Z` Git tag (`0.0.0` when there is no release) and increase the minor number, so the first build is `0.1.0-...`. The version files are no longer read for the build version.
  - On every `main` build where `charts/Chart.yaml` exists, commit the build version to `charts/Chart.yaml` as the Jenkins bot and push it to `main`. It has no flag. A failed push only logs a warning.
  - Skip every `main` build of a commit by the Jenkins bot, instead of only `release:` commits.
  - Compare `RELEASE_VERSION` with the highest release tag instead of the version file.
  - Set `gradle.properties` to `0.0.0`.

### Fixed

- [DEVSECOPS-238](https://raulstechtips.atlassian.net/browse/DEVSECOPS-238)
  - Recognize Pipeline upstream causes when checking that `Jobs/release` started a release. The exact class-name filter excluded these causes and rejected valid releases before the pipeline started.
  - Fix CHANGELOG Format

- [DEVSECOPS-242](https://raulstechtips.atlassian.net/browse/DEVSECOPS-242)
  - Include CloudNativePG `Cluster.spec.imageName` in chart image discovery so Trivy scans PostgreSQL images alongside container images.

- [DEVSECOPS-218](https://raulstechtips.atlassian.net/browse/DEVSECOPS-218)
  - Let manual builds run after Jenkins bot commits while automatic builds keep the loop-prevention skip. Apply the same rule to cluster, Java, Python and Node pipelines.

- [DEVSECOPS-208](https://raulstechtips.atlassian.net/browse/DEVSECOPS-208)
  - `infisicalReleaseSync` no longer uses the Groovy spread operator (`*.`), which Jenkins CPS rejects at compile time, so the release sync job can run. Update the `buildDockerImage` build-args test for the Kaniko cache flags.

- [DEVSECOPS-211](https://raulstechtips.atlassian.net/browse/DEVSECOPS-211)
  - Enable Kaniko RUN and COPY layer caching in the selected publish registry. GHCR takes priority when both GHCR and Harbor are selected. Reuse the existing registry credentials and a stable cache repository per image.

- [DEVSECOPS-205](https://raulstechtips.atlassian.net/browse/DEVSECOPS-205)
  - Make `createMinioBucketPipeline()` and `createMinioUserPipeline()` fail when a MinIO resource that they create already exists. Before the first change, the jobs check the bucket (bucket job only) and the policy and user of each level. When one or more exist, the build fails with the list of all existing resources and creates nothing. Existing resources are no longer skipped. The Infisical keys are not checked and are overwritten. The steps `minioEnsureBucket` and `minioEnsureAccess` are renamed to `minioCreateBucket` and `minioCreateAccess`, and the unused `MinioCommands.readKeyId` is removed.

- [DEVSECOPS-193](https://raulstechtips.atlassian.net/browse/DEVSECOPS-193)
  - Skip an existing MinIO policy by its name only. The MinIO jobs no longer read the policy content and no longer fail when the policy names other buckets, so a policy that was changed by hand stays as it is.
  - Read the `folderName` field of the Infisical folder list in the MinIO jobs. The jobs no longer try to create an existing folder, so `BOTH` and a second run work. The delete job now counts the subfolders and secrets of `/minio/users/NAME` correctly and keeps the folder when it is not empty.

- [DEVSECOPS-190](https://raulstechtips.atlassian.net/browse/DEVSECOPS-190)
  - Set the build version in the local chart before direct Helm installation, and render and lint the combined deployment override files in deployment order.

[Unreleased]: https://github.com/raulstechtips/jenkins-shared-library/compare/2.1.1...HEAD
[2.1.1]: https://github.com/raulstechtips/jenkins-shared-library/compare/2.1.0...2.1.1
[2.1.0]: https://github.com/raulstechtips/jenkins-shared-library/compare/2.0.0...2.1.0
[2.0.0]: https://github.com/raulstechtips/jenkins-shared-library/compare/1.3.0...2.0.0
[1.3.0]: https://github.com/raulstechtips/jenkins-shared-library/compare/1.2.1...1.3.0
[1.2.1]: https://github.com/raulstechtips/jenkins-shared-library/compare/1.2.0...1.2.1
[1.2.0]: https://github.com/raulstechtips/jenkins-shared-library/compare/1.1.0...1.2.0
[1.1.0]: https://github.com/raulstechtips/jenkins-shared-library/compare/1.0.0...1.1.0
[1.0.0]: https://github.com/raulstechtips/jenkins-shared-library/releases/tag/1.0.0
