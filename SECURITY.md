# Security policy

## Supported versions

| Version | Supported |
|---|---|
| 0.11.x | Yes |

Only the current `0.11.x` series is supported. The version is the `versionName` in `app/build.gradle.kts`; check it under **Settings › About**. Older builds are not patched.

## Reporting a vulnerability

Please do not post exploit details in a public issue.

1. Open an issue at <https://git.julianrottenberg.com/julianrottenberg/verbatide/issues> that says you have a security report and asks for a private channel. Include nothing sensitive in that issue: no payload, no key, no affected third-party app details.
2. You will get a channel for the details and for coordinating a fix and disclosure.

There is no formal response-time guarantee; reports are handled on a best-effort basis. If the issue also affects Phone Whisper, report it to that project as well.

## What the app does to protect you

These are implemented and checkable in the source.

**Keys**

- API keys live in `EncryptedSharedPreferences` backed by the Android Keystore: AES-256-GCM for values, AES-256-SIV for keys (`SecurePrefs.kt`).
- Keys are stored per provider and per pipeline stage, so one account's key is never sent to another provider's endpoint.
- The keystore is retried after a failure instead of latching the process into plaintext. If it is genuinely unavailable, the app falls back to plain app-private storage and **Privacy & data › API keys** says "Keys are NOT encrypted on this phone".
- Legacy plaintext key slots are moved into the encrypted store on first use.
- Provider error text is redacted by value and by key pattern before it is logged or stored (`SecurePrefs.redact`).

**Backups and exports**

- `android:allowBackup="false"`, plus explicit exclusions in `res/xml/backup_rules.xml` and `res/xml/data_extraction_rules.xml` for the plain settings file, the encrypted key file, `recordings/`, `transcription_history.json` and `verbatide.log`.
- An export without keys is plain JSON and contains no credentials.
- An export with keys is encrypted before it is written: PBKDF2-HMAC-SHA256 with a per-file random salt and 310,000 iterations derives an AES-256-GCM key; the whole file is authenticated, so a wrong password or a modified file fails instead of importing garbage (`BackupCrypto.kt`).
- `SettingsBackup.import` validates custom endpoint URLs (https, or cleartext only for loopback), rejects unknown provider names, and refuses a file that both moves a custom endpoint and reshuffles provider selection.
- **Known gap:** the classic settings screen (**Settings › All settings (old screen)**) can still export a plaintext file that includes keys, and its import applies immediately without a review step. The new **Privacy & data** screen does not; its import is a placeholder that changes nothing.

**Network**

- `res/xml/network_security_config.xml` forbids cleartext everywhere except `localhost` and `127.0.0.1`, and trusts only system CAs.
- Custom endpoints are validated in the UI before they are stored (`ProviderConfig.isValidCustomUrl`, `isLoopbackHttp`).
- A Custom transcription entry with no URL is skipped rather than falling back to OpenAI, so audio cannot go to a provider you did not choose.

**Insertion and the clipboard**

- The target field is captured when recording stops and text is inserted only into that node, only while its window is still active or its package still in front (`TextInjector.stillThere`).
- Password fields are never targets and never show the bubble.
- Empty fields are filled with `ACTION_SET_TEXT` without touching the clipboard.
- When a paste is needed, the clip is flagged `IS_SENSITIVE` and cleared about 600 ms after the paste, unless "Keep a copy on the clipboard" is on.
- If insertion fails, the text stays on the clipboard and the user is told to paste it.

**Accessibility scope**

- The service subscribes to six event types only: `typeViewFocused`, `typeViewAccessibilityFocused`, `typeViewClicked`, `typeWindowStateChanged`, `typeWindowsChanged`, `typeWindowContentChanged`. Text-change and selection-change events are deliberately absent.
- Flags: `flagRetrieveInteractiveWindows`, `flagIncludeNotImportantViews`, `flagRequestAccessibilityButton`; `canRetrieveWindowContent="true"`.
- It uses window content to find the focused editable node and to insert text. It does not read the screen for storage, analytics or automation.

**Local data**

- History and recordings are app-private, never uploaded, and excluded from backup.
- The diagnostic log records provider names, models, timings, status codes and redacted errors. It never records transcript text or audio.

**Build and release**

- Every CI action is pinned by a full commit SHA, not a tag.
- The Gradle distribution is pinned by `distributionSha256Sum`; the wrapper JAR is checked against Gradle's published SHA-256 in both jobs.
- The Android command-line tools zip is checked against its SHA-256 before extraction.
- The vendored `sherpa-onnx` AAR is checked with `sha256sum -c app/libs/SHA256SUMS` before every build.
- Release builds are minified with R8 and signed only when CI supplies the keystore through secrets. A tag build refuses to publish an unsigned APK. The decoded keystore is deleted by an `if: always()` step, and the failure reporter scrubs secret values before posting a build log to an issue.

## Known limitations

- Model archives are downloaded from GitHub over TLS but are **not** checksum-verified by the app. The tar extractor rejects path traversal, but a compromised GitHub release would still be trusted.
- Keystore fallback means a phone with a broken keystore stores keys unencrypted. The app shows this, but does not block cloud use.
- Any app that can read the clipboard may see a transcript during the short window before it is cleared, if the clipboard flag is ignored.
- The accessibility service can see the content of the focused field while inserting. That is inherent to cross-app insertion.
- The classic plaintext key export and the unreviewed import described above.
- No `LICENSE` file exists yet. The source is public, but redistribution rights are not granted by a license.

## Dependencies

`sherpa-onnx` (Apache 2.0), ONNX Runtime (MIT), AndroidX/Compose/Material (Apache 2.0), OkHttp (Apache 2.0), Apache Commons Compress (Apache 2.0), Tink via `androidx.security` (Apache 2.0). Dependabot tracks Gradle and GitHub Actions updates weekly.
