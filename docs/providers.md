# Providers

Transcription and cleanup are separate choices. Each half has its own ordered chain, its own keys, and its own failover state. Everything except fal.ai speaks the same OpenAI-compatible contract, so adding a provider is mostly a base URL and a model name.

## Matrix

Defaults come from `ProviderConfig.defaultsFor`.

| Provider | STT | Cleanup | Transcription default | Cleanup default | Base host |
|---|---|---|---|---|---|
| OpenAI | yes | yes | `whisper-1` | `gpt-4o-mini` | `api.openai.com` |
| Groq | yes | yes | `whisper-large-v3-turbo` | `llama-3.3-70b-versatile` | `api.groq.com/openai/v1` |
| OpenRouter | yes | yes | `openai/whisper-large-v3` | `openai/gpt-4o-mini` | `openrouter.ai/api/v1` |
| Together AI | yes | yes | `openai/whisper-large-v3` | `Qwen/Qwen3.5-9B` | `api.together.ai/v1` |
| Venice AI | yes | yes | `whisper-large-v3` | `venice-uncensored` | `api.venice.ai/api/v1` |
| Mistral | yes | yes | `voxtral-mini-latest` | `mistral-small-latest` | `api.mistral.ai/v1` |
| NanoGPT | yes | yes | `Whisper-Large-V3` | `openai/gpt-4o-mini` | `api.nano-gpt.com/api/v1` |
| MiniMax | yes | yes | `asr-1.0` | `MiniMax-M3.1-Flash` | `api.minimax.io/v1` |
| fal.ai | yes | no | `wizper` | none | `queue.fal.run/fal-ai/wizper` |
| Custom | yes | yes | your model | your model | your URL |

A model name can be overridden per provider for each half. Overrides are stored under `stt_model_override_<provider>` and `chat_model_override_<provider>`, so switching the primary never hands one provider's model name to another. A pre-0.9.23 global override is adopted once by the then-primary and retired.

## Chains

`ProviderConfig.chain(prefs, purpose)` returns an ordered list that is never empty. `saveChain` mirrors the head into the legacy `stt_provider` / `chat_provider` keys so a downgrade still boots. Adding, removing and reordering go through `appendToChain`, `removeFromChain`, `moveInChain` and `select`; the last entry cannot be removed.

`ProviderHealth.order` puts blocked entries at the back. If every entry is blocked, the full chain comes back: one doomed request is better than a silent failure based on a stale block.

### When a chain moves on

`FallbackPolicy.afterAttempt` decides after every attempt, for transcription and cleanup alike.

| Failure | Switch to next? | Block for 24 h? |
|---|---|---|
| 402, "insufficient balance", "quota", "credit", "billing" | yes if another entry exists | yes, also for the last entry |
| 401, 403, "unauthorized", "invalid api key", "authentication" | yes if another entry exists | yes, also for the last entry |
| Empty transcript | yes, if another entry exists | no |
| 429, 5xx, other 4xx, network error, HTML interstitial, timeout | yes, if another entry exists | no |

The classification lives in `ProviderHealth.classify`. It matches `\b402\b` and `\b40[13]\b` so digits inside IDs and timings do not trigger a switch.

Any failure tries the next entry; only quota and auth failures park a provider. An empty transcript is treated as "a quiet room looks the same as an ASR that dropped the audio": try the next entry, but do not park the provider. Transient failures (rate limits, server errors, network errors, an attempt that exceeds its time budget) also move on without parking, so an outage at one provider doesn't cost the dictation. A quota or auth failure parks even the last provider, so a dry account stops paying for one doomed request per dictation. Parked providers are not removed from the chain: they move to the back and are still tried as a last resort. The chain logic is `ProviderChain.kt`, shared by live dictation, re-transcribe and re-cleanup.

### Daily usage check

`QuotaChecker` probes every provider that appears in either chain and has a cleanup key. The probe is a chat completion with the user message `ok`, `max_tokens` 8, temperature 0. It is off by default (`QuotaChecker.DEF_DAILY_CHECK`). When the user turns it on, it runs at most once per 24 hours from the service: at service start and at the start of every recording, and only while the cloud is in use. Diagnostics has a manual trigger that works either way.

- 402 or quota-shaped body → block the chat side for 24 h.
- 401/403 → block the chat side.
- 429 → treat as OK for blocking purposes; the account answered.
- Anything inconclusive → leave the existing state alone.

Transcription-only providers are skipped: there is no cheap chat endpoint to probe. Their 24-hour block is released by expiry, and the first dictation after that is the probe.

## Per-provider notes

### OpenAI

The reference shape for everything else: multipart `/v1/audio/transcriptions`, `verbose_json` requested for the detected language, and `/v1/chat/completions` for cleanup. `reasoning_effort` is sent only for LOW/MEDIUM/HIGH; OFF sends nothing.

### Groq

Same OpenAI shape on `api.groq.com/openai/v1`. Dictionary terms go in the `prompt` form field.

### OpenRouter

Proxies both halves. Any OpenRouter model slug works in the override rows. Reasoning uses OpenRouter's `reasoning` object (`{"effort": …}` or `{"enabled": false}`).

### Together AI

Together rejects `response_format=verbose_json`, so the app omits it there. `language` is sent explicitly even for `auto`, because Together treats an omitted language as English and will translate non-English speech. Reasoning fields follow Together's documented `reasoning` / `reasoning_effort` shape.

### Venice AI

Standard OpenAI-compatible endpoints. No special-casing in the transport.

### Mistral

Voxtral is the STT model. The dictionary is sent as repeated `context_bias` form fields, one phrase per field, with spaces converted to `_` and at most 100 phrases of 80 characters. A single comma-joined value biases nothing. Mistral rejects unknown JSON fields with a 422, so reasoning is sent only where the endpoint documents it.

### NanoGPT

OpenAI-compatible base at `api.nano-gpt.com/api/v1`. No transport quirks.

### MiniMax

Three quirks, all handled in the client:

- ASR lives at `/v1/speech_to_text` and takes the language as an HTTP **header**, not a form field. It documents no prompt/vocabulary hint.
- `MiniMax-M3.1-Flash` cannot disable thinking. Cleanup pins `reasoning_effort=low`, the fastest documented setting.
- Errors are OpenAI-shaped, with the HTTP status carrying the meaning, which is exactly what the failover logic needs.

### fal.ai

Transcription only, queue-based, `Authorization: Key …` rather than `Bearer`.

1. `POST https://rest.fal.ai/storage/upload/initiate?storage_type=fal-cdn-v3` → `upload_url`, `file_url`.
2. `PUT` the WAV bytes to `upload_url` (no auth header on the signed URL).
3. `POST https://queue.fal.run/fal-ai/wizper` with `audio_url`, `task: transcribe`, `language` (null for auto), `version: 3`, `chunk_level: segment`.
4. Poll `status_url` once a second for up to 90 seconds, then fetch `response_url`.

Wizper rejects `data:` URLs, so the storage upload is mandatory. The app does not delete the uploaded file; fal's storage policy governs it.

### Custom

Point transcription and cleanup at any OpenAI-compatible base URL with per-endpoint model names. `https` is required. `http` is accepted only for loopback (`localhost` or `127.0.0.1`), and the network security config permits cleartext only to those two hosts. A Custom transcription entry with no URL is skipped; it never falls back to OpenAI with your key.

## Keys

Keys are stored per provider and per purpose: `stt_api_key_<provider>` and `chat_api_key_<provider>`. A shared purpose slot exists for legacy installs and is trusted only when its `_owner` stamp matches the provider. That prevents a chain reorder from sending one provider's credential to another. Clearing a key clears the owner-owned shared slot and the legacy global key too.

## Adding a provider

1. Add an entry to `Provider` in `ProviderConfig.kt` with `supportsStt` / `supportsChat`.
2. Add its `Defaults` and wire `defaultsFor`.
3. Extend `fromString` with the spellings users might already have stored.
4. If it needs different auth or a non-multipart API, add a client like `FalTranscriber` and dispatch to it in `CloudSttTransport.transcribe` (`ProviderTransports.kt`; live dictation and re-transcribe) and in `BenchmarkRunner`.
5. If it has a documented vocabulary hint, extend `DictionaryManager.promptStyleFor`.
6. If it rejects unknown JSON fields, extend `PostProcessor.applyReasoning` carefully; a stray field kills the whole cleanup request.
7. Update this file and the provider table in the README.
8. Add a unit test for URL/model resolution and, where relevant, failover classification.
