# Architecture

Verbatide is a single-activity Android app (minSdk 30) with one always-on accessibility service. The activity is the configuration surface; the service is the product. Transcription, cleanup and insertion all happen while another app is in front.

## The two halves

```
MainActivity (ComponentActivity)
  └─ VerbatideApp()                       Compose, NavHost; tab bar, or a rail from 600 dp
       ├─ Dictate  (HomeScreen)           setup checklist (model, microphone, service), try-it field, last dictation
       ├─ History  (HistoryScreen)        day grouping, search, detail sheet, diff
       └─ Settings (SettingsScreen)
            ├─ Transcription             engine, models, language, provider and key; advanced: fallback order, overrides
            ├─ Cleanup                   switch, provider and key; advanced: levels, guard, reasoning, chain
            ├─ Personalize               Dictionary, App tones, voice commands
            ├─ Privacy & data            history, recordings, clipboard, keys, export/import
            ├─ Diagnostics               usage check, benchmark, log viewer
            └─ About                     version, source, releases, credits

WhisperAccessibilityService (AccessibilityService)   lifecycle, recording, bubble, tile
  ├─ DictationPipeline  one dictation from "recording stopped" to delivered or failed
  │    └─ DictationSeams.kt   the Android side of its interfaces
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
  ├─ HistoryManager     JSON Lines history with retention, sealed per line
  ├─ RecordingStore     optional sealed WAV per entry
  ├─ LocalDataCrypto    AES-GCM under one data key; LocalData finds, creates and replaces that key
  ├─ LogStore           bounded diagnostic log
  ├─ ProviderConfig     providers, chains, defaults, URL validation
  ├─ ProviderHealth     24 h blocks on quota/auth failures
  ├─ QuotaChecker       daily "can this account answer" probe
  └─ HttpBodies         hard 2 MB cap on every response body
```

`MainActivity` does nothing but `enableEdgeToEdge()`, run the cleanup-prompt migration, and set `VerbatideApp()` as the content. Navigation, back stack and state restoration live in `ui/VerbatideApp.kt`.

## Dictation pipeline

The service owns what has to live in an `AccessibilityService`: lifecycle, `AudioCapture`, the bubble, focus tracking, haptics, the elapsed-time ticker and the Quick Settings tile entry point. The start, stop and discard buzz (`Haptics`) goes to the vibrator as a media vibration, the reason for the `VIBRATE` permission: View touch feedback, which needs no permission, is dropped on Android 13+ when the phone's Touch feedback setting is off. It does not ask for the accessibility button (`flagRequestAccessibilityButton`): on Android 12+ that removes the service's on/off switch from Settings and keeps it on only while a shortcut is assigned. Everything after the recorder stops is `DictationPipeline`, a plain Kotlin class whose Android dependencies arrive through small interfaces (`DictationThreads`, `FieldWriter`, `LocalStt`, `RecordingSink`, `DictationLookups`, `DictationUi`, `UiStrings`, `DictationClock`, `DictationLog`, plus the chain's `SttTransport`, `ChatTransport` and `HealthStore`). The service supplies the real ones from `DictationSeams.kt`; `DictationPipelineTest` supplies fakes that run everything inline.

1. **Entry point.** The bubble's tap goes to `onTap`; the Quick Settings tile (`DictationTileService`) calls `toggleFromTile`, which closes the shade first and then calls `onTap`.
2. **Start.** `startRecording` checks `RECORD_AUDIO`, opens `AudioCapture`, calls `pipeline.invalidate()` and enters `RECORDING`. The size cap is enforced while recording; a microphone failure ends the recording, transcribes what was captured and says the recording may be incomplete.
3. **Stop.** `stopAndTranscribe` enters `TRANSCRIBING` and calls `pipeline.start(injector::captureTarget, notice) { capture.stop() }`. On a worker thread the pipeline first captures the focused field (IPC into the foreground app, so not on the main thread), then always stops the recorder, even when the dictation was cancelled meanwhile, and only then checks the token.
4. **Transcribe.** `use_local` selects `transcribeLocal` or `transcribeApi`.
   - On-device: `LocalStt.ensureLoaded()` waits for a load already running and loads an installed model otherwise. If no model can be loaded, the dictation fails closed unless the cloud fallback is on, and then the result says which provider was used. Long audio is split at quiet points by `AudioChunker` (Whisper and Moonshine take 30-second pieces, the others 90), so memory stays flat and a cancel stops between pieces.
   - Cloud: `ProviderChain.usable` builds the chain (health-ordered, key present, Custom URL set). `startStt` runs it; `FallbackPolicy` decides after every attempt, and `sttFailed` handles the end of the chain.
5. **Post-process.** `handleTranscription` hands the text to `TranscriptProcessor.prepare`: dictionary replacements, then voice commands (whole-utterance commands become Silent, DeleteLast or Break), then the cleanup plan. `startCleanup` runs the chat chain; `TranscriptProcessor.accept` applies `CleanupGuard` on a worker thread.
6. **Deliver.** `deliver` inserts into the captured field (`FieldWriter.insert`, i.e. `TextInjector.insert`), records history, reports the outcome, and `finish` returns the service to `IDLE`.

`attemptToken` is the cancellation mechanism. `invalidate()` and `cancel()` bump it; every stage receives the token it started with and drops its result when the token has moved on. That is what stops a late provider response from being inserted into a different app. Kept audio carries the token that saved it, so a stale stage can only discard its own dictation's recording.

## State and concurrency

| State | Meaning | Bubble |
|---|---|---|
| `IDLE` | Nothing running; the bubble is visible only over a non-password text field | Dark mic |
| `RECORDING` | `AudioCapture` is open | Red stop square, ring follows input level |
| `TRANSCRIBING` | Waiting for STT, cleanup, or insertion | Green spinning arc |

- The service and the pipeline's entry points run on the main looper. Blocking work goes to named worker threads through `DictationThreads.background` (`verbatide-stop`, `verbatide-result`, `verbatide-guard`, `verbatide-history`); chain replies, insertion and the final message are posted back to the main thread.
- `LocalEngine` is the one on-device recognizer in the process, shared with History's re-transcribe. `decodeLock` keeps the native recognizer from being released mid-decode; `loadLock` serialises loads. The model loads when a recording starts, while the user speaks, not when the service connects, and is released after 10 idle minutes. `LocalTranscriber.resolveModel` is the single answer to "which model": the chosen one if installed, else the first installed.
- `PendingRecording` holds the kept audio of the dictation in flight. A file is marked in flight from the moment it is written, so a retention prune never deletes it before an entry owns it.
- `onDestroy` cancels the pipeline (no text, no history entry, no kept audio), discards the capture and releases the model.

## Storage

| Path / file | Content | Default retention |
|---|---|---|
| `SharedPreferences("phonewhisper")` | Settings, chains, prompts, limits, block state | Until app data is cleared |
| `KeystoreStore` (`verbatide_keys`, AES-256-GCM, Keystore key `verbatide_api_keys_v1`) | API keys, owner stamps, the local data key (`local_data_key_v1`) | Until cleared |
| `SharedPreferences("app_tones")` | Tone definitions, custom tones, per-app mappings | Until cleared |
| `files/dictionary.json` | Dictionary entries | Until deleted |
| `files/transcription_history.json` (JSON Lines, one sealed `v1:` line per dictation) | Transcripts and metadata | 90 days / 50 MB |
| `files/transcription_history.json.locked` | An unreadable history set aside when its key was lost | Until Delete all |
| `files/recordings/<id>.wav.enc` (older: `<id>.wav`) | Optional kept audio, sealed; with Keep recordings off, a failed cloud dictation's audio for a retry | Off by default; 50 files when on; retry audio 24 h (`audioUntil`) |
| `files/verbatide.log` | Diagnostic log | 400 lines / 256 KB |
| `files/models/<archive>/` | sherpa-onnx models, with a `.complete` marker | Until deleted |
| `cacheDir/*.tar.bz2` | Model archive being downloaded | Deleted after extraction |
| `files/.model-staging-*` | Extraction in progress | Renamed into place or deleted |

The history file is JSON Lines: each dictation appends one line, so saving costs the same however long the history is. The whole file is rewritten (through a temp file, then renamed) only for retention, a delete, an edit, or the one-time conversion of the old single-array format. Each line is sealed with AES-GCM under a data key that is held in `KeystoreStore` and cached in memory (`LocalDataCrypto`, `LocalData`); plain lines of older versions still parse and are converted by one rewrite at the first use with a working key. A damaged line, such as a write cut off by a crash, costs that line only; it is moved to a `.corrupt` sidecar. If the key itself is lost, the file is moved to `.locked` untouched and a new history starts (see [security.md](security.md)). Home reads just the newest entry and the Privacy screen just the line count, both from the end of the file. Kept recordings that no entry references are deleted when retention drops entries and on every service start. A recording is written as header plus PCM straight into the sealing stream (`RecordingStore.savePcm`, sealed in 64 KiB segments, see `RecordingFormat`); a cloud upload streams the same header and PCM (`WavAudio`), so no joined copy of a long recording is ever built. With Keep recordings off, `DictationPipeline` writes the audio of a cloud dictation only after its last provider failed (`RecordingSink.keepForRetry`, sealed only, History on), and the entry's `audioUntil` says when it goes. `HistoryManager.expireRetryAudio` deletes it then (from `tidy`, and from `RetryAudioSchedule` in the service, which is set from the `retry_audio_due` preference so it fires without reading History); a retry that works deletes it at once. On a phone that can store History only plain (`LocalData.Access.Plain`), `HistoryManager.append`, `mergeRestored` and `RecordingStore` write nothing until the user agrees on Home (`LocalData.allowPlain`, `HistoryPlainCard`).

## Screens

Every screen is Compose; there are no View-based activities left.

- **Setup checklist** (`SetupCard` in `HomeSetup.kt`): the speech model is step 1. One tap on Download starts `recommendedModel` for the phone's language through `ModelDownloadFlow`, which asks first only on a metered connection and never downloads without a tap. `ModelDownloadService` keeps the download alive while the user does steps 2 and 3, and the step shows progress, cancel and retry from the same `TranscriptionViewModel` state as the model list. When setup finishes, "Try it here" takes focus once.
- **Basic and advanced settings** (`AdvancedSettings`): one persisted switch, `show_advanced_settings`. `AdvancedSettings.migrate` runs at app start: a new install starts hidden, an existing one starts shown when any hidden setting differs from its default (a chain, a key behind the first provider, the guard, reasoning, a model override, the cloud fallback, a size limit, the WebDAV address); an import that brings such settings turns it on. Hiding a control never changes what it does. Screens with hidden controls end in a **Show advanced settings** switch; its name stays the same in both states.
- **Layout.** `ScreenScaffold` centres a screen at 640 dp; a screen that passes `secondary` gets two columns from 720 dp of free width (the Settings detail pane on a large tablet, Home). Model rows show size, languages and speed as chips (`ModelRow`), and Transcription, Cleanup and Privacy start with a quiet "Active now" chip line (`activeNow`).
- **History** (`HistoryScreen`, `HistoryViewModel`): entries grouped under Today, Yesterday or a date, with a debounced search over text, raw text and provider/model. Tapping an entry opens a detail sheet with copy, share, play the kept recording, re-transcribe it, re-run cleanup and delete. When cleanup changed the text, the sheet shows a word diff under "What cleanup changed", with a spoken description for TalkBack. The overflow menu clears all history after a confirmation that names the count.
- **Re-running cleanup** from History applies `CleanupGuard` with the current level and the same reject-and-keep rule as live dictation; a rejected answer leaves the entry untouched and says why. It does not apply a per-app tone allowance, because the entry does not record the target app.
- **Dictionary** (`DictionaryScreen`): on/off switch, add/edit/delete with undo, duplicate and empty-pattern checks. Enabled spellings are sent as hints to providers that take one, and replacements rewrite whole words in every transcript.
- **App tones** (`TonesScreen`): the built-in tones plus custom ones, an editable instruction per tone, a reset to the built-in instruction, and assignment of installed apps. Instruction edits and app selections are staged locally until their own Save.
- **Import review** (`ImportReview.kt`): `SettingsBackup.plan` describes the file without writing anything; `apply` writes only after **Apply**. The review leads with server changes (Custom endpoint scheme, host, port) and key slots that would be replaced or cleared, then every setting change, then every ignored entry. A malformed dictionary section and an unscoped legacy key slot are refused.

## Accessibility surface

`res/xml/accessibility_service_config.xml` subscribes to `typeViewFocused`, `typeViewAccessibilityFocused`, `typeViewClicked`, `typeWindowStateChanged`, `typeWindowsChanged` and `typeWindowContentChanged`. Text-change and selection-change events are absent on purpose. Flags are `flagRetrieveInteractiveWindows` and `flagIncludeNotImportantViews`, with `canRetrieveWindowContent="true"`.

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
