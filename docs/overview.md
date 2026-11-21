# Overview

Verbatide is a push-to-talk dictation app for Android. It puts a small floating button over the app you are already using; you tap, speak, tap again, and the text lands in the field you were typing in. No keyboard switch, no separate notes app, no copy-paste round trip.

The design goal is narrow: keep your words. Cleanup is optional and bounded, the on-device mode fails closed, and the insertion path only ever targets the field you actually dictated into.

## Lineage

Verbatide is built on Phone Whisper by kafkasl. The floating bubble, the accessibility-based insertion and the sherpa-onnx integration come from there. This project adds the provider chains, the cleanup levels and guard, per-app tones, history with optional audio, encrypted key storage, the import review and a fully Compose UI.

## What is in the box

- **Two engines:** sherpa-onnx on the phone, or a cloud provider with your own API key.
- **Ten provider entries:** OpenAI, Groq, OpenRouter, Together AI, Venice AI, Mistral, NanoGPT, MiniMax, fal.ai (transcription only) and Custom.
- **Independent chains:** transcription and cleanup each have an ordered list with quota/auth failover and a 24-hour block for a dry account.
- **Cleanup with a ceiling:** Exact, Light, Standard, Polished or Custom, with "Protect my wording" rejecting an answer that changed too much.
- **Personalisation:** dictionary spellings, six built-in per-app tones plus custom ones, and whole-utterance voice commands.
- **Local records:** history on by default, kept audio off by default, both app-private and excluded from Android backup.
- **Reviewed import:** a backup lists its server changes, key changes and ignored entries before anything is applied.
- **Diagnostics:** a bounded log of what each provider did, and a benchmark against your own recording.

## What it is not

- Not a keyboard, and not a replacement for one.
- Not a cloud service. There is no Verbatide backend, account or analytics pipeline.
- Not a background listener. The microphone opens when you dictate and closes when you stop.
- Not finished. It is pre-1.0. The screens, insertion rules and cleanup guard have unit and Robolectric tests, and an instrumented suite (`scripts/device-tests.sh`: the Keystore, at-rest encryption, the accessibility service against a real app, and the on-device models) runs on an emulator by hand; CI only compiles it. See [architecture.md](architecture.md#screens).

## Where things are

| | |
|---|---|
| Source | <https://git.julianrottenberg.com/julianrottenberg/verbatide> |
| Releases | <https://git.julianrottenberg.com/julianrottenberg/verbatide/releases> |
| Issues | <https://git.julianrottenberg.com/julianrottenberg/verbatide/issues> |
| GitHub mirror | <https://github.com/julianrottenberg/verbatide> (read-only) |
| Privacy policy | [../PRIVACY.md](../PRIVACY.md) |
| Security policy | [../SECURITY.md](../SECURITY.md) |

## Read next

- [architecture.md](architecture.md): service, pipeline and storage
- [providers.md](providers.md): who speaks what, and the quirks
- [security.md](security.md): threat model and data flows
- [troubleshooting.md](troubleshooting.md): when the bubble, the mic or a provider misbehaves
- [contributing.md](contributing.md): building and changing the app
