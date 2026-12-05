# Security policy

## Supported versions

| Version | Supported |
|---|---|
| 0.14.x | Yes |
| < 0.14 | No |

Only the current `0.14.x` series is supported. The version is the `versionName` in `app/build.gradle.kts`; check it under **Settings › About**. Older builds are not patched.

## Reporting a vulnerability

Please do not post exploit details in a public issue.

Email the report to **privacy@julianrottenberg.com**. Include the version (**Settings › About**), what an attacker can do, and the steps to reproduce it. Leave out any real API key or anyone's personal data; a placeholder is enough. You will get a reply on that address for the details and for coordinating a fix and its disclosure.

There is no formal response-time guarantee; reports are handled on a best-effort basis. If the issue also affects Phone Whisper, report it to that project as well.

## What the app does to protect you

These are implemented and checkable in the source.

**Keys**

- API keys are encrypted with AES-256-GCM under a key the Android Keystore generates and never releases; each value is bound to its slot name, so a value moved to another slot does not decrypt (`KeystoreStore.kt`, `SecurePrefs.kt`).
- Keys are stored per provider and per pipeline stage, so one account's key is never sent to another provider's endpoint.
- The keystore is retried after a failure instead of latching the process into plaintext. If it is genuinely unavailable, nothing is stored until the user confirms, in the key dialog, that the key may be kept unencrypted on this phone; **Privacy & data › API keys** then says "Keys are NOT encrypted on this phone". Imports never store keys unencrypted; they skip them and say how many.
- Legacy plaintext key slots are moved into the encrypted store on first use.
- Provider error text is redacted by value and by key pattern before it is logged or stored (`SecurePrefs.redact`).

**History and recordings at rest**

- History lines and kept recordings are encrypted with AES-256-GCM under a random data key that is itself held in the Keystore-backed key store (`LocalDataCrypto.kt`, `LocalData`). A history line is `v1:` + base64(IV | ciphertext | tag); a recording is `<id>.wav.enc`, sealed in 64 KiB AES-GCM segments that are bound to their position, to which one is last and to the entry id, so a truncated, reordered or changed file, or one moved to another id, does not open. The data key is its own slot, not an API key: it is never in an export, a backup or the key list.
- Older plain history is converted by one rewrite on the first use with a working key; older `.wav` files stay readable. Playback decrypts segment by segment and re-transcription into memory only.
- If this phone has no working encrypted store, nothing new is written to history or recordings until the user agrees, on the Home screen, that they may be kept plain (`LocalData.allowPlain`); data older versions already wrote plain stays readable and deletable. **Privacy & data › API keys** shows the same state for keys.
- With Keep recordings off, a failed cloud dictation's audio is written once, sealed only (`RecordingStore.savePcm` with `sealedOnly`), and deleted after 24 hours (`HistoryManager.expireRetryAudio`, timed by `RetryAudioSchedule` in the service) or once a retry works.
- If the key is lost, the old history is set aside untouched (`.locked`), a new key starts, and Home says so once; Delete all history removes the old file.

**Backups and exports**

- `android:allowBackup="false"`, plus explicit exclusions in `res/xml/backup_rules.xml` and `res/xml/data_extraction_rules.xml` for the plain settings file, the encrypted key file, `recordings/`, `transcription_history.json` and `verbatide.log`.
- An export without keys is plain JSON and contains no credentials.
- The optional WebDAV backup uploads only a file encrypted on the phone with the user's backup password (the same envelope as a keyed export); the server never sees settings, keys or history in the clear. It does not follow redirects, so the server password cannot be sent to another host.
- An export with keys is encrypted before it is written: PBKDF2-HMAC-SHA256 with a per-file random salt and 600,000 iterations (OWASP's current figure for this hash; files written with 310,000 still open) derives an AES-256-GCM key; the whole file is authenticated, so a wrong password or a modified file fails instead of importing garbage (`BackupCrypto.kt`).
- `SettingsBackup.plan` validates before offering **Apply**: custom endpoint URLs must be https (cleartext only for loopback), provider names must be known, a malformed dictionary section and an old unscoped key slot (`api_key`, `stt_api_key`, `chat_api_key`) are refused, and `_owner` stamps cannot be imported.
- A Custom endpoint whose scheme, host or port changes has its Custom key slot cleared on apply unless the file supplies a new key, so a restored settings file cannot redirect an existing credential to a new server.

**Network**

- `res/xml/network_security_config.xml` forbids cleartext everywhere except `localhost` and `127.0.0.1`, and trusts only system CAs.
- Custom endpoints are validated in the UI before they are stored (`ProviderConfig.isValidCustomUrl`, `isLoopbackHttp`).
- A Custom transcription entry with no URL is skipped rather than falling back to OpenAI, so audio cannot go to a provider you did not choose.

**Insertion and the clipboard**

- The target field is captured when recording stops and text is inserted only into that node, only while its window is still active or its package still in front (`TextInjector.stillThere`).
- Password fields are never targets and never show the bubble.
- From the tile or shortcut, dictation does not start while a password field has focus, and a recording stopped while one has focus is dropped: not transcribed, not sent, not copied.
- Dictation does not start on the lock screen: the Quick Settings tile asks to unlock first, and the bubble refuses while the phone is locked.
- Empty fields, and plain native fields (no links or mentions, known caret, not a web page), are filled with `ACTION_SET_TEXT` at the caret without touching the clipboard. A field that gives no caret may be showing a placeholder as its text, so it gets a paste instead.
- When a paste is needed, the clip is flagged `IS_SENSITIVE` and cleared about 600 ms after the paste, unless "Keep a copy on the clipboard" is on. Where Android lets the service read the clipboard, a clip that no longer holds the transcript (one you copied in those 600 ms) is left alone.
- If insertion fails, the text stays on the clipboard and the user is told to paste it.

**Accessibility scope**

- The service subscribes to six event types only: `typeViewFocused`, `typeViewAccessibilityFocused`, `typeViewClicked`, `typeWindowStateChanged`, `typeWindowsChanged`, `typeWindowContentChanged`. Text-change and selection-change events are deliberately absent.
- Flags: `flagRetrieveInteractiveWindows`, `flagIncludeNotImportantViews`; `canRetrieveWindowContent="true"`. No `flagRequestAccessibilityButton`: the service has a normal on/off switch.
- It uses window content to find the focused editable node and to insert text. It does not read the screen for storage, analytics or automation.

**Local data**

- History and recordings are app-private, never uploaded, and excluded from backup.
- The diagnostic log records provider names, models, timings, status codes and redacted errors. It never records transcript text or audio.

**Build and release**

- Every CI action is pinned by a full commit SHA, not a tag.
- The Gradle distribution is pinned by `distributionSha256Sum`; the wrapper JAR is checked against Gradle's published SHA-256 in both jobs.
- The Android command-line tools zip is checked against its SHA-256 before extraction.
- The vendored `sherpa-onnx` AAR is checked with `sha256sum -c app/libs/SHA256SUMS` before every build.
- Release builds are minified with R8 and signed only when CI supplies the keystore through secrets. A tag build refuses to publish an unsigned APK, checks the signature with `apksigner verify` against the pinned release certificate before publishing, and attaches a `.sha256` file next to the APK so a download can be verified (`sha256sum -c verbatide-v*.apk.sha256`). The decoded keystore is deleted by an `if: always()` step, and the failure reporter scrubs secret values before posting a build log to an issue.
- On-device models are verified against a SHA-256 and size pinned in `ModelDownloader.kt`; a mismatch is refused before extraction. Extraction happens in a staging directory and a `.complete` marker is written only after every file the recognizer needs is present.

## Known limitations

- On a phone with a broken keystore, a user who confirms the prompt has their keys stored unencrypted in app-private storage, and history and recordings are plain there too once they agree to that on the Home screen. The app shows this state for keys, but does not block cloud use once the user has agreed.
- Sealing history and recordings protects a copy of the files, not a process running as Verbatide, and the text is plain in memory and on the clipboard while in use.
- Plain `http://` to a server on a home network is refused on purpose (loopback only): the key and the audio would cross the network unencrypted. Use https through Tailscale or a reverse proxy such as Caddy; see [docs/security.md](docs/security.md).
- Keys saved before 0.12 were in `androidx.security:security-crypto`'s store, which Google deprecated. 0.12 uses the Keystore directly and drops that library; keys from the old store cannot be read without it, so the old file and its key are deleted and the app asks once for the keys again.
- Any app that can read the clipboard may see a transcript during the short window before it is cleared, if the clipboard flag is ignored.
- The accessibility service can see the content of the focused field while inserting. That is inherent to cross-app insertion.
- The pinned model hashes protect against a swapped archive in transit, not against a maintainer who changes the pin in a new release. Check the diff if you care about that.

## Dependencies

`sherpa-onnx` (Apache 2.0), ONNX Runtime (MIT), AndroidX/Compose/Material (Apache 2.0), OkHttp (Apache 2.0), Apache Commons Compress (Apache 2.0). Keys and local data are encrypted with the Android Keystore and the platform's own AES-GCM; no crypto library is bundled. Dependency updates are applied by hand, prompted by a weekly check that opens an issue listing newer stable releases (`scripts/check-dependency-updates.sh`): every artifact is pinned in `gradle/verification-metadata.xml`, by its publisher's PGP signature where one exists (from a committed set of pinned publisher keys) and by SHA-256 otherwise, and every CI action by commit SHA, so an update is always a reviewed change.
