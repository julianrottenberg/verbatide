(remote-only)

- **Host has no JDK/SDK** — `make build`/`./gradlew` on host will fail. Use `gh` + Actions.
- Workflow: `.github/workflows/build.yml` (`build` + `release`, `tags ["v*"]`, `workflow_dispatch`). Build: `assembleDebug` + `testDebugUnitTest` + `upload-artifact`. Release: same build + a plain `curl` step that creates the release and uploads the APK.
- **Forgejo is canonical, and it publishes the release.** The repo lives at `git.julianrottenberg.com/julianrottenberg/verbatide`; Forgejo Actions builds and signs the APK for every `v*` tag. GitHub is a mirror — pushing there means committing to a repo that is not the source of truth.
- The workflow must run on both hosts unchanged, which constrains what it may use: no `softprops/action-gh-release` (the Forgejo runner cannot pre-clone it), no `actions/upload-artifact` (v4's artifact API is GitHub-only), and no `python3`/`jq` (absent from the Forgejo runner image). Plain `bash`, `coreutils`, and `curl` only.
- **The runner container has 2 GiB and no swap.** Crossing that is an instant SIGKILL, which Gradle reports as "build daemon disappeared unexpectedly". The Kotlin compile daemon is a second JVM, so `gradle.properties` pins `kotlin.compiler.execution.strategy=in-process`, a 640 MB heap, 320 MB metaspace and one worker. Keep those in `gradle.properties`: the Kotlin plugin does not reliably read the strategy from a `-D` system property.
- Manual probe workflows were used for that blindness: `probe.yml` printed the runner's free/nproc/cgroup/df, `probe2.yml` printed `oom_kill`, swap-in/out and the job's own cgroup accounting. Both posted an issue and ran only on `workflow_dispatch`. `probe.yml`, `probe2.yml` and `probe3.yml` were removed once the investigation finished; the findings above stand.
- Forgejo 1.22 exposes no job-log API and the runner host is not reachable from the dev laptop, so a red run is invisible. The release step tees its output and, on failure, files that log as a repo issue — read the issue, not the Actions UI, when a tag run goes red.
- **APK naming is currently broken** — `app/build.gradle.kts` `androidComponents` used `verbatide-v${'$'}{v.versionName}` which literalized to `verbatide-.v.versionName.apk` (v0.9.7). Attempted fix to `verbatide-` + `variant.versionName.get()` hit `Unresolved reference: versionName`. Reverted to a workflow copy step `cp app-debug.apk verbatide-v${VER}.apk` before upload/release. Latest releases are single-file `verbatide-v*.apk` since v0.9.12 (v0.9.11 shipped both `app-debug.apk` + `verbatide-v0.9.11.apk`). Revisit by fixing the AGP `androidComponents` correctly or keeping the `cp` rename — don't re-introduce the literal.
- Branch protection: repo is `julianrottenberg/verbatide` (redirect from `phone-whisper-fork`), `main` has ruleset `protect-main` — blocks deletion/`non_fast_forward` + requires `build` check. Solves earlier `Dependabot Updates` 404 on push (push checks are `build`, not dynamic Dependabot name).
- `main` currently `v0.9.12` (`27`) is `Latest`. Some tags had versionCode regressions (`v0.9.3` shipped `16/0.8.0` after a `git reset --hard 6ca4eed` rewind) — keep monotonic.

## Supply chain

What is pinned and verified:

- **Actions by commit SHA.** Every `uses:` line names a full 40-character commit with the version as a trailing comment: `actions/checkout` v4.4.0 (`11d5960a…`), `actions/setup-java` v4.9.1 (`cf277c60…`), `actions/upload-artifact` v4.6.2 (`ea165f8d…`). A tag can be moved; a SHA cannot. Majors are not bumped by the pin.
- **Gradle distribution:** `distributionSha256Sum` in `gradle/wrapper/gradle-wrapper.properties`. A shell step also checks `gradle-wrapper.jar` against Gradle's published SHA-256 for the 9.9.1 wrapper before Gradle runs, in both jobs (a plain checksum rather than `gradle/actions/wrapper-validation`, because the Forgejo runner may not be able to fetch that action). Regenerate the wrapper with the new Gradle itself (`./gradlew wrapper --gradle-version X`, run twice) and update the hash from `services.gradle.org/distributions/gradle-X-wrapper.jar.sha256`.
- **Android SDK command-line tools:** the zip is checked against its SHA-256 (`2d2d5085…e258`) before it is unzipped. The check is in the SDK install step of both jobs.
- **Vendored AAR:** `app/libs/SHA256SUMS` is verified with `sha256sum -c` right after checkout, in both jobs.
- **Signing keystore:** the decoded keystore at `app/build/ci-keystore.p12` is deleted by an `if: always()` step at the end of the release job. The failure reporter replaces every secret value the job holds with `***` before posting the log.

How to update a pin:

1. Resolve the tag: `git ls-remote https://github.com/<owner>/<repo> refs/tags/<tag>`. For an annotated tag use the `^{}` line, which is the commit.
2. Replace the SHA and the version comment in every workflow that uses the action (`grep -rn "uses:" .github/workflows`). Keep the major version unless you are deliberately upgrading it.
3. SDK zip: download it into an empty directory, run `sha256sum` on it, and update the hash in both install steps of `build.yml` (and the date in the comment).
4. AAR: replace the file in `app/libs/`, then regenerate the sums with `cd app/libs && sha256sum *.aar > SHA256SUMS`.
5. Gradle: run `./gradlew wrapper --gradle-version <version>`, which rewrites `distributionUrl` and `distributionSha256Sum` and the wrapper jar together. Commit all three.
