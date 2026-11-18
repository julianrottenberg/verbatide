# Architecture

Verbatide is a single-activity Android app (minSdk 30) with one always-on accessibility service. The activity is the configuration surface; the service is the product. Transcription, cleanup and insertion all happen while another app is in front.

## The two halves

```
MainActivity (ComponentActivity)
  └─ VerbatideApp()                       Compose, NavHost, bottom tab bar
       ├─ Dictate  (HomeScreen)           setup checklist, try-it field, last dictation
       ├─ History  (placeholder)
       └─ Settings (SettingsScreen)
            ├─ Transcription             engine, models, language, provider chain
            ├─ Cleanup                   switch, levels, guard, reasoning, chain
            ├─ Personalize               dictionary / tones entries, voice commands
            ├─ Privacy & data            history, recordings, clipboard, keys, export
            ├─ Diagnostics               usage check, benchmark, log viewer
            └─ About                     version, source, releases, credits

WhisperAccessibilityService (AccessibilityService)
  ├─ BubbleView         the floating button, three visual modes
  ├─ AudioCapture       16 kHz mono PCM, hard 25 MB cap, live level
  ├─ TextInjector       capture the target field, insert, clipboard, delete-last
  ├─ LocalTranscriber   sherpa-onnx, lazy load, model swapping
  ├─ TranscriberClient  OpenAI-compatible multipart STT
  ├─ FalTranscriber     fal.ai storage upload + queue polling
  ├─ PostProcessor      chat cleanup, reasoning fields, language guard
  ├─ CleanupGuard       word-level edit check against the level
  ├─ DictionaryManager  replacements, vocabulary hints
  ├─ VoiceCommands      whole-utterance and inline commands
  ├─ HistoryManager     JSON history with retention
  ├─ RecordingStore     optional WAV per entry
  ├─ LogStore           bounded diagnostic log
  ├─ ProviderConfig     providers, chains, defaults, URL validation
  ├─ ProviderHealth     24 h blocks on 402/401/403
  └─ QuotaChecker       daily "can this account answer" probe
```

`MainActivity` does nothing but `enableEdgeToEdge()`, run the cleanup-prompt migration, and set `VerbatideApp()` as the content. Navigation, back stack and state restoration live in `ui/VerbatideApp.kt`.

## Dictation pipeline

1. **Entry point.** The bubble's `onClick`, the Quick Settings tile (`DictationTileService`), or the accessibility button callback all end in `toggleFromShortcut` → `onTap`.
2. **Start.** `startRecording` checks `RECORD_AUDIO`, opens `AudioCapture`, bumps `attemptToken`, and enters `RECORDING`. A ticker updates the elapsed time and warns 30 seconds before the size cap.
3. **Stop.** `stopAndTranscribe` captures `pendingTarget = injector.captureTarget()`, takes the token, and enters `TRANSCRIBING`. The capture runs on a worker thread.
4. **Transcribe.** `use_local` selects `transcribeLocal` or `transcribeApi`.
   - Local: waits for any in-flight model load, loads from disk if a model exists, decodes under `localLock`, and fails closed if nothing is loaded.
   - Cloud: builds the usable chain (health-ordered, key present, Custom URL set) and tries entries in order through `attemptStt`.
5. **Post-process.** `handleTranscriptionResult` applies dictionary replacements, then voice commands, then optional cleanup (`attemptCleanup` + `CleanupGuard`).
6. **Deliver.** `deliver` calls `injector.insert(pendingTarget, text, keepClipboard)`, records history, reports the outcome, and returns to `IDLE`.

`attemptToken` is the cancellation mechanism. Every stage receives the token it started with and drops its result if a newer dictation or a cancel has bumped it. That is what stops a late provider response from being inserted into a different app.

## State and concurrency

| State | Meaning | Bubble |
|---|---|---|
| `IDLE` | Nothing running; the bubble is visible only over a non-password text field | Dark mic |
| `RECORDING` | `AudioCapture` is open | Red stop square, ring follows input level |
| `TRANSCRIBING` | Waiting for STT, cleanup, or insertion | Green spinning arc |

- The service runs on the main looper; network and file work happens on named worker threads (`verbatide-model`, `verbatide-stop`, `verbatide-result`, `verbatide-history`, `verbatide-capture`).
- `localLock` protects the native recognizer from being released mid-decode; `initLock` serialises model loads.
- `pendingTarget`, `pendingRecordingId` and the in-flight `Call` handles are `@Volatile`.
- `onDestroy` bumps the token, cancels STT, fal and cleanup calls, discards the capture, and releases the model.

## Storage

| Path / file | Content | Default retention |
|---|---|---|
| `SharedPreferences("phonewhisper")` | Settings, chains, prompts, limits, block state | Until app data is cleared |
| `EncryptedSharedPreferences("phonewhisper_secure")` | API keys, owner stamps | Until cleared |
| `SharedPreferences("app_tones")` | Tone definitions, custom tones, per-app mappings | Until cleared |
| `files/dictionary.json` | Dictionary entries | Until deleted |
| `files/transcription_history.json` | Transcripts and metadata | 90 days / 50 MB |
| `files/recordings/<id>.wav` | Optional kept audio | Off by default; 50 files when on |
| `files/verbatide.log` | Diagnostic log | 400 lines / 256 KB |
| `files/models/<archive>/` | sherpa-onnx models | Until deleted |
| `cacheDir/*.tar.bz2` | Model download in progress | Deleted after extraction |

The history file is a JSON array, rewritten atomically through a temp file. A corrupt file is renamed to `.corrupt` instead of being overwritten, so a truncated write does not silently destroy every dictation. `syncAudio` runs on every append and deletes WAVs that no entry references.

## UI migration state

This matters when reading the code: the Compose shell is real, but not every screen has been ported.

- **Real Compose screens:** Home, Settings, Transcription, Cleanup, Personalize, Privacy & data, Diagnostics, About.
- **Placeholders:** `HistoryScreen`, `DictionaryScreen` and `TonesScreen` render only a title. The working implementations are still the View-based `HistoryActivity`, `DictionaryActivity` and `TonesActivity`, launched from **Settings › All settings (old screen)**. The Diagnostics screen's "Dictation history" row navigates to the empty Compose route.
- **Transition entry:** `SettingsScreen` has an "All settings (old screen)" row that opens `LegacySettingsActivity`, which still contains the complete older settings UI, export/import, history/dictionary/tone launchers, and the quota check.
- **Import review:** `ImportReviewDialog` is a placeholder that applies nothing.

## Accessibility surface

`res/xml/accessibility_service_config.xml` subscribes to `typeViewFocused`, `typeViewAccessibilityFocused`, `typeViewClicked`, `typeWindowStateChanged`, `typeWindowsChanged` and `typeWindowContentChanged`. Text-change and selection-change events are absent on purpose. Flags are `flagRetrieveInteractiveWindows`, `flagIncludeNotImportantViews` and `flagRequestAccessibilityButton`, with `canRetrieveWindowContent="true"`.

`updateBubbleVisibility` shows the bubble when a focused node passes `TextInjector.isTextInput` (editable, `EditText`, `TerminalView`, `ACTION_SET_TEXT`, or a labelled custom paste action), or whenever the state is not `IDLE`. Password nodes fail `isTextInput` and therefore hide the bubble.

## Providers and health

`ProviderConfig` owns the provider enum, per-provider defaults, split STT/chat chains, per-provider model overrides, and custom URL validation. `ProviderHealth` owns the 24-hour block table, keyed by provider and purpose. `QuotaChecker` owns the daily probe and its cached summary.

Everything except fal.ai uses `TranscriberClient` (multipart) and `PostProcessor` (JSON chat). fal.ai has its own client because Wizper rejects `data:` URLs and needs a storage upload plus queue polling. MiniMax has two transport quirks handled in place: the ASR language is an HTTP header, and cleanup always sends `reasoning_effort=low`.

## Build shape

- One Gradle module, `:app`; one vendored AAR, `app/libs/sherpa-onnx-1.13.5.aar` (checksummed in CI).
- Compose BOM 2026.09.00, Material 3, Navigation Compose.
- View-based legacy activities depend on AppCompat and the Material Components library.
- Release builds enable R8 and resource shrinking; `proguard-rules.pro` keeps the sherpa-onnx JNI surface.
- Release APKs are `arm64-v8a` only unless `-Pverbatide.extraAbis` is passed.
- CI is Forgejo-first: the same workflow file runs on the Forgejo runner, and a `v*` tag publishes the signed APK there. GitHub is a read-only mirror.

See [build-and-ci.md](build-and-ci.md) for the pipeline and [security.md](security.md) for why the boundaries above are drawn where they are.
