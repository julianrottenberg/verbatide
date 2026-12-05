<p align="center">
  <img src="docs/logo.svg" width="128" height="128" alt="Verbatide logo: three level bars flowing into a text cursor on a sea-green tile">
</p>

# Verbatide

Push-to-talk dictation for Android. Tap a small floating button, speak, tap again, and your words appear in the field you were already typing in. Transcription runs on the phone or on a cloud provider you choose with your own key. Nothing goes through a server run by this project.

Built on [Phone Whisper](https://github.com/kafkasl/phone-whisper) by kafkasl.

- Source: <https://git.julianrottenberg.com/julianrottenberg/verbatide>
- Releases: <https://git.julianrottenberg.com/julianrottenberg/verbatide/releases>
- Issues: <https://git.julianrottenberg.com/julianrottenberg/verbatide/issues>
- GitHub is a read-only mirror: <https://github.com/julianrottenberg/verbatide>

<p align="center">
  <img src="docs/images/home.png" width="240" alt="Home screen during first setup: step 1 downloads the Parakeet 110M speech model with its progress, while the microphone and dictation service steps wait below">
  <img src="docs/images/transcription.png" width="240" alt="Transcription settings: on this phone or a cloud provider, and the on-device models with their size, languages and speed as chips">
  <img src="docs/images/history-dark.png" width="240" alt="History in the dark theme: dictations grouped by day, with provider, cleanup and kept-audio badges">
</p>

<sub>Screens rendered from the source by the Robolectric screenshot tests (<code>ScreenshotTest</code>).</sub>

## What it does

- **A dictation button, not a keyboard.** The bubble appears only while a non-password text field has focus, and while a dictation is running. It never replaces your keyboard.
- **Stopping, cancelling, discarding.** Tap the bubble to stop and transcribe. While it transcribes, tap twice to cancel (one stray tap only asks). To throw a recording away, hold the bubble until it buzzes and release; slide away instead to keep it. TalkBack users get the same as accessibility actions.
- **Two ways to start.** Tap the bubble, or add the **Dictate** Quick Settings tile. In system accessibility settings Verbatide has a normal on/off switch; the accessibility button and shortcut are optional and only turn the service on and off.
- **Your size, your transparency.** **Personalize › Dictation bubble** sets the bubble's size (65–150 %) and how see-through it is while it waits (up to 80 %), with a live preview. It turns solid while it records and transcribes.
- **On-device transcription.** Five sherpa-onnx models, downloaded once, then used offline. If the model is missing or still loading, nothing is sent anywhere unless you turn on "Use the cloud if the model isn't ready". That switch is off by default, and the app tells you when it is used.
- **Cloud transcription.** OpenAI, Groq, OpenRouter, Together AI, Venice AI, Mistral, NanoGPT, MiniMax, fal.ai (transcription only) and a Custom OpenAI-compatible endpoint. Requests go from your phone straight to the provider with your key.
- **Provider chains.** An advanced setting. Transcription and cleanup each have their own ordered list. If a provider fails for any reason (out of credit, rejected key, outage, time-out, empty answer), the next one is tried instead of losing the dictation. A provider that returned 402 or 401/403 is parked for 24 hours and moves to the back of the list.
- **Cleanup with limits.** Optional, off by default. Exact, Light (the default when enabled), Standard, Polished or your own prompt. "Protect my wording" rejects a cleanup that changed more words than the level allows, and always rejects one that drops a number the speaker said, or a negation word like "not", "never" or "nicht" in the languages the guard knows (English, German, French, Spanish, Italian, Portuguese, Dutch, Polish, Swedish, Danish, Norwegian, Russian, Ukrainian, Bulgarian; elsewhere only the edit limit applies). A bare "no" counts as an ordinary word, since a self-correction may drop it. Your original words go in instead.
- **Per-app tones.** A different register for chat, email or technical writing, applied during cleanup. Managed under **Personalize › App tones**.
- **Dictionary and voice commands.** Teach spellings it keeps getting wrong; say "new paragraph" or "new line", or only "delete that", "scratch that" or "undo that" to remove the last insertion (it stays in History).
- **Backup to your own server.** Optional and off by default: a WebDAV folder (Nextcloud, ownCloud, a NAS) gets one file encrypted on the phone with your backup password, on demand or daily on Wi-Fi. Settings always; API keys and recent history only if you include them; recordings never.
- **History and optional recordings.** History is on by default and stays on the phone (90 days / 50 MB by default), grouped by day and searchable. Open an entry to copy, share, play its recording, re-transcribe it, re-run cleanup or see what cleanup changed. Keeping the audio is off by default; when on, a kept WAV, stored encrypted, lets you re-transcribe a dictation later. When it is off and a cloud transcription fails, that one recording is kept encrypted for 24 hours so you can retry it from History. History and recordings are encrypted at rest on the phone.
- **Diagnostics you can read.** A bounded on-device log of provider attempts, timings and errors (status codes only, never the text), plus a benchmark that times your providers against your own audio.
- **English and German.** The interface follows the phone's language. On-device, Parakeet 0.6B v3 covers 25 European languages and Whisper Base 99; in the cloud, pick the spoken language or let the provider detect it.
- **Accessible.** The bubble is a real button for TalkBack and Switch Access, with actions to discard a recording and to move it without dragging; text scales to 200% without clipping, and a test holds every text color in both themes to WCAG's 4.5:1 contrast.
- **Basic and advanced settings.** Settings show what most people set once: engine, model, provider and key, language, cleanup on or off and how much it changes, history and privacy. **Show advanced settings** adds the provider fallback order, model overrides, keys for providers behind the first, the wording guard and reasoning, the cloud fallback, size limits and the WebDAV backup. It starts hidden on a new install; an install that already changed any of those starts with it shown, so nothing you set disappears.
- **Phones, foldables and tablets.** From 600 dp wide the tabs move to a side rail; from 840 dp Settings shows its list and the chosen section side by side, and from 720 dp of free width a long section lays out in two columns.

## Install

1. Download the latest APK from [Forgejo Releases](https://git.julianrottenberg.com/julianrottenberg/verbatide/releases). Release APKs are built and signed by CI for `arm64-v8a` phones. Each release also carries a `.sha256` file; `sha256sum -c verbatide-v*.apk.sha256` checks the download. Every release is signed with the same certificate, SHA-256 `40388b79a3c78a73fa746c12e62794f577cb87e33b2a17c6f0c4d136bd1bb416` (`apksigner verify --print-certs verbatide-v*.apk` shows it); CI refuses to publish anything else.
2. Open the file on the phone and install it. Android 11 or newer is required.
3. **If the accessibility switch is greyed out:** Android 13 and later block accessibility for apps installed from a browser or file manager. Try the switch once, then open **App info › ⋮ › Allow restricted settings**, confirm, and come back. The app's Home screen has the same instructions under "Switch greyed out?".
4. Open Verbatide and follow the three steps on the Home screen. Step 1 is the speech model: tap **Download** and the recommended model for your phone's language starts (it asks first on a mobile connection, and never downloads without your tap). It keeps downloading, with its progress shown in the step, while you allow the microphone and turn on the dictation service. If you would rather use the cloud, tap **Use a cloud service**, pick a service and paste its key. The key is checked right away, and dictation switches to that service once it works. When all three are done, **Try it here** is the next thing on the screen.

### First run

- **On this phone:** tap **Download** in step 1 on Home, or choose a model under **Transcription**. Parakeet 110M (100 MB) is the recommended starting point for English.
- **Cloud:** use **Use a cloud service** on Home, or pick a provider under **Transcription** and add its API key, and choose a spoken language if you do not want auto-detect. Some providers translate non-English speech when the language is left on auto.
- **Cleanup:** leave it off if you want the transcript exactly as recognized. Turn it on under **Cleanup**; it starts at Light, and all five levels are listed there.

## How it works

1. Focus a text field. The bubble appears next to the edge of the screen; drag it anywhere.
2. Tap once to record. The bubble shows the elapsed time and warns when 30 seconds remain before the 25 MB recording limit (about 13.6 minutes).
3. Tap again to stop. The field you dictated into is captured at that moment.
4. Audio is transcribed on the phone or uploaded to your transcription provider.
5. Dictionary replacements and voice commands run locally. If cleanup is on, the transcript is sent to your cleanup provider inside `<transcript>` tags and checked against your cleanup level.
6. The text goes into the captured field and only while that field's app is still in front.

### How text is inserted

The rules come from `TextInjector.kt`:

- **Spacing:** the text gets a space in front when it would otherwise run into the word before the cursor, and one after when it lands right before a word. Nothing is added next to existing spaces, before punctuation you dictated, or in scripts written without spaces (Chinese, Japanese, Thai).
- **Empty field:** filled directly with `ACTION_SET_TEXT` when the field supports it. The clipboard is not touched. A field showing only its hint counts as empty when the app reports the hint as one.
- **Plain field with text in it:** inserted at the caret with `ACTION_SET_TEXT`, also without the clipboard.
- **Field whose text may be a placeholder:** some apps report their placeholder as the field's text and give no cursor position (WhatsApp's "Message"). Such a field is pasted into and never overwritten, so the placeholder cannot end up in front of your words. If it takes no paste, the text stays on the clipboard.
- **Formatted or web editor** (links, mentions, a browser page): pasted through the clipboard, because setting the text would rewrite the whole field. When it pastes, the clip is flagged sensitive so keyboards and clipboard previews can hide it, and cleared about 0.6 seconds later, unless you turned on "Keep a copy on the clipboard". Either way the paste replaces whatever you had copied before: Android does not let a background service read the clipboard, so the previous clip cannot be put back. Plain fields are not affected.
- **Field is gone or refuses the text:** the transcript stays on the clipboard and the app tells you to paste it yourself.
- **Password field:** never a target. The bubble does not appear and nothing is pasted into it. If you start dictation from the tile while a password field has focus, Verbatide says so and does not record; a recording stopped while one has focus is dropped. Nothing is transcribed, sent to a provider, or copied.
- Some editors take neither a paste nor `ACTION_SET_TEXT`; their dictation stays on the clipboard.

## Providers

Everything except fal.ai speaks the same OpenAI-compatible contract: multipart `/v1/audio/transcriptions` and JSON `/v1/chat/completions` with `Bearer` auth. Defaults are the ones in `ProviderConfig.defaultsFor`.

| Provider | Transcription default | Cleanup default | Notes |
|---|---|---|---|
| OpenAI | `whisper-1` | `gpt-4o-mini` | |
| Groq | `whisper-large-v3-turbo` | `llama-3.3-70b-versatile` | |
| OpenRouter | `openai/whisper-large-v3` | `openai/gpt-4o-mini` | Any OpenRouter slug can be typed in |
| Together AI | `openai/whisper-large-v3` | `Qwen/Qwen3.5-9B` | Language is always sent, because leaving it out drifts to English |
| Venice AI | `whisper-large-v3` | `venice-uncensored` | |
| Mistral | `voxtral-mini-latest` | `mistral-small-latest` | Dictionary terms use `context_bias` |
| NanoGPT | `Whisper-Large-V3` | `openai/gpt-4o-mini` | |
| MiniMax | `asr-1.0` | `MiniMax-M3.1-Flash` | ASR takes the language as a header; cleanup pins `reasoning_effort=low` |
| fal.ai | `wizper` | none | Transcription only, queue API, audio uploaded to fal storage |
| Custom | your model | your model | `https` only, except `http://localhost` and `http://127.0.0.1` |

**Custom and self-hosted endpoints.** The Custom provider takes any OpenAI-compatible address, but only `https://`; plain `http://` is accepted for `localhost` and `127.0.0.1` alone, and the app refuses `http://192.168…` or any other address on your network on purpose. Over plain http your API key and your audio would cross the network unencrypted, and on public Wi-Fi anyone on the same network could read them or answer in the server's place. For a server at home, give it an https address instead: [Tailscale](https://tailscale.com/kb/1153/enabling-https) can issue a real HTTPS certificate for a machine on your tailnet, or put a reverse proxy such as [Caddy](https://caddyserver.com/) with a certificate in front of it.

Model names can be overridden per provider. Keys are stored per provider and per half of the pipeline, so transcription and cleanup can live on different accounts.

**Fallback:** if a provider fails for any reason (empty answer, rate limit, server or network error, time-out), the next chain entry is tried. Only 402 (out of quota) and 401/403 (key rejected) park a provider for 24 hours, even if it was the last entry; parked providers move to the back of the chain. Cleanup follows the same rules.

**Daily usage check (off by default):** when you turn it on in **Diagnostics**, at most once every 24 hours the app sends one tiny chat request (the message is literally `ok`, at most 8 tokens) to the providers in the chains you actually use (none while you dictate on-device with cleanup and the cloud fallback off). It runs when the service starts and whenever a recording starts, and **Diagnostics › Check usage now** runs it on demand whether or not the daily check is on. It carries no audio or transcript, and the probe runs on its own thread, so it never blocks recording or transcription.

## On-device models

Models live in app-private storage under `files/models/` and are downloaded from the [k2-fsa/sherpa-onnx releases](https://github.com/k2-fsa/sherpa-onnx/releases) on GitHub. Each archive's SHA-256 and size are pinned in `ModelDownloader.kt`; a file that does not match is refused before it is extracted.

| Model | Download | Notes |
|---|---:|---|
| Parakeet 110M | 100 MB | Recommended |
| Parakeet 0.6B v3 | 465 MB | 25 European languages · best quality |
| Whisper Base | 198 MB | 99 languages, detected automatically |
| Whisper Base (English) | 199 MB | English only |
| Moonshine Tiny | 103 MB | Fastest |

## Privacy

The short version: there is no account, no analytics, no ads and no backend.

- On-device mode keeps audio on the phone.
- Cloud mode sends the WAV to the transcription provider you selected; cleanup sends the transcript to the cleanup provider, only when cleanup is on.
- History, kept recordings, the diagnostic log and your settings stay in app-private storage. History and kept recordings are also encrypted (AES-256-GCM) under a key that the Android Keystore protects; on a phone with no working keystore they are kept plain only after you agree to that on the Home screen.
- API keys are held in Android Keystore-backed encrypted preferences. If this phone's keystore is unavailable, a key is stored unencrypted only after you confirm it in the key dialog, and **Privacy & data › API keys** says so. An import never stores a key unencrypted; it skips it and tells you.
- Android backup is disabled app-wide, and the backup rules also exclude the plain settings file, the encrypted key file, history, recordings and the diagnostic log.

Full policy: [PRIVACY.md](PRIVACY.md). Threat model and data flows: [docs/security.md](docs/security.md).

## Build from source

Requirements: JDK 17 or newer, an Android SDK with platform 37 and build-tools 36, and a shell. `ANDROID_HOME` must point at the SDK.

```bash
git clone https://git.julianrottenberg.com/julianrottenberg/verbatide.git
cd verbatide
./gradlew assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

```bash
./gradlew testDebugUnitTest     # unit tests
./gradlew assembleRelease       # release build; unsigned without the CI key
```

The `Makefile` takes `JAVA_HOME` and `ANDROID_HOME` from the environment (defaulting to the usual SDK location on macOS or Linux). Release APKs are arm64-only; for an emulator build add `-Pverbatide.extraAbis=x86_64`.

Toolchain: AGP 9.5.1, Kotlin 2.4.21, Gradle 9.9.1, compileSdk 37, targetSdk 36, minSdk 30 (Android 11).

CI lives in `.github/workflows/build.yml` and runs on Forgejo; tags matching `v*` publish a signed APK as a Forgejo release. GitHub is a mirror. See [docs/build-and-ci.md](docs/build-and-ci.md) for the pipeline itself.

## Current state

The UI is Compose throughout. Dictate, History, Settings and its screens (Transcription, Cleanup, Personalize with its Dictionary and App tones children, Privacy & data, Diagnostics, About) are all Compose. Settings import is reviewed before it is applied: the review leads with server changes and key replacements, then lists every setting change and every ignored entry, and nothing is written before **Apply**.

## Docs

- [docs/overview.md](docs/overview.md): what Verbatide is and where it is going
- [docs/architecture.md](docs/architecture.md): service, pipeline, storage, screens
- [docs/providers.md](docs/providers.md): provider matrix, chains, quirks
- [docs/security.md](docs/security.md): threat model, accessibility scope, data flows
- [docs/troubleshooting.md](docs/troubleshooting.md): restricted settings, missing bubble, cleanup guards, cloud errors
- [docs/contributing.md](docs/contributing.md): working on the repo
- [docs/build-and-ci.md](docs/build-and-ci.md): build, signing, releases
- [docs/README.md](docs/README.md): docs index

## App compatibility

Verbatide works in apps that expose a standard editable node. Some apps use custom text surfaces, block paste, or do not report a focused input node; those may not receive text. When the field is gone by the time transcription finishes, the text waits on the clipboard instead.

## Credits

Built on Phone Whisper by kafkasl. On-device recognition uses [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) (Apache 2.0) and ONNX Runtime (MIT). The app also uses AndroidX, Jetpack Compose, Material icons, OkHttp and Apache Commons Compress, all Apache 2.0.

## License

Apache License 2.0, see [LICENSE](LICENSE). Verbatide is a modified version of Phone Whisper by kafkasl, which is also Apache-2.0; [NOTICE](NOTICE) lists the attribution and the bundled third-party components.
