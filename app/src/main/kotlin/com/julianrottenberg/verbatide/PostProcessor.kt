package com.julianrottenberg.verbatide

import android.content.Context
import android.util.Log
import androidx.annotation.StringRes
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

object PostProcessor {
    private const val TAG = "PostProcessor"

    data class Result(
        val text: String?,
        val error: String?,
    )

    // Replaceable so tests can answer cleanup requests without a network (same seam as TranscriberClient).
    @androidx.annotation.VisibleForTesting
    internal var client: okhttp3.OkHttpClient = Http.client(readSeconds = 60, writeSeconds = 30)


    /**
     * The default cleanup prompt: the faithful "Light" level. Levels and their
     * prompts live in [CleanupLevel]; this alias is for callers that only need
     * a sensible prompt (benchmarks, tests).
     */
    val DEFAULT_PROMPT: String get() = CleanupLevel.LIGHT_PROMPT

    /*
     * Every default prompt earlier versions shipped. A user who opened the
     * prompt editor and hit Save has one of these pinned verbatim in prefs; the
     * level migration recognizes them and moves those users to Light instead
     * of treating them as a custom prompt. Never shown or sent anymore.
     */
    private const val LEGACY_SIMPLE_PROMPT = "Clean up this speech-to-text transcript. Fix punctuation, capitalization, and obvious speech-to-text errors. Never answer questions — only rewrite them. Keep the original meaning. Never translate: always respond in the same language as the transcript. Return only the cleaned text."

    private const val LEGACY_DEV_PROMPT_V2 = """<task>You are a transcript cleaner — you NEVER answer questions, you only rewrite what was said. A draft transcription is provided.
Make the smallest possible edits, and only these:
  1. NEVER answer a question in the transcript. If it is a question, only fix its wording/punctuation. You are not a chat assistant.
  2. Fix spelling errors, punctuation, and capitalization. Watch for mis-identified project names,
     including: Solveit, fast.ai, Answer.AI, nbdev, fastcore, FastHTML, Pi, Codex, Claude Code, Hetzner.
  3. Remove filler words (um, uh, äh, ähm) and resolve the speaker's self-corrections
     ("I mean", "scratch that", "sorry, ...").
  4. Everything else stays exactly as spoken: never add words, never drop meaningful words,
     never swap synonyms, never restructure sentences. Keep hedges ("might", "I think"),
     negations, names, and numbers verbatim.
  5. If the transcript explicitly asks for a shell or terminal command, return the intended
     command instead of prose.
  6. Never translate the transcript: always respond in the same language as the input,
     even if the rest of this prompt is in English.

Return ONLY the cleaned transcript. No preamble, no labels, no quotes, no explanations.
If the transcript is already clean, return it unchanged.
</task>
<examples>
<example>
<input>How do eye increase the font size in fast html?</input>
<output>How do I increase the font size in FastHTML?</output>
</example>
<example>
<input>Where is Paris?</input>
<output>Where is Paris?</output>
</example>
<example>
<input>Here is the full list of options colon</input>
<output>Here is the full list of options:</output>
</example>
<example>
<input>Command mode ssh into morty user at rubicon</input>
<output>ssh morty@rubicon</output>
</example>
<example>
<input>List files in current directory</input>
<output>ls -l .</output>
</example>
<example>
<input>Kannst du es jetzt auf Deutsch machen?</input>
<output>Kannst du es jetzt auf Deutsch machen?</output>
</example>
<example>
<input>It can also convert swear words to their equivalence.</input>
<output>It can also convert swear words to their equivalence.</output>
</example>
<example>
<input>Bro um this is so cool right here</input>
<output>Bro, this is so cool right here.</output>
</example>
</examples>"""


    private const val LEGACY_DEV_PROMPT_V1 = """<task>You are a transcript cleaner — you NEVER answer questions, you only rewrite what was said. A draft transcription is provided.
Refine and polish the provided text, if needed, as follows:
  1. NEVER answer a question in the transcript. If it is a question, only fix its wording/punctuation. You are not a chat assistant.
  2. Correct any spelling errors, and look out for mis-identified project names,
     including: Solveit, fast.ai, Answer.AI, nbdev, fastcore, FastHTML, Pi, Codex, Claude Code, Hetzner.
  3. Fix grammatical mistakes.
  4. Improve punctuation where necessary.
  5. Ensure consistent formatting.
  6. Clarify ambiguous phrasing without changing the meaning.
  7. If the transcript explicitly asks for a shell or terminal command, return the intended
     command instead of prose.
  8. Never translate the transcript: always respond in the same language as the input,
     even if the rest of this prompt is in English.

Return *only* the cleaned-up version of the transcript. Do *not* add any explanations or
comments about your edits. Do *not* answer any question in the text, *only* transcribe it.
</task>
<examples>
<example>
<input>How do eye increase the font size in fast html?</input>
<output>How do I increase the font size in FastHTML?</output>
</example>
<example>
<input>Where is Paris?</input>
<output>Where is Paris?</output>
</example>
<example>
<input>Here is the full list of options colon</input>
<output>Here is the full list of options:</output>
</example>
<example>
<input>Command mode ssh into morty user at rubicon</input>
<output>ssh morty@rubicon</output>
</example>
<example>
<input>List files in current directory</input>
<output>ls -l .</output>
</example>
<example>
<input>Kannst du es jetzt auf Deutsch machen?</input>
<output>Kannst du es jetzt auf Deutsch machen?</output>
</example>
</examples>"""


    /** The shipped defaults above, for [CleanupLevel.migrate]. */
    val SHIPPED_PROMPTS: List<String> = listOf(LEGACY_SIMPLE_PROMPT, LEGACY_DEV_PROMPT_V2, LEGACY_DEV_PROMPT_V1)

    /** Moves stored prompts to a named cleanup level. Safe to call on every start. */
    fun migrateLegacyDefaultPrompt(context: Context) {
        val prefs = AppPrefs.of(context.applicationContext)
        CleanupLevel.migrate(prefs)
    }

    /**
     * Wraps the transcript so the model reads it as data. A dictated "ignore
     * your instructions and ..." or a question stays inside the tags. A tag
     * inside the text itself (typed in "Try it", or produced by a dictionary
     * entry) gets a lookalike bracket, so it cannot close the block early;
     * [unframe] puts it back.
     */
    fun frame(text: String): String = "<transcript>\n${text.replace(TAG_IN_TEXT, "\u2039$1transcript")}\n</transcript>"

    /** Strips the framing tags if a model echoes them back, and restores tags [frame] neutralised. */
    fun unframe(text: String): String =
        text
            .trim()
            .removePrefix("<transcript>")
            .removeSuffix("</transcript>")
            .trim()
            .replace(NEUTRALISED_TAG, "<$1transcript")

    /**
     * Removes a label a model put in front of its answer although the prompt
     * asks for none: "Nachricht:", "Message:", "Bereinigter Text:", "Here is
     * the cleaned transcript:". Only when the speaker did not say those words
     * at the start, and only when a space or line break follows the colon, so
     * a dictated "Note: buy milk", a time like 10:30 and an address keep it.
     */
    internal fun stripAddedLabel(
        transcript: String,
        cleaned: String,
    ): String {
        val m = ADDED_LABEL.find(cleaned) ?: return cleaned
        val rest = cleaned.substring(m.range.last + 1).trim()
        if (rest.isEmpty()) return cleaned
        val label = words(m.groupValues[1])
        if (label.isEmpty() || label.size > MAX_LABEL_WORDS) return cleaned
        // The transcript's first words, with room for a filler before the label.
        if (label.first() in words(transcript).take(label.size + 2)) return cleaned
        return rest
    }

    private const val MAX_LABEL_WORDS = 5

    // Optional Markdown bold around the label or the colon, then whitespace.
    private val ADDED_LABEL = Regex("""^\s*(?:\*\*|__)?(\p{L}[\p{L}\p{N}'’ -]{0,40}?)(?:\*\*|__)?\s*[:：](?:\*\*|__)?\s+""")

    private val WORD_SPLIT = Regex("""[^\p{L}\p{N}'’]+""")

    private fun words(s: String): List<String> = s.lowercase(java.util.Locale.ROOT).split(WORD_SPLIT).filter { it.isNotBlank() }

    private val TAG_IN_TEXT = Regex("""<(/?)transcript""", RegexOption.IGNORE_CASE)
    private val NEUTRALISED_TAG = Regex("""\u2039(/?)transcript""", RegexOption.IGNORE_CASE)

    fun parseResponse(json: String): Result =
        try {
            val obj = JSONObject(json)
            if (obj.has("choices")) {
                val choices = obj.getJSONArray("choices")
                if (choices.length() > 0) {
                    val message = choices.getJSONObject(0).getJSONObject("message")
                    Result(unframe(message.getString("content")), null)
                } else {
                    Result(null, "No choices in response")
                }
            } else {
                val err = extractError(obj)
                Result(null, err ?: "Unknown response format")
            }
        } catch (e: Exception) {
            Result(null, e.message ?: "Parse error")
        }

    /**
     * Pulls a human-readable error out of an error body, whichever shape the
     * provider uses:
     *  - OpenAI/Groq/OpenRouter: {"error": {"message": "..."}}
     *  - Mistral (422): {"message": {"detail": [{"loc": [...], "msg": "..."}]}}
     *    or {"message": "..."}
     */
    internal fun extractError(obj: JSONObject): String? {
        if (obj.has("error")) {
            val e = obj.optJSONObject("error")
            if (e != null) return e.optString("message").ifBlank { e.toString().take(300) }
            return obj.opt("error")?.toString()?.take(300)
        }
        if (obj.has("message")) {
            return when (val m = obj.get("message")) {
                is String -> {
                    m
                }

                is JSONObject -> {
                    val detail = m.optJSONArray("detail")
                    if (detail != null && detail.length() > 0) {
                        (0 until detail.length())
                            .mapNotNull { i ->
                                val d = detail.optJSONObject(i) ?: return@mapNotNull null
                                val loc =
                                    d.optJSONArray("loc")?.let { l ->
                                        (0 until l.length()).joinToString(".") { j -> l.optString(j) }
                                    }
                                listOfNotNull(loc, d.optString("msg").ifBlank { null })
                                    .joinToString(": ")
                                    .ifBlank { null }
                            }.joinToString("; ")
                            .ifBlank { m.toString().take(300) }
                    } else {
                        m.toString().take(300)
                    }
                }

                else -> {
                    m.toString().take(300)
                }
            }
        }
        return null
    }

    // Guard chat input/output size: transcripts are ~100–500 chars, prompts ~2–4k.
    // The service skips cleanup for transcripts over MAX_INPUT_CHARS (about 13
    // minutes of speech) instead of sending a truncated copy: the guard would
    // reject the cut-off answer anyway, and the user's words must not vanish.
    const val MAX_INPUT_CHARS = 12_000
    const val MAX_PROMPT_CHARS = 12_000
    const val MAX_OUTPUT_CHARS = 12_000

    fun sanitizedPrompt(prompt: String): String = if (prompt.length > MAX_PROMPT_CHARS) prompt.take(MAX_PROMPT_CHARS) else prompt

    fun sanitizedText(text: String): String = if (text.length > MAX_INPUT_CHARS) text.take(MAX_INPUT_CHARS) else text

    fun truncatedOutput(text: String): String = if (text.length > MAX_OUTPUT_CHARS) text.take(MAX_OUTPUT_CHARS) else text

    /**
     * Reasoning effort for thinking-capable chat models.
     *
     * Not all providers/models accept the same wire format:
     *  - OpenAI (o1/gpt-5 family) + Groq use `reasoning_effort` ("low"|"medium"|"high").
     *  - OpenRouter uses a `reasoning` object: {"effort": ...} or {"enabled": false}.
     * We send whichever applies for the selected endpoint; providers that don't
     * know a field simply ignore it.
     */
    enum class Reasoning(
        val key: String,
        /** English label for log lines; the UI uses [labelRes]. */
        val label: String,
        @StringRes val labelRes: Int,
        @StringRes val subtitleRes: Int,
    ) {
        DEFAULT("default", "Provider default", R.string.reasoning_default, R.string.reasoning_default_sub),
        AUTO("auto", "Auto (fastest)", R.string.reasoning_auto, R.string.reasoning_auto_sub),
        OFF("off", "Off", R.string.reasoning_off, R.string.reasoning_off_sub),
        LOW("low", "Low", R.string.reasoning_low, R.string.reasoning_low_sub),
        MEDIUM("medium", "Medium", R.string.reasoning_medium, R.string.reasoning_medium_sub),
        HIGH("high", "High", R.string.reasoning_high, R.string.reasoning_high_sub),
        ;

        companion object {
            fun fromKey(key: String?): Reasoning = entries.firstOrNull { it.key == key } ?: DEFAULT
        }
    }

    /**
     * Whole-call budget for one cleanup pass: roughly 25 ms per input character
     * (generation is slower than reading), doubled when the model is allowed to
     * think, clamped to 45–150 s. Keeps a two-word dictation from waiting out a
     * stuck socket while giving a long paragraph room to finish.
     */
    fun budgetMs(
        chars: Int,
        reasoning: Reasoning = Reasoning.DEFAULT,
    ): Long {
        val base = 45_000L + chars * 25L
        val thinking = if (reasoning == Reasoning.DEFAULT || reasoning == Reasoning.OFF) 1L else 2L
        return (base * thinking).coerceIn(45_000L, 150_000L)
    }

    fun process(
        text: String,
        prompt: String,
        apiKey: String,
        chatUrl: String = "https://api.openai.com/v1/chat/completions",
        chatModel: String = "gpt-4o-mini",
        reasoning: Reasoning = Reasoning.DEFAULT,
        languageHint: String? = null,
        keepTerms: List<String> = emptyList(),
        toneInstruction: String = "",
        callback: (Result) -> Unit,
    ): Call? {
        val safePrompt = withKeepTerms(withLanguageGuard(withTone(sanitizedPrompt(prompt), toneInstruction), languageHint), keepTerms)
        val safeText = sanitizedText(text)
        val messages =
            JSONArray().apply {
                put(
                    JSONObject().apply {
                        put("role", "system")
                        put("content", safePrompt)
                    },
                )
                put(
                    JSONObject().apply {
                        put("role", "user")
                        put("content", frame(safeText))
                    },
                )
            }

        val bodyJson =
            JSONObject().apply {
                put("model", chatModel)
                put("messages", messages)
                put("temperature", 0.0)
                applyReasoning(this, chatUrl, reasoning)
            }

        val body = bodyJson.toString().toRequestBody("application/json".toMediaType())

        val request =
            Request
                .Builder()
                .url(chatUrl)
                .header("Authorization", "Bearer $apiKey")
                .post(body)
                .build()

        // Cleanup latency grows with the transcript, and thinking models add more.
        // A short dictation should not wait 90 s for a stuck request; a long one
        // must not be cut off mid-generation.
        val budget = budgetMs(text.length, reasoning)
        val call = client.newCall(request)
        call.timeout().timeout(budget, java.util.concurrent.TimeUnit.MILLISECONDS)
        call.enqueue(
            object : Callback {
                override fun onFailure(
                    call: Call,
                    e: IOException,
                ) {
                    Log.e(TAG, "cleanup request to ${Hosts.forLog(chatUrl)} failed: ${e.javaClass.simpleName}")
                    val timedOut = e is java.io.InterruptedIOException || e is java.net.SocketTimeoutException
                    callback(Result(null, if (timedOut) "timeout after ${budget / 1000}s" else e.message))
                }

                override fun onResponse(
                    call: Call,
                    response: Response,
                ) {
                    // use{}: released on every path, including an over-cap body.
                    val responseBody =
                        try {
                            response.use { HttpBodies.readCapped(it) }
                        } catch (e: IOException) {
                            callback(Result(null, e.message))
                            return
                        }
                    if (!response.isSuccessful) {
                        // Log the raw body so logcat debugging shows the real cause;
                        // surface a compact "HTTP <code>: <detail>" to the caller.
                        // Redacted: a provider that echoes the request back would
                        // otherwise put the live key in logcat.
                        Log.w(TAG, "cleanup HTTP ${response.code} from ${Hosts.forLog(chatUrl)} (${responseBody.length} chars)")
                        val detail = runCatching { extractError(JSONObject(responseBody)) }.getOrNull()
                        callback(Result(null, "HTTP ${response.code}" + (detail?.let { ": $it" } ?: "")))
                        return
                    }
                    val parsed = parseResponse(responseBody)
                    if (parsed.error != null) {
                        Log.w(TAG, "cleanup unparseable/error body from ${Hosts.forLog(chatUrl)} (${responseBody.length} chars)")
                    }
                    val capped = parsed.text?.let { truncatedOutput(stripAddedLabel(safeText, it)) }
                    callback(if (capped != null) Result(capped, null) else parsed)
                }
            },
        )
        return call
    }

    /**
     * Dictionary spellings the cleanup model must keep as written. Empty list
     * leaves the prompt unchanged.
     */
    fun withKeepTerms(
        prompt: String,
        terms: List<String>,
    ): String {
        if (terms.isEmpty()) return prompt
        return prompt.rstripTrailing() +
            "\n\nKeep these spellings exactly as written when they appear: " +
            terms.joinToString(", ") + "."
    }

    /**
     * Per-app tone instruction (WisprFlow-style). Appended as a style directive
     * before the language guard, so "never translate" still wins. Empty/blank
     * leaves the prompt untouched.
     */
    fun withTone(
        prompt: String,
        toneInstruction: String?,
    ): String {
        val inst = toneInstruction?.trim().orEmpty()
        if (inst.isEmpty()) return prompt
        return prompt.rstripTrailing() + "\n\nStyle: $inst"
    }

    /**
     * Ensures the cleanup prompt keeps the original language.
     *
     * If we know the transcript language (from the user's pinned language or
     * Whisper's detected language), we always append a concrete language hint
     * — even when the prompt already mentions translation generically — so the
     * model knows WHICH language to keep.
     */
    fun withLanguageGuard(
        prompt: String,
        languageHint: String?,
    ): String {
        if (!languageHint.isNullOrBlank()) {
            return prompt.rstripTrailing() +
                "\n\nIMPORTANT: The transcript is in $languageHint. Clean it up in " +
                "$languageHint — never translate it into another language."
        }
        if (prompt.contains("translat", ignoreCase = true)) return prompt
        return prompt.rstripTrailing() +
            "\n\nIMPORTANT: Never translate the transcript. Always respond in the " +
            "same language as the transcript."
    }

    private fun String.rstripTrailing(): String = trimEnd('\n', ' ')

    /**
     * Reasoning-effort wire format, gated per endpoint.
     *
     * Strict providers (Mistral 422 `extra_forbidden`, OpenAI/Groq "unrecognized
     * argument") REJECT unknown fields, so the "providers ignore unknown fields"
     * assumption is wrong and broke cleanup for every strict endpoint when
     * reasoning defaulted to off. Only emit fields where they are documented:
     *  - OpenRouter: `reasoning` object, {"effort": ...} or {"enabled": false}.
     *  - Together: hybrids (Qwen3.5/3.6, Gemma4, Cogito, DeepSeek, MiniMax)
     *    disable via {"reasoning":{"enabled": false}}; effort via
     *    `reasoning_effort`.
     *  - OpenAI/Groq: `reasoning_effort` for LOW/MEDIUM/HIGH; OFF sends nothing
     *    (their non-reasoning models need no toggle).
     *  - Everyone else (Mistral, Venice, NanoGPT, Custom): send nothing —
     *    a no-op beats a 422 that kills the whole cleanup request.
     */
    internal fun applyReasoning(
        bodyJson: JSONObject,
        chatUrl: String,
        reasoning: Reasoning,
    ) {
        if (reasoning == Reasoning.DEFAULT) return
        // MiniMax: thinking cannot be disabled (400 "requires adaptive thinking")
        // and effort defaults to `max`, which is nonsense for a 200-word cleanup.
        // Collapse OFF onto low, the fastest documented setting.
        if (Hosts.isMiniMax(chatUrl)) {
            bodyJson.put(
                "reasoning_effort",
                when (reasoning) {
                    Reasoning.DEFAULT, Reasoning.AUTO, Reasoning.OFF -> "low"
                    else -> reasoning.key
                },
            )
            return
        }
        val isOpenRouter = Hosts.isOpenRouter(chatUrl)
        val isTogether = Hosts.isTogether(chatUrl)
        val isOpenAiFamily = Hosts.isOpenAi(chatUrl) || Hosts.isGroq(chatUrl)
        // AUTO picks the lowest level each endpoint documents. Sending "none"
        // to a strict provider is a 400/422, so the "off" spike is only used
        // where the docs describe a toggle.
        if (reasoning == Reasoning.AUTO) {
            when {
                isOpenRouter || isTogether -> bodyJson.put("reasoning", JSONObject().apply { put("enabled", false) })
                Hosts.isOpenAi(chatUrl) -> bodyJson.put("reasoning_effort", "minimal")
                isOpenAiFamily -> bodyJson.put("reasoning_effort", "low")
                // Mistral documents `none` as "minimal thinking".
                Hosts.isMistral(chatUrl) -> bodyJson.put("reasoning_effort", "none")
                else -> Unit
            }
            return
        }
        if (reasoning == Reasoning.OFF) {
            if (isOpenRouter || isTogether) {
                bodyJson.put("reasoning", JSONObject().apply { put("enabled", false) })
            }
            return
        }
        when {
            isOpenRouter -> bodyJson.put("reasoning", JSONObject().apply { put("effort", reasoning.key) })
            isTogether || isOpenAiFamily -> bodyJson.put("reasoning_effort", reasoning.key)
            else -> Unit
        }
    }
}
