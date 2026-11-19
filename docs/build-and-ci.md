# Build and CI

## Building locally

- Requirements: JDK 17 or newer, the Android SDK with `platforms;android-37.0` and `build-tools;36.0.0`, and `ANDROID_HOME` pointing at it.
- Debug APK: `./gradlew assembleDebug`. Unit tests: `./gradlew testDebugUnitTest`. Release (R8, unsigned unless the CI keystore variables are set): `./gradlew assembleRelease`.
- Emulator builds: the APK is arm64-only. For an x86_64 emulator add `-Pverbatide.extraAbis=x86_64`.
- Robolectric tests: `./gradlew testDebugUnitTest -Pverbatide.robolectric` adds two groups to the JVM tests. `UiFlowsTest` drives the real Compose screens and checks the stored result (cleanup level, the confirmation before recordings are deleted, an import that moves the Custom endpoint removing its key, the setup checklist). `ScreenshotTest` renders every screen in light and dark, in German, at 200% font scale and at tablet width to `app/build/screenshots/`. Both are opt-in locally. CI runs `UiFlowsTest` in its own step with `-Pverbatide.testHeap=768m`, which fits the 2 GiB container; the screenshot suite needs more memory and stays local. Robolectric runs offline: its Android runtime jar (`android-all-instrumented`) is resolved by Gradle, so it is checksum-verified like every other dependency, instead of being downloaded by Robolectric at test time.

## CI

- Workflow: `.github/workflows/build.yml`, run by Forgejo Actions on `git.julianrottenberg.com` (canonical) and by GitHub Actions on the read-only mirror. Triggers: pushes to `main`, `v*` tags, pull requests, releases and manual dispatch. A newer push to the same branch or PR cancels the older run; tag runs are never cancelled.
- Job `build`: check that every identifier the docs name still exists (`scripts/check-doc-symbols.sh`), verify the wrapper jar and the vendored AAR, install the SDK packages (checksum-verified command-line tools when the runner has no SDK), `assembleDebug`, `testDebugUnitTest`, the Robolectric UI interaction tests, `lintDebug` (lint errors fail the job), an unsigned `assembleRelease` (so an R8 or shrinking failure shows up on every push, not first on a tag), rename the APK to `verbatide-v<version>.apk`. The artifact upload steps run on GitHub only (`if: github.server_url == 'https://github.com'`), because Forgejo does not implement the v4 artifact API.
- Job `release` (tags `v*` only): the same verification, then `assembleRelease` signed with the keystore from the `ANDROID_KEYSTORE_*` secrets. `apksigner verify` must then report a valid v2/v3 signature that is not a debug key; when the repository variable `SIGNING_CERT_SHA256` is set, the signer certificate must match it too. The job writes `verbatide-v<version>.apk.sha256`, and a plain `curl` step creates the release and uploads the APK and its checksum through the host's API. The release notes start with the SHA-256. The decoded keystore is deleted in an `if: always()` step.
- **Forgejo is canonical and publishes the release.** GitHub is a mirror; never commit there.
- The workflow must run unchanged on both hosts: plain `bash`, `coreutils` and `curl` only (no `python3`/`jq` on the Forgejo runner image), and no actions the Forgejo runner cannot fetch.
- **The runner container has 2 GiB and no swap.** Crossing that is an instant SIGKILL, reported by Gradle as "build daemon disappeared unexpectedly". `gradle.properties` therefore compiles Kotlin in-process (no second JVM), runs one worker, and sizes the single JVM at `-Xmx1g -XX:MaxMetaspaceSize=640m` with the serial collector; the unit-test JVM is capped at 512 MB. AGP 9 + Kotlin 2.4 + Compose need about 600 MB of metaspace (320 MB failed with `OutOfMemoryError: Metaspace`). The settings were checked locally with `systemd-run --user --scope -p MemoryMax=2G -p MemorySwapMax=0 ./gradlew ...`.
- Forgejo 1.22 has no job-log API, so on failure each job files its captured log as a repo issue, with every secret value replaced by `***`. Cancelled runs do not file issues. The probe workflows used to measure the container (`probe*.yml`) have been removed; their findings are the memory settings above.
- Branch protection on `main` (`protect-main`) blocks deletion and non-fast-forward pushes and requires the `build` check. Keep `versionCode` monotonic across tags.

## Supply chain

What is pinned and verified:

- **Actions by commit SHA.** Every `uses:` line names a full 40-character commit with the version as a trailing comment: `actions/checkout` v4.4.0 (`11d5960a…`), `actions/setup-java` v4.9.1 (`cf277c60…`), `actions/upload-artifact` v4.6.2 (`ea165f8d…`). A tag can be moved; a SHA cannot. Majors are not bumped by the pin.
- **Gradle distribution:** `distributionSha256Sum` in `gradle/wrapper/gradle-wrapper.properties`. A shell step also checks `gradle-wrapper.jar` against Gradle's published SHA-256 for the 9.9.1 wrapper before Gradle runs, in both jobs (a plain checksum rather than `gradle/actions/wrapper-validation`, because the Forgejo runner may not be able to fetch that action). Regenerate the wrapper with the new Gradle itself (`./gradlew wrapper --gradle-version X`, run twice) and update the hash from `services.gradle.org/distributions/gradle-X-wrapper.jar.sha256`.
- **Android SDK command-line tools:** the zip is checked against its SHA-256 (`2d2d5085…e258`) before it is unzipped. The check is in the SDK install step of both jobs.
- **Maven and plugin dependencies:** `gradle/verification-metadata.xml` pins the SHA-256 of every artifact the build resolves (about 430 components), and Gradle refuses any artifact that doesn't match, locally and in CI. After changing a dependency, regenerate it with `./gradlew --write-verification-metadata sha256 assembleDebug assembleRelease testDebugUnitTest` and review the diff before committing.
- **Vendored AAR:** `app/libs/SHA256SUMS` is verified with `sha256sum -c` right after checkout, in both jobs.
- **Signing keystore:** the decoded keystore at `app/build/ci-keystore.p12` is deleted by an `if: always()` step at the end of the release job. The failure reporter replaces every secret value the job holds with `***` before posting the log, and also masks anything shaped like a provider key or bearer token.

How to update a pin:

1. Resolve the tag: `git ls-remote https://github.com/<owner>/<repo> refs/tags/<tag>`. For an annotated tag use the `^{}` line, which is the commit.
2. Replace the SHA and the version comment in every workflow that uses the action (`grep -rn "uses:" .github/workflows`). Keep the major version unless you are deliberately upgrading it.
3. SDK zip: download it into an empty directory, run `sha256sum` on it, and update the hash in both install steps of `build.yml` (and the date in the comment).
4. AAR: replace the file in `app/libs/`, then regenerate the sums with `cd app/libs && sha256sum *.aar > SHA256SUMS`.
5. Gradle: run `./gradlew wrapper --gradle-version <version>`, which rewrites `distributionUrl` and `distributionSha256Sum` and the wrapper jar together. Commit all three.
