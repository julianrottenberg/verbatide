# Verbatide handoff

State of the project for whoever picks it up next. Read this with [README.md](README.md), [docs/architecture.md](docs/architecture.md) and [docs/security.md](docs/security.md).

Last updated against `versionName 0.11.0` (`versionCode 41`), package `com.julianrottenberg.verbatide`.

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

JDK 17+, SDK platform 37, build-tools 36. The debug APK is `app/build/outputs/apk/debug/app-debug.apk`. The `Makefile` still hardcodes macOS Homebrew paths; use Gradle directly unless you fix them.

Release builds need the CI key and R8; `assembleRelease` without the key produces an unsigned APK. Do not ship it.

## What the app is now

A single `ComponentActivity` (`MainActivity`) hosting `VerbatideApp()`, plus one `AccessibilityService` (`WhisperAccessibilityService`) that does the actual work while another app is in front. The service owns the bubble, recording, transcription, cleanup, insertion and history. Compose handles settings; a set of legacy View activities still handles the screens that have not been ported.

Detailed map: [docs/architecture.md](docs/architecture.md).

## Current state, honestly

The Compose migration is half done. Do not document or assume otherwise.

| Area | State |
|---|---|
| Dictate / Home | Compose, working |
| Settings root | Compose, working |
| Transcription | Compose, working: engine switch, model manager, language, provider chain |
| Cleanup | Compose, working: switch, levels, guard, reasoning, chain, "Try it" |
| Personalize | Compose hub, working; its two child screens are not |
| Privacy & data | Compose, working for history/recording/clipboard/key status and export |
| Diagnostics | Compose, working: usage check, benchmark, log viewer |
| About | Compose, working |
| History tab | **Placeholder.** Working screen is `HistoryActivity` via Settings › All settings (old screen) |
| Dictionary screen | **Placeholder.** Working screen is `DictionaryActivity`, same route |
| App tones screen | **Placeholder.** Working screen is `TonesActivity`, same route |
| Import review | **Placeholder.** `ImportReviewDialog` applies nothing |
| Classic settings | `LegacySettingsActivity`, still the full old UI, still has plaintext key export and immediate import |
| Settings export | Compose screen: keyless plain JSON, or password-encrypted with keys |
| Provider chains / health / daily check | Working |
| fal.ai, MiniMax, Mistral quirks | Working, see providers doc |

## Invariants: do not break these casually

1. **Target captured at stop.** `pendingTarget = injector.captureTarget()` in `stopAndTranscribe`, and `TextInjector.stillThere` before insertion. No window-wide search at delivery time.
2. **Password fields are never targets.** `TextInjector.isTextInput` rejects them; the bubble uses the same predicate.
3. **On-device fails closed.** No audio leaves the phone when the model is missing unless `KEY_LOCAL_CLOUD_FALLBACK` is on, and the user is told when it is used.
4. **Cleanup is off by default; Light is the default level.** The transcript is framed in `<transcript>` tags. `CleanupGuard` rejects over-editing and the original words are inserted.
5. **Keys are per provider and per purpose.** The `_owner` stamp on the shared slot is load-bearing. Do not remove it.
6. **Accessibility events stay narrow.** No text-change or selection-change subscriptions. Adding them changes the privacy story and needs a docs update.
7. **Backup exclusion is two files.** `backup_rules.xml` and `data_extraction_rules.xml` must list the same exclusions; one silently drifted before.
8. **No analytics, ads, accounts or crash reporting.**
9. **No personal email address in the repo.** The contact point is the issue tracker.
10. **Forgejo is canonical, GitHub is a mirror.**
11. **`versionCode` increases monotonically.** Android rejects an in-place update otherwise.

## Legacy names that are not bugs

- The plain prefs file is still `phonewhisper`. Renaming it without a migration loses every setting.
- The encrypted prefs file is `phonewhisper_secure`, and the keys are `stt_api_key_*` / `chat_api_key_*`.
- Some unit tests still live under `com.kafkasl.phonewhisper`; they test current code.
- The fal storage upload names files `phonewhisper-<timestamp>.wav`. It is a server-side filename, not branding.

## Common changes

- **Provider:** `ProviderConfig.kt` (enum, defaults, `fromString`, URL/model resolvers), then the client if it is not OpenAI-compatible, then [docs/providers.md](docs/providers.md).
- **Cleanup behaviour:** `CleanupLevel.kt` prompts and `maxChange`, `CleanupGuard.kt`, `PostProcessor.kt` (`withTone`, `withLanguageGuard`, `withKeepTerms`, `applyReasoning`).
- **Insertion:** `TextInjector.kt` only. Read the class comment first; each rule fixes a real failure.
- **Settings export/import:** `SettingsBackup.kt` allowlists. If a new pref affects privacy, add it or a restore will silently change behaviour.
- **UI:** routes in `ui/VerbatideApp.kt`, screens in `ui/screens/`, shared components in `ui/components/`.
- **Model catalog:** `ModelDownloader.kt`; keep the archive names identical to the sherpa-onnx release assets.

## Testing notes

- `CleanupTest`, `PostProcessorTest`, `VoiceCommandsTest`, `DictionaryTest`, `ModelDownloaderTest`, `TranscriberClientTest`, `RetentionAndBackupTest`, `ToneManagerTest` cover the pure logic.
- `CleanupGuard` and `BackupCrypto` have dedicated tests.
- Screenshot tests need `-Pverbatide.screenshots` and more memory than the 2 GiB CI container.
- There is no instrumentation test suite; the accessibility service is verified by hand.

## Release checklist

1. Bump `versionCode` and `versionName` in `app/build.gradle.kts`.
2. Update `SECURITY.md` if the supported series changes.
3. Run `./gradlew testDebugUnitTest`.
4. Commit, push to Forgejo `main`.
5. Tag `vX.Y.Z` and push the tag.
6. Read the release job. On failure the workflow files the log as an issue; Forgejo 1.22 has no job-log API.
7. Confirm the release has `verbatide-vX.Y.Z.apk`.

## Open threads

- Port History, Dictionary and App tones to Compose, then remove the duplicate View activities and the "All settings (old screen)" row.
- Finish `ImportReviewDialog` against a planned `SettingsBackup.plan/apply` API; until then, import from the Compose screen does nothing.
- Decide what to do with the classic screen's plaintext key export. The safe end state is to remove it, not to document it.
- Model downloads are not checksum-verified.
- Add a `LICENSE` file. Until then the README says "ask before redistributing" and that is the honest position.

## Credit and license

Built on Phone Whisper by kafkasl. Keep that attribution.

No license file exists yet. Do not invent one.
