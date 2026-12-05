# Security

This page is the technical companion to [SECURITY.md](../SECURITY.md): what Verbatide protects, from whom, and where the boundaries actually are. Statements about app behaviour come from the code named in the text.

## Assets

| Asset | Where it lives | Sensitivity |
|---|---|---|
| Audio of your voice | Memory; optionally `files/recordings/*.wav.enc` (sealed) | Highest: biometric-adjacent, contains everything you said |
| Transcripts | `files/transcription_history.json` (one sealed line per dictation), clipboard, target app | High: same content as the audio, plus context |
| API keys | `KeystoreStore` (`verbatide_keys`, Keystore-held AES-256-GCM key) | High: billing and access to your provider accounts |
| Local data key | One slot of `KeystoreStore` (`local_data_key_v1`), cached in memory | High: opens the history and the kept recordings; not a credential, never exported |
| Settings and prompts | Plain `SharedPreferences` (`phonewhisper`), `app_tones` | Medium: endpoints, model names, custom instructions |
| Diagnostic log | `files/verbatide.log`, 400-line memory buffer | Low to medium: provider, model, timing, redacted errors |
| Dictionary | `files/dictionary.json` | Medium: names and jargon you use |

## Threat model

**In scope**

- A malicious or curious app on the same phone trying to read Verbatide's storage, intercept the clipboard, or trick the accessibility service into inserting text somewhere unintended.
- A network attacker trying to read or modify provider traffic.
- A provider or intermediary that logs more than expected.
- A hostile or tampered settings backup file.
- A lost or stolen unlocked phone.
- Supply-chain tampering of build inputs and release artifacts.
- Accidental disclosure by the user, e.g. exporting keys to a synced folder.

**Out of scope**

- A rooted or fully compromised device, or a malicious OS build. App-private storage and the Keystore are trusted.
- A compromised provider account. Verbatide cannot protect data after a legitimate request reaches the provider.
- Screen readers, keyboards or clipboard managers that ignore the sensitive-clip flag. They are separate apps with their own permissions.
- Physical coercion, or an attacker who can unlock the phone and open the app.
- Denial of service against a provider.

## Trust boundaries

1. **App sandbox.** History and recordings are sealed (see "Data at rest" below); dictionary and log are ordinary app-private files. Any process with root, or an OS-level backup that ignores `allowBackup`, is outside the boundary. Sealing means a copy of the files alone (a device image, a backup that ignores the exclusions, a file read through a bug) is useless without this phone's Keystore; it does not defend against code running as the app, which can ask the Keystore for the key like the app does.
2. **Android Keystore.** Key material is generated and held by the keystore; the app stores only ciphertext. A broken or absent keystore is a downgrade, not a crash. Saving a key first retries the keystore at once; if it still fails, `SecurePrefs.putKey` writes nothing and returns false, and the key dialog asks whether to store the key unencrypted. Only that explicit consent (remembered for the phone) lets a key into the plain prefs file. Imports never ask: such keys are skipped and reported.
3. **Accessibility service.** This is the widest permission the app holds. It can read window content. The design limits what it does with that power (below).
4. **Network.** TLS to system-trusted CAs. No pinning. Cleartext is blocked except loopback; see "Network policy" for why a server on your home network needs https too.
5. **Clipboard.** A system-wide shared buffer. Verbatide marks its clips sensitive and clears them quickly, but cannot enforce how other apps treat them.
6. **Exported files.** Once written through the Storage Access Framework, the file belongs to wherever the user saved it.

## Data flows

### Dictation, on-device

```
mic → AudioCapture (PCM in memory) → sherpa-onnx (local) → dictionary → voice commands
    → optional cleanup (network, see below) → TextInjector → target field
    → optional history entry + optional WAV
```

No network request is made to transcribe. The service logs the model name and decode time, not the text.

### Dictation, cloud

```
mic → AudioCapture → WavAudio (header + PCM, streamed, never joined) → HTTPS multipart → provider /v1/audio/transcriptions
                                       └─ fal.ai: rest.fal.ai upload → queue.fal.run
    → transcript → dictionary → voice commands → optional cleanup HTTPS
    → TextInjector → target field → optional history
```

The WAV is capped at 25 MB; the upload body writes its 44-byte header and then the PCM buffer straight into the connection, so there is no second 25 MB copy in memory (`WavAudio`). The request budget scales with audio length (`TranscriberClient.budgetMs`, 45 to 180 s). Cancelling a dictation cancels the in-flight call and invalidates late callbacks through the attempt token.

### Cleanup

`PostProcessor.process` sends a system prompt plus a user message of the form:

```
<transcript>
…your words…
</transcript>
```

The tags exist so the model treats dictated instructions as data, not as commands. `temperature` is 0. A language guard names the language to keep; per-app tone instructions and dictionary spellings are appended. The result is checked by `CleanupGuard` against the level's allowed word-change ratio; if it changed too much, the original transcript is inserted instead.

### Daily usage check

`QuotaChecker` sends one chat completion per provider that has a cleanup key in either chain:

```json
{"model":"…","messages":[{"role":"user","content":"ok"}],"max_tokens":8,"temperature":0.0}
```

It is off by default and runs only after the user turns it on in Diagnostics. Then it runs at most once per 24 hours, triggered by service start and by the start of every recording, and only when the cloud is in use (cloud transcription, cleanup, or the on-device cloud fallback); it probes only the chains in use. The Diagnostics screen can also run it on demand. A 402 or 401/403 blocks that provider for 24 hours; 429 and inconclusive answers do not. Transcription-only providers are not probed: the next dictation after the block expires is the probe.

### Other egress

- **Model downloads:** `GET https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/<archive>.tar.bz2`. No user data, but GitHub sees your IP. The archive's SHA-256 and size are pinned in `ModelDownloader.kt` and verified before extraction; a mismatch is refused. While a download runs, `ModelDownloadService` (a `dataSync` foreground service, the reason for the `FOREGROUND_SERVICE` permissions) keeps the process alive and stops when the download ends. Its progress notification is the only use of `POST_NOTIFICATIONS`. On Android 13 and later the app asks for it once, when the first download starts; the download runs whether or not you allow it.
- **Benchmark:** sends kept audio to tested transcription providers and text to tested cleanup providers, after an on-screen confirmation.
- **WebDAV backup (off by default, `CloudBackup`, `WebDavClient`):** PUT/GET/MKCOL of one file in the folder the user entered, with HTTP Basic auth. The file is a `BackupCrypto` envelope (PBKDF2-HMAC-SHA256 600k + AES-256-GCM) made on the phone with the user's backup password, so the server stores only ciphertext. https only (plain http to localhost only), no user info in the address, redirects not followed so the password cannot be sent elsewhere. The server password and the backup password are kept in `KeystoreStore`; neither is ever exported.
- **Re-transcribe / re-run cleanup:** sends the kept WAV (decrypted in memory for the request) or the selected transcript through the configured chain.

## Accessibility: exactly what is subscribed

`res/xml/accessibility_service_config.xml`:

```
android:accessibilityEventTypes=
  typeViewFocused | typeViewAccessibilityFocused | typeViewClicked |
  typeWindowStateChanged | typeWindowsChanged | typeWindowContentChanged
android:accessibilityFlags=
  flagRetrieveInteractiveWindows | flagIncludeNotImportantViews
android:canRetrieveWindowContent="true"
android:notificationTimeout="100"
```

Why each event type is needed:

| Event | Why |
|---|---|
| `typeViewFocused` | A text field gained input focus: show the bubble. |
| `typeViewAccessibilityFocused` | TalkBack/Switch Access focus moved: show the bubble. |
| `typeViewClicked` | A tap can move focus inside a custom view that does not emit a focus event. |
| `typeWindowStateChanged` | A new activity or dialog appeared; the field may exist a moment later, so the check is repeated after 300 ms and 1 s. |
| `typeWindowsChanged` | Split screen, freeform windows and overlays change the window list without a state change. |
| `typeWindowContentChanged` | A field appeared inside an existing window; the check is debounced by 150 ms. |

**Deliberately absent:** `typeViewTextChanged` and `typeViewSelectionChanged`. The service does not follow what you type or where the caret moves. It only needs to know whether a non-password editable node has focus.

The service uses `canRetrieveWindowContent` for two things: finding the focused editable node (`TextInjector.captureTarget`, `findFocusedInput`) and performing the insertion action on it. It does not copy window text into storage. Password nodes are rejected by `TextInjector.isTextInput`, so the bubble stays hidden. From the tile, a dictation does not start while one has input focus (`TextInjector.passwordFocused`), and one that ends with a password field focused is captured as a password target and dropped at stop (`FieldWriter.isPassword`): the audio is not transcribed or sent, and nothing is copied.

## Insertion rules

1. **Capture at stop.** `pendingTarget = injector.captureTarget()` runs when the user stops recording, not when the result arrives. The target is a node plus its package and window id.
2. **Re-check liveness.** `stillThere` requires `node.refresh()`, `isVisibleToUser`, and either the captured window still active/focused or the captured package still owning the active window. Otherwise the text goes to the clipboard instead.
3. **Never re-target.** There is no search across other windows at insertion time and no walk over every `EditText`. This is what prevents text landing in another app or another field.
4. **Password check again.** A node that reports `isPassword` at insertion is refused. The text is not pasted, not copied, and not kept in history.
5. **Without the clipboard where nothing can be lost.** `ACTION_SET_TEXT` inserts at the caret (`setTextAtCaret`, which keeps the rest of the field) when the field is empty or showing its hint, or when it is a plain native field: no exposed spans (links, mentions), a known caret, and not inside a WebView. Setting text rewrites the whole field, so formatted and web editors are left to a paste. A hint is not content (`InsertionRules.fieldText`). A view reports a caret only when it holds real text, so text with no caret is either the hint, when it equals the field's hint (then the field counts as empty), or may be a placeholder that the app reports as text without flagging it (WhatsApp's "Message"). Such a field is never set, because the placeholder would end up in front of the transcript; it gets a paste. Text with a caret is content, even when it reads like the hint.
6. **Otherwise paste.** Prefer a labelled custom paste action, then `ACTION_PASTE`; both go through the clipboard. `ACTION_PASTE` is tried even when the node does not list it: a field lists it only while the clipboard holds something, and Verbatide clears its own clip after every paste. If the paste fails, nothing is set: where `ACTION_SET_TEXT` could go in, step 5 already tried it, and an editor that reports a failed set-text may still have taken the text. The transcript stays on the clipboard and the user is told.
7. **Clipboard hygiene.** `copy` sets `ClipDescription.EXTRA_IS_SENSITIVE` and clears the primary clip 600 ms after a successful paste unless "Keep a copy on the clipboard" is enabled; where the clipboard is readable, a clip that no longer holds the transcript is left alone (`clearLaterIfStill`). If the paste fails, the text deliberately stays on the clipboard and the user is told.
8. **Deletion.** "Delete that" removes the last inserted text only in the same package, within 15 minutes, and only when the inserted text still ends at the caret. Otherwise it refuses.

## Settings import and export

`SettingsBackup.export` writes a versioned JSON object. String, boolean and integer keys are an explicit allowlist; secrets are a separate optional object. A plain export therefore cannot contain a key by construction. Tones are read from `app_tones` and the dictionary from its own file, so a backup restores the stores where those values really live.

`SettingsBackup.plan` parses the file and describes what an import would do without writing anything; `apply` writes exactly that plan. It enforces:

- Custom endpoint URLs must parse as `http(s)` with a host.
- Cleartext `http` is allowed only for loopback (`localhost` or `127.0.0.1`), both by the URL validator and by the network security config.
- Provider names in `provider`, `stt_provider`, `chat_provider`, `stt_chain`, `chat_chain` and `backup_provider` must be known enum names.
- Secret keys must match the provider-slot pattern and must not be an `_owner` stamp, so an import cannot move a credential to a different provider. The unscoped legacy slots (`api_key`, `stt_api_key`, `chat_api_key`) are refused because nothing could read them safely.
- A malformed dictionary section is refused instead of being applied as an empty list, which would wipe the existing dictionary.
- When a Custom endpoint's scheme, host or port changes, its Custom key slot (and the shared slot plus owner stamp) is cleared on apply unless the file supplies a new key. Audio, text and the credential cannot silently follow the old URL to a new server.

Current UI:

- **Privacy & data › Import** decrypts a password-protected file if needed, then shows `ImportReviewDialog`: server changes and replaced or cleared keys first, then every setting change, then every ignored entry. **Apply** is the only action that writes; Cancel or Back leaves the settings untouched.
- `SettingsBackup.import` still exists as a small wrapper over `plan`/`apply` for code that has no tones prefs, but no screen calls it directly any more.

Export state:

- **Privacy & data** offers a keyless plain export (settings, tones and dictionary) and a keyed export protected by `BackupCrypto` (PBKDF2-HMAC-SHA256, 600k iterations (files record their own count, so older 310k exports still open), random 16-byte salt, AES-256-GCM, 128-bit tag, AAD bound to the format name, iteration count bounded on decrypt).

## Data at rest

History and kept recordings are sealed with one random 256-bit AES data key (`LocalDataCrypto`, `LocalData`).

- **Why a data key.** Every Keystore operation is a binder call, far too slow for paging and searching thousands of history lines. The Keystore key (`KeystoreStore`) protects only the data key, which is stored in its own slot (`local_data_key_v1`) and cached in memory after the first use.
- **The slot is not an API key.** `SecurePrefs` refuses to read or write it through the key API, no export or `CloudBackup.providerKeys` enumerates it (they list provider slots by name), the settings importer rejects the name, and the key list UI never shows it. Its value is registered with the redactor.
- **History line.** `v1:` + base64(`iv` 12 bytes | ciphertext | 128-bit tag), AES/GCM/NoPadding, a fresh random IV per line, associated data `verbatide-history-v1`. A plain JSON line (it starts with `{`, every older version) still parses; the first use with a working key rewrites the file once through the usual temp file and rename, under the history lock. Paging, search, count and the newest-entry lookup read sealed and plain lines alike. A sealed line that fails authentication among lines that open is a damaged line and goes to the `.corrupt` sidecar like any other.
- **Recording.** New recordings are `files/recordings/<id>.wav.enc`, a segmented AEAD in the STREAM construction (`RecordingFormat`): `"VREC" 0x02`, a random 7-byte nonce prefix, then segments of at most 64 KiB of plaintext, each AES-256-GCM under the data key with its 16-byte tag. The nonce is prefix | segment counter (4 bytes, big endian) | last flag (1 byte); the associated data is `verbatide-recording-v2:<id>` plus the header. A recording ends with exactly one final segment (empty only for an empty recording), so a dropped or cut final segment, a dropped or reordered middle segment, a segment from another file, a changed byte or a file renamed to another entry's id all fail to open. Old plain `<id>.wav` files stay readable. One GCM message per file was rejected because Android's Conscrypt buffers a whole GCM message until `doFinal`, for encrypting as well as decrypting. The WAV header and the PCM are written straight into a sealing stream that holds one segment; a re-transcription decrypts segment by segment into one array of exactly the plaintext size, and playback gives `MediaPlayer` a random-access `MediaDataSource` that decrypts only the segments it reads. No plaintext copy is ever written, and a sealed recording is never whole in memory during playback.
- **No working encrypted store.** If the Keystore does not work and no sealed data exists, history and recordings stay plain, as before; this is the same consent model as for keys. Once it works, plain history is converted and plain recordings stay readable. If sealed data exists and the store fails right now, nothing sealed is read, rewritten or deleted and nothing is written in plain next to it; it resumes when the store does.
- **Key lost.** When the slot cannot be decrypted (the Keystore key was reset, app data was restored on another phone: a failed authentication, not a failing Keystore), or the slot is missing while sealed data exists, the history file is moved, unchanged, to `transcription_history.json.locked`, which reads ignore and Delete all removes. A new key and a fresh history start, and the Home screen says once that older history could not be read on this phone. The old sealed lines are never called corrupt, rewritten or deleted. Sealed recordings that were kept cannot be opened any more and are cleaned up like other unreferenced recordings.
- **Backups.** The WebDAV backup and the keyed export work on decrypted entries inside their own password-based envelope; restored entries are written sealed. Android backup and device transfer exclude everything, the key store and the data key included.

## Key storage

- Two scopes per provider: `stt_api_key_<provider>` and `chat_api_key_<provider>`, plus shared `stt_api_key` / `chat_api_key` slots guarded by an `_owner` stamp.
- The owner stamp exists because the shared slot used to belong to "whichever provider was selected". Without it, reordering a chain would send the old primary's key to the new primary.
- A key is read only for the provider it is scoped to; a blank key means the provider is skipped.
- Clearing a key also clears the shared slot when this provider owns it and removes the legacy global key, so a cleared credential cannot be resurrected by a fallback path.
- Redaction happens at the boundary where errors become storage: `ProviderHealth.block` and every `LogStore.add` call that includes an error string.

## Network policy

```xml
<base-config cleartextTrafficPermitted="false">
  <trust-anchors><certificates src="system" /></trust-anchors>
</base-config>
<domain-config cleartextTrafficPermitted="true">
  <domain>localhost</domain><domain>127.0.0.1</domain>
</domain-config>
```

- No user-installed CAs are trusted, so a debugging proxy cannot transparently read provider traffic unless the app is rebuilt.
- No certificate pinning; a compromised public CA remains a risk, as with most apps.
- Custom endpoints are checked in settings and again on import.
- **Self-hosted servers on a home network.** Plain `http://` to `192.168.x.x`, `10.x.x.x` or a `.local` name is refused on purpose, not forgotten. The API key and the audio would cross the network unencrypted, and on a public or shared Wi-Fi anyone on the same network could read them or impersonate the server and answer with chosen text, which Verbatide would insert into a field. A private address does not make the path private: the phone leaves the house. Use an https address instead: Tailscale's HTTPS certificates (the name stays private to your tailnet) or a reverse proxy such as Caddy with a certificate in front of the server. The in-app message for such an address says this in plain words.
- The app never talks to a Verbatide-operated host, because none exists.

## Supply chain

Detailed in [build-and-ci.md](build-and-ci.md). Summary:

- Actions pinned to full commit SHAs.
- Gradle distribution pinned by SHA-256; wrapper JAR checked in both jobs.
- Android command-line tools zip checked by SHA-256 before extraction.
- Vendored `sherpa-onnx` AAR checked against `app/libs/SHA256SUMS` on every build, and that pin checked weekly against the upstream release asset.
- Maven and plugin dependencies verified by Gradle: a PGP signature from a pinned publisher key where the artifact is signed, SHA-256 otherwise; key servers off, keys committed in `gradle/verification-keyring.keys`. Robolectric's Android runtime jar goes through the same check instead of being fetched by Robolectric.
- Release signing key supplied only through CI secrets, decoded to a file that is deleted in an `always()` step; publishing is refused when the secret is absent. The signed APK must pass `apksigner verify` with the pinned release certificate, and its SHA-256 is published with the release.
- Build failure logs are scrubbed of secret values and key-shaped strings before being posted as an issue.
- A weekly workflow lists newer stable releases of every pinned dependency in one issue, so updates are prompted rather than remembered.
- No SBOM or build attestation yet; the release notes carry the APK hash, and the dependency set is the one pinned in `verification-metadata.xml`.
- Known vulnerabilities: every push checks the modules the APK ships (`:app:osvLockfile`, the resolved release runtime classpath) against osv.dev with a SHA-256-pinned osv-scanner, and fails on a finding. Build-time dependencies (the Android Gradle Plugin, lint, Robolectric) never ship; they are scanned weekly and reported in the "Dependency updates available" issue.

## Residual risks

- Model archives are pinned by SHA-256 in the source, so a swapped file in transit is caught; a change to the pin itself would have to be reviewed in the diff.
- The clipboard is a shared surface; 600 ms is short, not zero. Plain fields avoid it entirely; formatted and web editors still use it.
- History and recordings are sealed at rest, but the data key is available to code running as the app, and the transcript is plain in memory and on the clipboard while it is used. On a phone without a working Keystore they stay plain (with the same consent model as keys).
- A key that is gone for good means the older history cannot be read; the file is kept aside, not repaired.
- Re-transcribing or benchmarking a kept recording holds its plaintext in memory (up to 25 MB), plus one 64 KiB segment; writing and playing hold a segment only.
- A user who grants accessibility to a malicious app has already lost the game; Verbatide's own scope is narrow, but the platform permission is not.
