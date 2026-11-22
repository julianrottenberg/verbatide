# Privacy policy

Last updated: 19 November 2026

Verbatide is an Android dictation app. It records your voice while you dictate, turns it into text, and types that text into the field you were using. This page says exactly what stays on the phone, what leaves it, and when.

There is no account, no sign-up, and no server run by this project. Nothing is collected for analytics, advertising or profiling.

## The short version

- **On-device mode:** your audio never leaves the phone. The text stays too, unless you turned on cleanup: then the transcript goes to your cleanup provider.
- **Cloud mode:** the recording goes from the phone to the provider you picked. The transcript goes to your cleanup provider only if you turned cleanup on.
- **Everything else:** history, kept recordings, settings, keys and the diagnostic log live in app-private storage on the phone. History and kept recordings are encrypted there (AES-256-GCM, under a key the Android Keystore protects); on a phone with no working Keystore they are saved unencrypted only after you agree on the Home screen, and until then nothing new is saved to History.
- **Four kinds of request happen outside dictation:** model downloads from GitHub when you ask for one, one check of an API key right after you save it, an optional daily usage check that sends the word `ok` to the providers you use, and an optional backup to your own WebDAV server. The usage check is off unless you turn it on in Diagnostics, and even then it only runs while you use the cloud (cloud transcription, the cloud fallback, or cleanup). The backup is off unless you set up a server under **Privacy & data**; then it runs when you start it, and once a day on Wi-Fi only if you turn that on.

## What exists, and where it lives

| Data | Where it lives | Default |
|---|---|---|
| Recording of your voice | Memory during a dictation; an encrypted WAV file if "Keep recordings" is on, or for 24 hours after a cloud transcription failed (`files/recordings/`) | Not kept |
| Transcripts | `files/transcription_history.json`, one encrypted line per dictation | Kept, 90 days / 50 MB |
| Damaged history lines | `files/transcription_history.json.corrupt`, written only when a crash cut a history write short, so the text in that line is not lost | Same period as history, at most 1 MB |
| Unreadable old history | `files/transcription_history.json.locked`, only if the key that protects history was lost: the old file is set aside untouched | Until you delete all history |
| Settings | App-private preferences: providers, chains, prompts, language, tones, retention | Kept |
| API keys | Android Keystore-backed encrypted preferences | Kept until you clear them |
| Diagnostic log | `files/verbatide.log`, plus a 400-line in-memory buffer | Kept, capped |
| Dictionary | `files/dictionary.json` | Kept |
| Downloaded models | `files/models/` | Kept until you delete them |

Everything above is inside the app's private storage. Other apps cannot read it without root. Verbatide never uploads these files as such; the only things that leave the phone are the ones listed under "Network requests, in full" below, each when you use the feature (a cloud dictation, a re-run from History, the benchmark, a key check).

## Audio

Audio is recorded only between your tap to start and your tap to stop. It is held in memory as 16 kHz mono PCM. The recording stops itself at 25 MB (about 13.6 minutes).

- **On-device mode:** the audio is decoded by sherpa-onnx on the phone and then dropped, unless you turned on "Keep recordings" (then it is stored encrypted with the History entry). It never leaves the device.
- **Cloud mode:** the audio is wrapped in a WAV file and sent as one HTTPS request to the transcription endpoint of the provider you selected. Who receives it depends on that selection:

| Provider | Host that receives the audio |
|---|---|
| OpenAI | `api.openai.com` |
| Groq | `api.groq.com` |
| OpenRouter | `openrouter.ai` (OpenRouter forwards it to the model provider) |
| Together AI | `api.together.ai` |
| Venice AI | `api.venice.ai` |
| Mistral | `api.mistral.ai` |
| NanoGPT | `api.nano-gpt.com` |
| MiniMax | `api.minimax.io` |
| fal.ai | `rest.fal.ai` (to start an upload), then the storage URL fal returns, over https (the audio itself), then `queue.fal.run` (transcription) |
| Custom | the base URL you entered |

fal.ai is different from the others: the app asks `rest.fal.ai` for an upload URL and sends the WAV there (a storage host fal chooses; the app requires https and refuses a URL with credentials in it), then asks the queue API to transcribe that stored file. The app does not delete the stored file afterwards. How long fal keeps it is governed by fal's own storage policy, which you should read before using fal.ai.

If you turn on **Keep recordings**, Verbatide also writes a WAV per dictation to app-private storage so you can re-transcribe it later. Those files are encrypted on the phone (new ones; older ones from before this version stay as they were until they leave history) and are decrypted only in memory, as they are played or read for a re-run. They are deleted when the dictation leaves history, when you turn recordings off, and when you delete all history.

With **Keep recordings** off, a cloud dictation whose transcription failed keeps that one recording, so you can retry it from History instead of saying it again. It is written only after the failure, only encrypted (never on a phone without a working Keystore), and only while History is on. It is deleted after 24 hours, or as soon as a retry works; the History entry shows until when it is kept. A dictation that works never puts its audio on disk.

**On-device fallback:** if the on-device model is missing or still loading, nothing is sent anywhere unless you enabled "Use the cloud if the model isn't ready". That setting is off by default. When it triggers, the app says so on screen and records the fact in the diagnostic log.

## Transcripts

The text produced by transcription is used locally: dictionary replacements, voice commands, optional cleanup, insertion, and history. It leaves the phone in these cases:

1. **Cleanup is on.** The transcript is sent to your cleanup provider's `/v1/chat/completions` endpoint, wrapped in `<transcript>` tags, together with your cleanup prompt, an optional language note, optional per-app tone instructions, and the spellings from your dictionary. It is not sent if cleanup is off.
2. **You re-run cleanup** from history or the Cleanup screen's "Try it" card. The transcript you selected is sent to the cleanup chain.
3. **You run a benchmark.** Your kept audio goes to every transcription provider being tested, and the resulting text goes to every cleanup provider being tested. The Diagnostics screen asks before it starts.
4. **You press Copy or Share** in History or on the Home screen. Copy puts the text on the Android clipboard, where other apps may read it. Share hands it to whichever app you choose from the system share sheet. Neither is a Verbatide server, but both are shared with the system.

Cleanup providers are the same list as above, minus fal.ai, which has no chat endpoint. A Custom cleanup endpoint is whatever URL you entered.

If cleanup fails, the raw transcript is inserted and the failure is noted. A cleanup that changes more words than your level allows is rejected, and your original words are inserted.

The app's own screens keep transcripts out of the system's Recents thumbnails. On Android 13 and later that applies to the whole app and screenshots still work. Android 11 and 12 offer no such switch, so there the Home and History screens are marked secure, which also blocks screenshots of those two screens.

## API keys

Keys are stored per provider and per pipeline stage (transcription or cleanup) encrypted with AES-256-GCM under a key held by the Android Keystore, which never leaves it. They are used only in the `Authorization` header of requests to the provider they belong to.

If this phone cannot provide a working keystore, a key is stored in plain app-private storage only after you confirm that in the key dialog; an import skips such keys and tells you. **Privacy & data › API keys** shows which state you are in: "Keys are encrypted" or "Keys are NOT encrypted on this phone".

Keys are excluded from Android backup. A settings export without keys never contains them. A settings export with keys is encrypted with a password you choose before it is written (PBKDF2-HMAC-SHA256, 600,000 iterations, AES-256-GCM). There is no way to recover that password.

## Diagnostic log

The log is there to answer "why did that dictation fail". It records provider names, model names, attempt numbers, timings, character counts, cleanup verdicts, HTTP status codes and error messages. Error text is passed through a redaction step that removes API keys by value and by common key patterns (`sk-…`, JWT-shaped strings, and so on).

It never records the transcript, the audio, or the text you dictated. It is capped at 400 lines in memory and 256 KB on disk, and never leaves the phone unless you copy it yourself.

## Settings and backups

Settings live in app-private preferences: the provider chains, custom endpoints and model names, prompts, cleanup level, language, per-app tones, dictionary switch, history and recording limits. They contain no transcript text.

Android backup is disabled app-wide (`allowBackup="false"`). The backup and device-transfer rules also exclude the plain settings file, the encrypted key file, the history file, the recordings directory and the diagnostic log.

Settings can be exported to a file you choose. The file also carries your tones and dictionary:

- **Without keys:** plain JSON. It contains no credentials, but it still contains your endpoints, model names, prompts, tones and dictionary.
- **With keys:** only available through the password-encrypted envelope described above. The password is never stored.

Import from **Privacy & data** decrypts the file if needed and shows a review before anything is written. The review leads with server changes and any key slots the file would replace or clear; a Custom endpoint whose scheme, host or port changes clears that Custom key slot unless the file supplies a new key. Below that it lists every setting change and every entry it will ignore, such as a malformed dictionary section or an old unscoped key slot. **Apply** is the only step that writes.

## Network requests, in full

Verbatide makes a network request only in these situations:

| When | What is sent | Where |
|---|---|---|
| You dictate in cloud mode | WAV audio, model name, language, and dictionary terms where the endpoint supports a hint | Your transcription provider |
| You dictate with cleanup on | Transcript inside `<transcript>` tags, prompt, language note, tone, dictionary spellings | Your cleanup provider |
| You re-transcribe or re-run cleanup | The kept WAV (re-transcribed on the phone in on-device mode), or the selected transcript | The relevant provider chain; nothing for an on-device re-transcription |
| You run a benchmark | Kept audio and/or text | Every provider being tested |
| Off by default. When you turn it on: once per 24 hours while the cloud is in use. Also on demand (Diagnostics › Check usage now) | A chat request whose user message is `ok`, at most 8 tokens | The providers in the chains you use |
| When you save an API key | The same request as the usage check, once, to check the key you just entered (not for fal.ai or a Custom endpoint) | That provider |
| You download a model | Nothing about you; a plain GET | `github.com/k2-fsa/sherpa-onnx/releases` |
| Off by default. When you set up **Backup to your server**: on demand, and once a day on Wi-Fi if you turn that on | One file encrypted on the phone with your backup password (PBKDF2 + AES-256-GCM): settings, tones and dictionary; API keys and the newest history (up to 8 MB) only if you include them. Never recordings | The WebDAV folder you entered, nothing else |

The daily usage check (off by default) exists because none of these providers offers a quota endpoint a phone can query. A 402 or 401 is the only honest signal that an account is dry, so the app asks each configured chat endpoint for a minimal completion. It reveals your IP address and that you use Verbatide to that provider; it carries no audio or transcript. Transcription-only providers (fal.ai) are not probed.

Cleartext HTTP is blocked by the app's network security policy, except for `localhost` and `127.0.0.1` so a self-hosted endpoint on the same device can work. Every other endpoint must be `https`.

## What is never collected

- No account, email address or phone number.
- No analytics, telemetry, advertising ID or crash reporter.
- No background recording. The microphone is open only during a dictation.
- No screen scraping. The accessibility service reads the focused field to insert text; it does not follow what you type, and it ignores password fields.
- No transcript or audio in the diagnostic log.

## Retention and deletion

| Data | Default retention | How to delete |
|---|---|---|
| History | 90 days or 50 MB, oldest first | **Privacy & data › Delete all history**, or per-entry on the history screen |
| Damaged history lines | Deleted when older than the history period or larger than 1 MB, checked when history is tidied (at most twice a day) | **Privacy & data › Delete all history** |
| Recordings | Off by default; when on, 50 files by default | **Privacy & data › Delete recordings**, or turn the switch off |
| Diagnostic log | 400 lines / 256 KB | **Diagnostics › Diagnostic log › Clear** |
| Dictionary | Until you delete it | Dictionary screen |
| Models | Until you delete them | **Transcription › model › Delete** |
| Keys | Until you clear them | Provider settings |
| Settings | Until you clear app data | Android app info › Storage › Clear data |

Deleting all history deletes the history file, the damaged-lines file, any set-aside unreadable history, any half-written temporary copy, and every kept recording. Uninstalling the app removes all app-private data. Data already sent to a provider is governed by that provider's retention policy; Verbatide cannot delete it for you.

## Children

Verbatide is a general-purpose dictation tool and is not directed at children. It has no account system and collects no personal information itself.

## Changes

This policy describes the app as built from this repository. If the data flows change, this file changes with them. The source is public, so you can check any statement here against the code, starting with `WhisperAccessibilityService.kt`, `TextInjector.kt`, `ProviderConfig.kt`, `QuotaChecker.kt`, `FalTranscriber.kt` and `SecurePrefs.kt`.

## Contact

Questions and corrections: open an issue at <https://git.julianrottenberg.com/julianrottenberg/verbatide/issues>. Privacy or security problems you would rather not post publicly: **privacy@julianrottenberg.com**.

Built on Phone Whisper by kafkasl.
