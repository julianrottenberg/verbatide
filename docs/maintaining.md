# Maintaining Verbatide

What a maintainer needs to know: where things live, how to build and release, and the invariants not to break. Read this with [README.md](../README.md), [architecture.md](architecture.md) and [security.md](security.md).

Last updated against `versionName 0.13.0` (`versionCode 43`), package `com.julianrottenberg.verbatide`.

## Where things are

- **Canonical repo:** <https://git.julianrottenberg.com/julianrottenberg/verbatide>
- **Issues:** <https://git.julianrottenberg.com/julianrottenberg/verbatide/issues>
- **Releases:** <https://git.julianrottenberg.com/julianrottenberg/verbatide/releases>
- **GitHub:** <https://github.com/julianrottenberg/verbatide> is a read-only mirror. Do not treat a push there as landing the change.
- **CI:** `.github/workflows/build.yml`, executed by the Forgejo runner. The same file is written to run on GitHub, but Forgejo publishes the release.
- **Signing:** the keystore exists only as CI secrets (`ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`). Losing it means every installed user must uninstall once to move to a new key.

## Build and test

```bash
export ANDROID_HOME=/path/to/android-sdk
./gradlew assembleDebug
./gradlew testDebugUnitTest
```

JDK 17+, SDK platform 37, build-tools 36. The debug APK is `app/build/outputs/apk/debug/app-debug.apk`. The `Makefile` uses `JAVA_HOME`/`ANDROID_HOME` from the environment and falls back to the default SDK location for macOS or Linux.

Release builds need the CI key and R8; `assembleRelease` without the key produces an unsigned APK. Do not ship it.

## What the app is now

A single `ComponentActivity` (`MainActivity`) hosting `VerbatideApp()`, plus one `AccessibilityService` (`WhisperAccessibilityService`) that does the actual work while another app is in front. The service owns lifecycle, recording, the bubble (`BubbleOverlay`, `BubbleView`), focus tracking (`FocusTracker`) and the Quick Settings tile. Everything after the recorder stops (transcription, cleanup, insertion, history) is `DictationPipeline`, a plain Kotlin class whose Android dependencies come in through small interfaces implemented in `DictationSeams.kt`; `DictationPipelineTest` drives it on the JVM. See [docs/architecture.md](architecture.md). Every screen is Compose; no View-based activities remain.

Detailed map: [docs/architecture.md](architecture.md).

## Current state, honestly

All screens are Compose, and settings import is reviewed before it is applied.

| Area | State |
|---|---|
| Dictate / Home | Compose, working |
| History tab | Compose, working: day grouping, search, detail sheet, diff, clear-all |
| Settings root | Compose, working |
| Transcription | Compose, working: engine switch, model manager, language, provider chain |
| Cleanup | Compose, working: switch, levels, guard, reasoning, chain, "Try it" |
| Personalize | Compose hub, working; Dictionary and App tones are Compose children |
| Dictionary | Compose, working: toggle, add/edit/delete with undo |
| App tones | Compose, working: built-in and custom tones, per-app assignment, staged edits |
| Privacy & data | Compose, working for history/recording/clipboard/key status and export |
| Settings export | Compose screen: keyless plain JSON, or password-encrypted with keys; includes tones and dictionary |
| Import review | Working: `SettingsBackup.plan` describes, `apply` writes only after confirmation |
| Diagnostics | Compose, working: usage check, benchmark, log viewer |
| About | Compose, working |
| Provider chains / health / daily check | Working |
| fal.ai, MiniMax, Mistral quirks | Working, see providers doc |
| Model downloads | Working: pinned SHA-256 and size, staging directory, completion marker |

## Invariants: do not break these casually

1. **Target captured at stop.** `stopAndTranscribe` captures the field and hands it to `DictationPipeline.start`; `TextInjector.stillThere` checks it again before insertion. No window-wide search at delivery time.
2. **Password fields are never targets.** `TextInjector.isTextInput` rejects them; the bubble uses the same predicate.
3. **On-device fails closed.** No audio leaves the phone when the model is missing unless `KEY_LOCAL_CLOUD_FALLBACK` is on, and the user is told when it is used.
4. **Cleanup is off by default; Light is the default level.** The transcript is framed in `<transcript>` tags. `CleanupGuard` rejects over-editing and the original words are inserted. Numbers the speaker said must all still appear, the count of hard negations must be unchanged, and a filler-only transcript may only come back empty. Re-running cleanup from History uses the same check.
5. **Keys are per provider and per purpose.** The `_owner` stamp on the shared slot is load-bearing. Do not remove it. Imports never write a shared slot or an `_owner` stamp.
6. **Accessibility events stay narrow.** No text-change or selection-change subscriptions. Adding them changes the privacy story and needs a docs update.
7. **Backup exclusion is two files.** `backup_rules.xml` and `data_extraction_rules.xml` must list the same exclusions; one silently drifted before.
8. **No analytics, ads, accounts or crash reporting.**
9. **No personal email address in the repo.** The contact point is the issue tracker.
10. **Forgejo is canonical, GitHub is a mirror.**
11. **`versionCode` increases monotonically.** Android rejects an in-place update otherwise.
12. **Model archives are pinned by SHA-256 and size.** A catalog entry without both is a bug, not a fallback.

## Legacy names that are not bugs

- The plain prefs file is still `phonewhisper`. Renaming it without a migration loses every setting.
- The encrypted key file is `verbatide_keys` (`KeystoreStore`), and the slots are `stt_api_key_*` / `chat_api_key_*`. The pre-0.12 file `phonewhisper_secure` is deleted on first use.
- The fal storage upload names files `phonewhisper-<timestamp>.wav`. It is a server-side filename, not branding.

## Common changes

- **Provider:** `ProviderConfig.kt` (enum, defaults, `fromString`, URL/model resolvers), then the client if it is not OpenAI-compatible, then [docs/providers.md](providers.md).
- **Cleanup behaviour:** `CleanupLevel.kt` prompts and `maxChange`, `CleanupGuard.kt`, `PostProcessor.kt` (`withTone`, `withLanguageGuard`, `withKeepTerms`, `applyReasoning`).
- **Failover:** `FallbackPolicy.kt` holds the accept / try-next / fail rules for both transcription and cleanup; `ProviderHealth.classify` decides which errors park a provider.
- **Insertion:** `TextInjector.kt` only. Read the class comment first; each rule fixes a real failure.
- **Settings export/import:** `SettingsBackup.kt` allowlists and the `plan`/`apply` split. A new pref that affects privacy must be added to the export or a restore silently changes behaviour; a new secret slot needs the same URL/host treatment.
- **UI:** routes in `ui/VerbatideApp.kt`, screens in `ui/screens/`, shared components in `ui/components/`.
- **Model catalog:** `ModelDownloader.kt`; keep the archive names identical to the sherpa-onnx release assets, and give every entry its real `sha256` and `sizeBytes`.

## Testing notes

- `CleanupTest`, `PostProcessorTest`, `VoiceCommandsTest`, `DictionaryTest`, `ModelDownloaderTest`, `ModelFilesTest`, `TranscriberClientTest`, `RetentionAndBackupTest`, `ToneManagerTest`, `HistoryTest`, `LocalDataCryptoTest`, `WavWriterTest`, `TextDiffTest`, `FallbackPolicyTest`, `FallbackProviderTest`, `HttpBodiesTest` and `SettingsLogicTest` cover the pure logic.
- `CleanupGuard`, `BackupCrypto` and the import planner (`BackupPlanTest`) have dedicated tests.
- Screenshot tests need `-Pverbatide.screenshots` and more memory than the 2 GiB CI container.
- The instrumented suite (`app/src/androidTest`) runs on an emulator or phone with `scripts/device-tests.sh`: the Keystore store, `SecurePrefs`, the accessibility service with the bubble and `TextInjector`, the silence path and local transcription with real models. CI only compiles it. Run it before a release; see [build-and-ci.md](build-and-ci.md#instrumented-tests-on-a-device). `scripts/measure-performance.sh` produces the numbers in [performance.md](performance.md).

## Release checklist

1. Bump `versionCode` and `versionName` in `app/build.gradle.kts`.
2. Update `SECURITY.md` if the supported series changes.
3. Run `./gradlew testDebugUnitTest` and, with an emulator or phone connected, `scripts/device-tests.sh`.
4. Commit, push to Forgejo `main`.
5. Tag `vX.Y.Z` and push the tag.
6. Read the release job. On failure the workflow files the log as an issue; Forgejo 1.22 has no job-log API.
7. Confirm the release has `verbatide-vX.Y.Z.apk`.

## Open threads

- The instrumented tests are not run by CI (no KVM on the runner); they are run by hand before a release.
- The landing page and docs are static HTML, so a UI change that affects user-visible flow needs them edited by hand.

## Credit and license

Built on Phone Whisper by kafkasl. Keep that attribution.

Apache License 2.0 (`LICENSE`), as required by upstream Phone Whisper, which is Apache-2.0. `NOTICE` carries the attribution and the bundled components. Keep both files in every release.
