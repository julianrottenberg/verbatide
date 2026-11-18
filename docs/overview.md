# Overview

Verbatide is a push-to-talk dictation app for Android. It puts a small floating button over the app you are already using; you tap, speak, tap again, and the text lands in the field you were typing in. No keyboard switch, no separate notes app, no copy-paste round trip.

The design goal is narrow: keep your words. Cleanup is optional and bounded, the on-device mode fails closed, and the insertion path only ever targets the field you actually dictated into.

## Lineage

Verbatide is built on Phone Whisper by kafkasl. The floating bubble, the accessibility-based insertion and the sherpa-onnx integration come from there. This project adds the provider chains, the cleanup levels and guard, per-app tones, history with optional audio, encrypted key storage and a Compose settings shell.

## What is in the box

- **Two engines:** sherpa-onnx on the phone, or a cloud provider with your own API key.
- **Ten provider entries:** OpenAI, Groq, OpenRouter, Together AI, Venice AI, Mistral, NanoGPT, MiniMax, fal.ai (transcription only) and Custom.
- **Independent chains:** transcription and cleanup each have an ordered list with quota/auth failover and a 24-hour block for a dry account.
- **Cleanup with a ceiling:** Exact, Light, Standard, Polished or Custom, with "Protect my wording" rejecting an answer that changed too much.
- **Personalisation:** dictionary spellings, six built-in per-app tones plus custom ones, and whole-utterance voice commands.
- **Local records:** history on by default, kept audio off by default, both app-private and excluded from Android backup.
- **Diagnostics:** a bounded log of what each provider did, and a benchmark against your own recording.

## What it is not

- Not a keyboard, and not a replacement for one.
- Not a cloud service. There is no Verbatide backend, account or analytics pipeline.
- Not a background listener. The microphone opens when you dictate and closes when you stop.
- Not finished. The UI is mid-migration from Views to Compose; see [architecture.md](architecture.md#ui-migration-state).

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
