package com.julianrottenberg.verbatide

/**
 * What happens to a transcript between the STT answer and the text field:
 * dictionary, voice commands, the decision whether to run cleanup, and the
 * guard verdict on its result. Pure (no Android, no prefs, no threads) so live
 * dictation and the redo paths share it and tests cover it.
 *
 * [strings] resolves the messages the user sees (`Context.getString`).
 * [replacements] is `DictionaryManager.applyReplacements` bound to a context.
 * [CleanupGuard.check] is O(words²): call [accept] off the main thread.
 */
class TranscriptProcessor(
    private val strings: UiStrings,
    private val replacements: (String) -> String,
) {
    sealed interface Prepared {
        /** Nothing was said. */
        data object Silent : Prepared

        /** Whole utterance was "delete that". */
        data object DeleteLast : Prepared

        /** Whole utterance was a break command; insert [text], no history entry. */
        data class Break(
            val text: String,
        ) : Prepared

        /** Ordinary dictation: [text] is dictionary- and inline-command-processed. */
        data class Dictation(
            val text: String,
            val cleanup: CleanupPlan,
        ) : Prepared
    }

    sealed interface CleanupPlan {
        data object Off : CleanupPlan

        /** Cleanup cannot run: insert as spoken, note [failure] in history and tell the user [message]. */
        data class Skip(
            val failure: String,
            val message: String,
        ) : CleanupPlan

        data class Run(
            val providers: List<Provider>,
        ) : CleanupPlan
    }

    /** The text to insert and how to describe it in history. [failure] is null on a clean cleanup. */
    data class Settled(
        val text: String,
        val cleaned: Boolean,
        val failure: String?,
        val message: String?,
        val verdict: CleanupGuard.Verdict? = null,
    ) {
        /** The history entry for a cleanup that ran: [stt] with the outcome filled in. */
        fun toEntry(
            stt: HistoryEntry,
            provider: String,
            model: String,
            reasoning: PostProcessor.Reasoning,
            ms: Long,
        ) = stt.copy(
            text = text,
            // Keep the pre-cleanup text so history can show the difference and re-run cleanup without STT.
            rawText = stt.text,
            cleaned = cleaned,
            cleanupProvider = provider,
            cleanupModel = model,
            reasoning = if (reasoning == PostProcessor.Reasoning.DEFAULT || reasoning == PostProcessor.Reasoning.AUTO) "" else reasoning.key,
            cleanupMs = ms,
            failure = failure.orEmpty(),
        )
    }

    /** [usableCleanup] is only asked when cleanup is on and the text is short enough. */
    fun prepare(
        raw: String?,
        commandsOn: Boolean,
        cleanupOn: Boolean,
        usableCleanup: () -> List<Provider>,
    ): Prepared {
        if (raw.isNullOrBlank()) return Prepared.Silent
        // Dictionary replacements run on every transcript (cloud or local), so
        // they hold even when the provider ignored the vocabulary hint.
        val dictText = replacements(raw)
        // Voice commands are handled here, not in the prompt, so they behave
        // the same whatever cleanup level is chosen.
        when (val cmd = if (commandsOn) VoiceCommands.parse(dictText) else null) {
            VoiceCommands.Command.DeleteLast -> return Prepared.DeleteLast
            is VoiceCommands.Command.Break -> return Prepared.Break(cmd.text)
            null -> Unit
        }
        val text = VoiceCommands.inlineIfEnabled(commandsOn, dictText)
        val plan =
            when {
                !cleanupOn -> CleanupPlan.Off
                text.length > PostProcessor.MAX_INPUT_CHARS ->
                    CleanupPlan.Skip("too long to clean up", strings.get(R.string.dictation_cleanup_skip_too_long))
                else ->
                    usableCleanup().let {
                        if (it.isEmpty()) {
                            CleanupPlan.Skip("cleanup key missing", strings.get(R.string.dictation_cleanup_skip_no_key))
                        } else {
                            CleanupPlan.Run(it)
                        }
                    }
            }
        return Prepared.Dictation(text, plan)
    }

    /** What a redo-transcribe stores: same dictionary and inline commands as live, no whole-utterance commands. */
    fun redoText(
        raw: String,
        commandsOn: Boolean,
    ): String = VoiceCommands.inlineIfEnabled(commandsOn, replacements(raw))

    /** Applies the guard to a cleanup answer: the cleaned text, or the raw [transcript] with a note. */
    fun accept(
        transcript: String,
        cleaned: String,
        level: CleanupLevel,
        hasTone: Boolean,
        guardOn: Boolean,
    ): Settled {
        val verdict = CleanupGuard.check(transcript, cleaned, level, hasTone)
        if (guardOn && verdict is CleanupGuard.Verdict.Reject) {
            return Settled(
                text = transcript,
                cleaned = false,
                failure = "cleanup changed ${verdict.percent}% of words; kept your words",
                message = strings.get(R.string.dictation_cleanup_kept_words),
                verdict = verdict,
            )
        }
        return Settled(cleaned, cleaned = true, failure = null, message = null, verdict = verdict)
    }

    /** Cleanup failed on every provider: keep the transcript. [error] is the raw provider string. */
    fun failed(
        transcript: String,
        error: String?,
    ): Settled {
        // The reason in the user's language; the provider's raw wording is in the log.
        val reason = if (error.isNullOrBlank()) null else FailureText.describe(SafeError.summary(error), strings)
        return Settled(
            text = transcript,
            cleaned = false,
            failure = "cleanup failed: ${SafeError.summary(error)}",
            message =
                if (reason != null) {
                    strings.get(R.string.dictation_cleanup_failed_reason, reason)
                } else {
                    strings.get(R.string.dictation_cleanup_failed)
                },
        )
    }

    companion object {
        /** ISO-639-1 → display name, for the cleanup language guard. */
        private val LANG_NAMES =
            mapOf(
                "en" to "English",
                "de" to "German",
                "es" to "Spanish",
                "fr" to "French",
                "it" to "Italian",
                "pt" to "Portuguese",
                "nl" to "Dutch",
                "pl" to "Polish",
                "ru" to "Russian",
                "tr" to "Turkish",
                "ja" to "Japanese",
                "ko" to "Korean",
                "zh" to "Chinese",
            )

        fun langName(code: String): String = LANG_NAMES[code.lowercase()] ?: code

        /** The pinned language wins; else the detected one, so cleanup knows what NOT to translate. */
        fun languageHint(
            pinned: String,
            detected: String?,
        ): String? = if (pinned != "auto") langName(pinned) else detected
    }
}
