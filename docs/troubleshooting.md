# Troubleshooting

## The accessibility switch is greyed out or says "Restricted setting"

Android 13 and later block accessibility services for apps installed from a browser, a file manager or ADB. This is the most common first-run problem.

1. Open **Settings › Accessibility › Verbatide** and try to switch it on once. Android shows "Restricted setting".
2. Open **App info** for Verbatide (long-press the icon, or the app's page in system settings).
3. Tap **⋮** in the top-right corner and choose **Allow restricted settings**, then confirm.
4. Go back and switch Verbatide on.

The app's Home screen shows the same steps under **Switch greyed out?**, with an **Open app info** button. If the ⋮ menu has no such entry, a device policy may be preventing it.

## The microphone permission cannot be granted

If you denied the permission and Android no longer shows the dialog, the Home screen's **Allow** button changes to **Open app info** and the text says Android won't ask again.

Go to **App info › Permissions › Microphone** and choose **Allow**, then return to Verbatide. Without this permission, tapping the bubble shows "Microphone access is off. Open Verbatide to allow it."

## The bubble does not appear

The bubble is shown only when it has something to do. Check these in order:

1. **Is a text field focused?** The bubble appears when the focused node is editable and not a password field. A screen with no input, or a label that only looks like one, shows nothing.
2. **Is it a password field?** By design, password fields never show the bubble and nothing is pasted into them. If you start from the tile while one has focus, Verbatide says so and does not record; if a password field takes focus during a recording, the recording is dropped when you stop. Nothing is transcribed, sent or copied either way. Focus a normal field and dictate again.
3. **Does the app expose a focused input node?** Some games, canvases, remote-desktop clients and custom-drawn editors do not. Nothing can be inserted there.
4. **Is the dictation service on?** Check system **Settings › Accessibility**, or the Home screen checklist. If the service is off, there is no bubble.
5. **Is the bubble off-screen?** It docks to the left or right edge at the height you dragged it to. Rotating or folding the phone re-places it inside the new bounds. If it is still lost, restart the accessibility service; its position is stored per side and per mille of screen height.

**Alternatives that do not need the bubble:**

- Add the **Dictate** Quick Settings tile. Tap it to start, tap again to stop. It closes the shade first and waits 350 ms so focus returns to the app before the target is captured.
- The tile works while the bubble is hidden and is the intended route for Switch Access and one-handed use. TalkBack and Switch Access can also use the bubble itself: it is a real button with actions to discard and to move it.

**The bubble is too big, or covers what you are reading.** Set its size and transparency under **Personalize › Dictation bubble**. Transparency applies while it waits; it turns solid while it records and transcribes, so you can see it listening.

**The accessibility button turns Verbatide off.** Up to 0.12 Verbatide asked Android for the accessibility button, so its settings page had no on/off switch and the service stayed on only while a shortcut was assigned. From 0.13 it has a normal switch, and a shortcut, if you keep one, turns the service on and off instead of dictating. To get rid of the button, open **Settings › Accessibility › Verbatide** and turn off the Verbatide shortcut; Home shows this once after the update.

## "On-device model isn't ready"

The message is literal: `use_local` is on, but no model is loaded, and the cloud fallback is off. Nothing was sent.

- Open **Transcription**, download a model, and wait for "Installed, in use".
- If a model is installed but the service was started before it finished extracting, tap the model row again; that calls `reloadModel()`.
- If you want a cloud provider to handle this case, turn on **Use the cloud if the model isn't ready** (under **Transcription**, after switching on **Show advanced settings**). The app will say "On-device not ready. Using <provider>…" and log the fallback.

The fail-closed behaviour is deliberate: an on-device setup should not quietly upload audio because a file was missing.

## "Kept your words: cleanup changed too much"

Cleanup ran, but the answer changed more of your words than the selected level allows, so the guard threw it away and inserted your original transcript.

- This is the guard doing its job. **Cleanup › Protect my wording** is on by default.
- The guard measures weighted word changes. A respelling of a word (`their` → `there`) costs a quarter of an edit, and any other word change costs a full edit, so a one-word dictation cannot be swapped for another word for free.
- Some things are rejected at every level: every number the speaker said must still appear, and the number of negations (`not`, `never`, `n't`, `nicht`, `kein`, `niet`, `inte`, `не`…, in the 14 languages listed in the README) must be unchanged.
- If the level is too strict for what you want, move up one step: Exact → Light → Standard → Polished.
- If a per-app tone is assigned, the allowance rises to at most 60% for that app, because an email tone adds a greeting and sign-off.
- The history entry records the rejection and the percentage. If cleanup later succeeds on the same entry, **History** shows "What cleanup changed" with a word diff of the before and after text.
- **Cleanup › Try it** lets you run a sentence through the current level and see the percentage before you dictate.

Turning **Protect my wording** off inserts whatever the model returns. That is the only way to get an unconstrained rewrite.

## The text went to the clipboard instead of the field

This happens when the captured field is no longer usable at insertion time:

- you switched apps, or the field's window closed;
- the field disappeared (a dialog dismissed, a screen navigated);
- the app refused both paste and set-text;
- the field gave no cursor position and refused a paste. Its text might be the app's placeholder, so Verbatide does not overwrite it.

The app says "You left the field, so it's on the clipboard. Paste it where you want it." or "No text field was selected. It's on the clipboard." Paste it manually; nothing else is lost.

Normal insertion into a plain field does not use the clipboard. Formatted editors and web pages get a paste: the clip is flagged sensitive and cleared about 0.6 seconds after it. If you want it kept, turn on **Privacy & data › Keep a copy on the clipboard**.

## The transcript inserted into the wrong place

It should not. The target is captured when you stop recording and text is inserted only into that node, only while its window is active or its package is in front. If you see otherwise, note the app pair and report it with the diagnostic log attached.

The one expected case is that you moved to another app while transcription was running. Then the text goes to the clipboard rather than to the new app.

## Cloud transcription fails

The bubble shows a short error and the diagnostic log has the full attempt:

| Message | Meaning | Fix |
|---|---|---|
| `Add an API key in Verbatide › Transcription.` | No provider in the STT chain has a key | Add a key, or add a provider |
| `HTTP 401` / `HTTP 403`, "Key rejected" | Key wrong, revoked, or lacks access | Replace the key for that provider |
| `HTTP 402`, "Out of credit" | Account empty | Top up, or let the chain use the next provider |
| `HTTP 429`, "Rate limited" | Too many requests | The next provider is tried; add one to the fallback order (an advanced setting) |
| `HTTP 5xx`, "Provider error" | Provider-side failure | The next provider is tried; no 24-hour block is set |
| `timeout` | One attempt exceeded its budget (45 to 180 s, scaled to audio length) | The next provider is tried; if it was the last, retry or add a faster provider |
| `No speech detected` | The provider returned an empty transcript | Check the mic, speak closer, or try another provider |
| `Audio too large` | Over 25 MB | Record a shorter clip |

**Fallback order:** the chain is tried top to bottom, and any failure moves to the next entry. A provider that returned 402 or 401/403 is parked for 24 hours, even if it was the last entry; parked providers go to the back of the order, and the daily usage check, if you turned it on, clears the chat side earlier when a top-up landed. Cleanup follows the same rules.

`Diagnostics › Check usage now` shows what the probe saw. `Diagnostics › Diagnostic log` shows each attempt with status and timing.

## Cleanup fails while transcription works

- "Cleanup has no API key. Inserted as spoken.": the cleanup chain has no usable key. Add one under **Cleanup**, or turn cleanup off.
- "Cleanup failed (HTTP 422…). Inserted as spoken.": the provider rejected a field. This is usually a strict endpoint rejecting an unsupported option; the log names it. Switching that chain entry, or setting **Reasoning effort** to Provider default (under **Cleanup**, with advanced settings shown), is the quickest workaround.
- "Too long to clean up. Inserted as spoken.": transcripts over 12,000 characters skip cleanup rather than being truncated. The guard would reject a cut-off answer anyway.

In every failure case the raw transcript is inserted. Cleanup never costs you the dictation.

## A model download fails

A download keeps going while you use other apps; a notification shows its progress if notifications are allowed for Verbatide (Android 13 and later ask once, at the first download; you can change it in Android settings › Apps › Verbatide › Notifications). If it stops anyway, tap Retry: it continues where it stopped instead of starting over.

- Check free space: models are 100 to 465 MB before extraction.
- Each archive is checked against a SHA-256 and size pinned in the app. A mismatch is refused before anything is extracted, and the partial download is deleted; retry from the model row.
- The app fetches from `github.com/k2-fsa/sherpa-onnx/releases`. A blocked GitHub or a captive portal will fail here even when your provider works.
- On a metered connection the app warns before starting.
- Extraction runs in a staging directory and is only moved into `files/models/` after every file the recognizer needs is present; a failed extraction leaves no half-installed model to load. The extractor also rejects paths that escape the model directory.

## "Voice commands" ate words I dictated

Whole-utterance commands are conservative: only "delete that" (and close variants), "new paragraph" and "new line" are recognised. Inline breaks count only when the phrase starts at the beginning of the text or right after punctuation, so "we'll add a new line item" stays prose.

If you dictate those exact phrases literally, turn **Personalize › Voice commands** off. That restores literal transcription.

"Delete that" only removes text Verbatide inserted in the same app within the last 15 minutes, and only if the text still ends at the caret. Otherwise it says "Nothing to delete here".

## History is empty, or a recording cannot be re-transcribed

- **History off:** **Privacy & data › Save dictations** must be on. Turning it off stops new entries; it does not delete old ones.
- **No audio:** a recording exists only if **Keep recordings** was on *and* history was on when you dictated. Without a WAV, the detail sheet has no Play or Re-transcribe action.
- **"Older history could not be read" on Home:** the key that protects stored history is gone from this phone (a reset key store, or app data restored onto another phone). The old file was set aside untouched as `transcription_history.json.locked` and a new history started; **Delete all history** removes the old file. It cannot be opened without that key.
- **Retention:** history drops the oldest entries at the size or age limit, and their WAVs go with them.
- **Search:** the History tab filters on the text, the raw pre-cleanup text and the provider or model name. Clear the search field if old entries seem to have disappeared.

## Where to report a problem

Open an issue: <https://git.julianrottenberg.com/julianrottenberg/verbatide/issues>.

Include the app version (**Settings › About**), the phone and Android version, what you expected, and, if it is a provider problem, the relevant lines from **Diagnostics › Diagnostic log**. The log contains provider names, models, timings and redacted errors, never your transcript.
