# Architecture

Verbatide is a single-activity Android app (minSdk 30) with one always-on accessibility service. The activity is the configuration surface; the service is the product. Transcription, cleanup and insertion all happen while another app is in front.

## The two halves

```
MainActivity (ComponentActivity)
  └─ VerbatideApp()                       Compose, NavHost, bottom tab bar
       ├─ Dictate  (HomeScreen)           setup checklist, try-it field, last dictation
       ├─ History  (HistoryScreen)        day grouping, search, detail sheet, diff
       └─ Settings (SettingsScreen)
            ├─ Transcription             engine, models, language, provider chain
            ├─ Cleanup                   switch, levels, guard, reasoning, chain
            ├─ Personalize               Dictionary, App tones, voice commands
            ├─ Privacy & data            history, recordings, clipboard, keys, export/import
            ├─ Diagnostics               usage check, benchmark, log viewer
            └─ About                     version, source, releases, credits

WhisperAccessibilityService (AccessibilityService)   state machine + pipeline
  ├─ BubbleOverlay      the bubble and message windows, drag, snapping, position
  ├─ BubbleView         the floating button, three visual modes
  ├─ AudioCapture       16 kHz mono PCM, hard 25 MB cap enforced while recording
  ├─ TextInjector       capture the target field, insert, clipboard, delete-last
  ├─ FallbackPolicy     accept / try next / fail, shared by STT and cleanup
  ├─ LocalTranscriber   sherpa-onnx, lazy load, model swapping, Whisper chunking
  ├─ ModelFiles         model file lookup for loader and installer
  ├─ AudioChunker       split long audio at quiet points for Whisper
  ├─ TranscriberClient  OpenAI-compatible multipart STT
  ├─ FalTranscriber     fal.ai storage upload + queue polling
  ├─ PostProcessor      chat cleanup, reasoning fields, language guard
  ├─ CleanupGuard       weighted word-change check against the level
  ├─ DictionaryManager  replacements, vocabulary hints
  ├─ VoiceCommands      whole-utterance and inline commands
  ├─ HistoryManager     JSON history with retention
  ├─ RecordingStore     optional WAV per entry
  ├─ LogStore           bounded diagnostic log
  ├─ ProviderConfig     providers, chains, defaults, URL validation
  ├─ ProviderHealth     24 h blocks on quota/auth failures
  ├─ QuotaChecker       daily "can this account answer" probe
  └─ HttpBodies         hard 2 MB cap on every response body
```

`MainActivity` does nothing but `enableEdgeToEdge()`, run the cleanup-prompt migration, and set `VerbatideApp()` as the content. Navigation, back stack and state restoration live in `ui/VerbatideApp.kt`.

## Dictation pipeline

1. **Entry point.** The bubble's `onClick`, the Quick Settings tile (`DictationTileService`), or the accessibility button callback all end in `toggleFromShortcut` → `onTap`.
2. **Start.** `startRecording` checks `RECORD_AUDIO`, opens `AudioCapture`, bumps `attemptToken`, and enters `RECORDING`. The cap is enforced while recording; a microphone failure ends the recording, transcribes what was captured and says the recording may be incomplete. A ticker updates the elapsed time and warns 30 seconds before the size cap.
3. **Stop.** `stopAndTranscribe` captures `pendingTarget = injector.captureTarget()`, takes the token, and enters `TRANSCRIBING`. The capture runs on a worker thread.
4. **Transcribe.** `use_local` selects `transcribeLocal` or `transcribeApi`.
   - Local: waits for any in-flight model load, loads from disk if a model exists, decodes under `localLock`, and fails closed if nothing is loaded. Whisper models read 30 seconds per pass, so longer audio is split at quiet points by `AudioChunker` and joined.
   - Cloud: builds the usable chain (health-ordered, key present, Custom URL set) and tries entries in order through `attemptStt`, asking `FallbackPolicy` after every attempt.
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
| `files/transcription_history.json` (JSON Lines, one dictation per line) | Transcripts and metadata | 90 days / 50 MB |
| `files/recordings/<id>.wav` | Optional kept audio | Off by default; 50 files when on |
| `files/verbatide.log` | Diagnostic log | 400 lines / 256 KB |
| `files/models/<archive>/` | sherpa-onnx models, with a `.complete` marker | Until deleted |
| `cacheDir/*.tar.bz2` | Model archive being downloaded | Deleted after extraction |
| `files/.model-staging-*` | Extraction in progress | Renamed into place or deleted |

The history file is JSON Lines: each dictation appends one line, so saving costs the same however long the history is. The whole file is rewritten (through a temp file, then renamed) only for retention, a delete, an edit, or the one-time conversion of the old single-array format. A damaged line, such as a write cut off by a crash, costs that line only; it is moved to a `.corrupt` sidecar. Home reads just the newest entry and the Privacy screen just the line count, both from the end of the file. Kept recordings that no entry references are deleted when retention drops entries and on every service start.

## Screens

Every screen is Compose; there are no View-based activities left.

- **History** (`HistoryScreen`, `HistoryViewModel`): entries grouped under Today, Yesterday or a date, with a debounced search over text, raw text and provider/model. Tapping an entry opens a detail sheet with copy, share, play the kept recording, re-transcribe it, re-run cleanup and delete. When cleanup changed the text, the sheet shows a word diff under "What cleanup changed", with a spoken description for TalkBack. The overflow menu clears all history after a confirmation that names the count.
- **Re-running cleanup** from History applies `CleanupGuard` with the current level and the same reject-and-keep rule as live dictation; a rejected answer leaves the entry untouched and says why. It does not apply a per-app tone allowance, because the entry does not record the target app.
- **Dictionary** (`DictionaryScreen`): on/off switch, add/edit/delete with undo, duplicate and empty-pattern checks. Enabled spellings are sent as hints to providers that take one, and replacements rewrite whole words in every transcript.
- **App tones** (`TonesScreen`): the built-in tones plus custom ones, an editable instruction per tone, a reset to the built-in instruction, and assignment of installed apps. Instruction edits and app selections are staged locally until their own Save.
- **Import review** (`ImportReview.kt`): `SettingsBackup.plan` describes the file without writing anything; `apply` writes only after **Apply**. The review leads with server changes (Custom endpoint scheme, host, port) and key slots that would be replaced or cleared, then every setting change, then every ignored entry. A malformed dictionary section and an unscoped legacy key slot are refused.

## Accessibility surface

`res/xml/accessibility_service_config.xml` subscribes to `typeViewFocused`, `typeViewAccessibilityFocused`, `typeViewClicked`, `typeWindowStateChanged`, `typeWindowsChanged` and `typeWindowContentChanged`. Text-change and selection-change events are absent on purpose. Flags are `flagRetrieveInteractiveWindows`, `flagIncludeNotImportantViews` and `flagRequestAccessibilityButton`, with `canRetrieveWindowContent="true"`.

`updateBubbleVisibility` shows the bubble when a focused node passes `TextInjector.isTextInput` (editable, `EditText`, `TerminalView`, `ACTION_SET_TEXT`, or a labelled custom paste action), or whenever the state is not `IDLE`. Password nodes fail `isTextInput` and therefore hide the bubble.

## Providers and health

`ProviderConfig` owns the provider enum, per-provider defaults, split STT/chat chains, per-provider model overrides, and custom URL validation. `ProviderHealth` owns the 24-hour block table, keyed by provider and purpose. `QuotaChecker` owns the daily probe and its cached summary. `FallbackPolicy` turns one attempt's result into accept, try-next or fail, for transcription and cleanup alike: an empty answer moves on without parking, a quota or auth failure parks the provider for 24 hours, and any other failure (timeout, server error, refused request) moves on to the next provider without parking it. Parked providers move to the back of the chain instead of being skipped, so a chain of parked providers is still tried.

Everything except fal.ai uses `TranscriberClient` (multipart) and `PostProcessor` (JSON chat). Both read response bodies through `HttpBodies`, which caps a body at 2 MB. fal.ai has its own client because Wizper rejects `data:` URLs and needs a storage upload plus queue polling. MiniMax has two transport quirks handled in place: the ASR language is an HTTP header, and cleanup always sends `reasoning_effort=low`.

## Build shape

- One Gradle module, `:app`; one vendored AAR, `app/libs/sherpa-onnx-1.13.5.aar` (checksummed in CI).
- Compose BOM 2026.09.00, Material 3, Navigation Compose. AppCompat and the Material Components library are not used.
- Release builds enable R8 and resource shrinking; `proguard-rules.pro` keeps the sherpa-onnx JNI surface. The `profileinstaller` dependency installs the baseline profiles that Compose and AndroidX ship.
- Release APKs are `arm64-v8a` only unless `-Pverbatide.extraAbis` is passed.
- CI is Forgejo-first: the same workflow file runs on the Forgejo runner, and a `v*` tag publishes the signed APK there. GitHub is a read-only mirror.

See [build-and-ci.md](build-and-ci.md) for the pipeline and [security.md](security.md) for why the boundaries above are drawn where they are.
