package com.julianrottenberg.verbatide

/** The role of one piece of text in a word-level diff. */
enum class TextDiffKind {
    UNCHANGED,
    REMOVED,
    ADDED,
}

data class TextDiffPart(
    val text: String,
    val kind: TextDiffKind,
)

/** Pure text diffing, kept independent of Compose so it is straightforward to test. */
object TextDiff {
    // Whitespace, words (including apostrophes), then individual punctuation/symbols.
    private val TOKENS = Regex("\\s+|[\\p{L}\\p{N}]+(?:['’][\\p{L}\\p{N}]+)*|.")

    /**
     * Returns an aligned diff of [before] and [after].
     *
     * Matching is case-insensitive and treats all whitespace runs as equivalent;
     * the returned text uses the final version for unchanged tokens. Punctuation
     * is tokenized separately, so a punctuation-only edit remains visible.
     */
    fun wordDiff(
        before: String,
        after: String,
    ): List<TextDiffPart> {
        if (before == after) return listOfNotNull(TextDiffPart(after, TextDiffKind.UNCHANGED).takeIf { after.isNotEmpty() })
        if (before.isEmpty()) return listOfNotNull(TextDiffPart(after, TextDiffKind.ADDED).takeIf { after.isNotEmpty() })
        if (after.isEmpty()) return listOf(TextDiffPart(before, TextDiffKind.REMOVED))

        val oldTokens = TOKENS.findAll(before).map { it.value }.toList()
        val newTokens = TOKENS.findAll(after).map { it.value }.toList()

        // Bound memory for pathological imported records. Normal dictations are
        // far below this; a whole-text replacement is clearer than risking an OOM.
        if (oldTokens.size.toLong() * newTokens.size.toLong() > 4_000_000L) {
            return mergeParts(
                listOf(
                    TextDiffPart(before, TextDiffKind.REMOVED),
                    TextDiffPart(after, TextDiffKind.ADDED),
                ),
            )
        }

        val lengths = Array(oldTokens.size + 1) { IntArray(newTokens.size + 1) }
        for (i in oldTokens.indices.reversed()) {
            for (j in newTokens.indices.reversed()) {
                lengths[i][j] =
                    if (sameToken(oldTokens[i], newTokens[j])) {
                        lengths[i + 1][j + 1] + 1
                    } else {
                        maxOf(lengths[i + 1][j], lengths[i][j + 1])
                    }
                }
        }

        val parts = mutableListOf<TextDiffPart>()
        var i = 0
        var j = 0
        while (i < oldTokens.size || j < newTokens.size) {
            when {
                i < oldTokens.size && j < newTokens.size && sameToken(oldTokens[i], newTokens[j]) -> {
                    parts += TextDiffPart(newTokens[j], TextDiffKind.UNCHANGED)
                    i++
                    j++
                }

                j < newTokens.size && (i == oldTokens.size || lengths[i][j + 1] >= lengths[i + 1][j]) -> {
                    parts += TextDiffPart(newTokens[j], TextDiffKind.ADDED)
                    j++
                }

                else -> {
                    parts += TextDiffPart(oldTokens[i], TextDiffKind.REMOVED)
                    i++
                }
            }
        }
        return mergeParts(parts)
    }

    private fun sameToken(
        first: String,
        second: String,
    ): Boolean =
        if (first.isBlank() || second.isBlank()) {
            first.isBlank() && second.isBlank()
        } else {
            first.equals(second, ignoreCase = true)
        }

    private fun mergeParts(parts: List<TextDiffPart>): List<TextDiffPart> {
        val merged = mutableListOf<TextDiffPart>()
        for (part in parts) {
            val previous = merged.lastOrNull()
            if (previous?.kind == part.kind) {
                merged[merged.lastIndex] = previous.copy(text = previous.text + part.text)
            } else {
                merged += part
            }
        }
        return merged.filter { it.text.isNotEmpty() }
    }

    /**
     * The diff as a sentence for screen readers, e.g. "Removed: um. Added:
     * they're. Unchanged: the rest." Runs of the same kind are merged so the
     * announcement follows the text in order.
     */
    fun describe(parts: List<TextDiffPart>): String {
        val runs = ArrayList<Pair<TextDiffKind, StringBuilder>>()
        for (p in parts) {
            if (runs.isNotEmpty() && runs.last().first == p.kind) {
                runs.last().second.append(p.text)
            } else {
                runs += p.kind to StringBuilder(p.text)
            }
        }
        if (runs.none { it.first != TextDiffKind.UNCHANGED }) return "No changes."
        return runs
            .filter { it.second.isNotBlank() }
            .joinToString(" ") { (kind, text) ->
                val t = text.toString().trim()
                when (kind) {
                    TextDiffKind.REMOVED -> "Removed: $t."
                    TextDiffKind.ADDED -> "Added: $t."
                    TextDiffKind.UNCHANGED -> t
                }
            }
    }
}
