# Contributing

Forgejo is the canonical home: <https://git.julianrottenberg.com/julianrottenberg/verbatide>. Issues and pull requests belong there. GitHub is a read-only mirror; a pull request opened there will not be merged.

Built on Phone Whisper by kafkasl.

## Get it running

Requirements: JDK 17 or newer, Android SDK platform 37 and build-tools 36, and `ANDROID_HOME` pointing at the SDK.

```bash
git clone https://git.julianrottenberg.com/julianrottenberg/verbatide.git
cd verbatide
./gradlew assembleDebug
```

The debug APK is `app/build/outputs/apk/debug/app-debug.apk`. For an emulator, add an ABI:

```bash
./gradlew assembleDebug -Pverbatide.extraAbis=x86_64
```

The `Makefile` still points `JAVA_HOME` and `ANDROID_HOME` at macOS Homebrew paths. On Linux, call `./gradlew` directly or fix those two variables; do not assume `make build` works.

## Tests

```bash
./gradlew testDebugUnitTest
```

Some tests exercise pure logic with a `FakePrefs`. The golden suite renders Home, Settings, History with two entries, Tones, Dictionary and Privacy in dark theme, Settings in light, and Home at 200% font scale. It compares each screen with its reference PNG:

```bash
./gradlew goldenScreenshotTest -Pverbatide.robolectric -Pverbatide.testHeap=768m
```

Each ARGB channel may differ by at most 8 levels. A larger difference fails the test and writes the actual image and a red diff to `app/build/screenshots/`. The references live in `app/src/test/resources/goldens/`. Time, timezone, locale, display size, font scale, animation settings and fixture data are pinned. Each screen runs in a fresh test JVM so native rendering state cannot leak into the next screen.

The older `ScreenshotTest` renders many more screens for visual review without comparing them. It remains opt-in:

```bash
./gradlew testDebugUnitTest -Pverbatide.screenshots --tests '*ScreenshotTest'
```

After an intentional visual change, inspect the actual and diff images. Re-record only if the new rendering is correct, then review the changed PNGs in Git:

```bash
./gradlew goldenScreenshotTest -Pverbatide.robolectric -Pverbatide.testHeap=768m -Pverbatide.recordScreenshots
```

Run the unit tests and golden comparisons before every push. CI also runs lint.

## Where things live

Everything is in `app/src/main/kotlin/com/julianrottenberg/verbatide/`.

| Area | Files |
|---|---|
| Entry and UI shell | `MainActivity.kt`, `ui/VerbatideApp.kt`, `ui/screens/*`, `ui/components/*`, `ui/theme/*` |
| Dictation service | `WhisperAccessibilityService.kt`, `BubbleOverlay.kt`, `BubbleView.kt`, `AudioCapture.kt`, `TextInjector.kt`, `FallbackPolicy.kt` |
| Transcription | `LocalTranscriber.kt`, `TranscriberClient.kt`, `FalTranscriber.kt`, `ModelDownloader.kt`, `ModelFiles.kt`, `HttpBodies.kt` |
| Cleanup | `CleanupLevel.kt`, `CleanupGuard.kt`, `PostProcessor.kt`, `AppTones.kt` |
| Providers | `ProviderConfig.kt`, `ProviderHealth.kt`, `QuotaChecker.kt` |
| Local data | `TranscriptionHistory.kt`, `RecordingStore.kt`, `Dictionary.kt`, `Diagnostics.kt`, `SecurePrefs.kt` |
| History UI | `ui/screens/HistoryScreen.kt`, `ui/screens/HistoryViewModel.kt`, `TextDiff.kt` |
| Backups | `BackupCrypto.kt`, `SettingsBackup.kt`, `ui/screens/ImportReview.kt` |
| Post-hoc runs | `RedoTranscribe.kt`, `RedoCleanup.kt`, `BenchmarkRunner.kt` |

Resources that matter: `res/xml/accessibility_service_config.xml`, `network_security_config.xml`, `backup_rules.xml`, `data_extraction_rules.xml`.

## Common changes

**A new provider.** Follow the checklist in [providers.md](providers.md#adding-a-provider). Resolution logic and failover classification need tests.

**A new cleanup level or prompt.** Add the enum entry in `CleanupLevel.kt` with its `maxChange`, then update `CleanupScreen`. Keep the `<transcript>` framing: it is what stops a dictated instruction from being executed by the model. Add a `CleanupGuard` test for the new ratio.

**A new pref.** Decide whether it belongs in `SettingsBackup`'s allowlists. If it affects privacy (retention, history, audio), it must be exported or the restore silently changes behaviour. The import review shows it as a normal change unless it needs a warning of its own.

**A new model.** Add it to `MODEL_CATALOG` with the sherpa-onnx archive name, its real `sha256` and `sizeBytes`, and make sure `ModelFiles.looksComplete` accepts its file layout.

**A new screen.** Add a route in `ui/VerbatideApp.kt`, build it from `ScreenScaffold` and the shared components, and use `remember*Pref` helpers rather than reading prefs directly in composition.

**Anything that inserts text.** Do not add a fallback that searches windows at insertion time. The captured-target rule exists because the old code could paste into another app.

## Style

- Kotlin, 4-space indent, trailing commas, expression bodies where the surrounding code uses them.
- Comments explain *why*, especially where a naive implementation was a security or correctness bug. Do not narrate what the line does.
- User-facing strings are sentence case, no exclamation marks, no "simply" or "just".
- No analytics, ad or crash-reporting SDK. No new permission without a documented reason.

## CI and releases

`.github/workflows/build.yml` runs on Forgejo and GitHub:

- On push to `main` and on pull requests: wrapper and AAR checks, `assembleDebug`, `testDebugUnitTest`, `goldenScreenshotTest` and `lintDebug`.
- On a `v*` tag: the same, then `assembleRelease` with the CI keystore, rename to `verbatide-v<versionName>.apk`, and publish a release through the host's API with `curl`.
- On failure: the captured log is posted as an issue, with secret values scrubbed.

Do not add `uses:` steps unless the action is available to the Forgejo runner. Do not add `python3` or `jq`; the runner image has neither. See [build-and-ci.md](build-and-ci.md) for the full pipeline and how to update pins.

Before tagging, bump `versionCode` and `versionName` in `app/build.gradle.kts`. Version codes must increase monotonically or Android refuses the in-place update.

## Documentation

Docs describe the code as it is, not as it is planned. Name the file where a claim can be checked. If a claim cannot be checked in `app/src/main`, leave it out. Do not add a sponsor link the project does not have. Keep `LICENSE` and `NOTICE` (Apache-2.0, inherited from Phone Whisper) in every release.
