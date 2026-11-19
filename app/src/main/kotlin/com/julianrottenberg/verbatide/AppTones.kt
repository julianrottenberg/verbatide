package com.julianrottenberg.verbatide

import android.content.Context
import android.content.res.Resources
import androidx.annotation.StringRes
import org.json.JSONArray
import org.json.JSONObject

data class AppToneMapping(
    val packageName: String,
    val appLabel: String,
    val toneKey: String,
)

/**
 * [label] and [description] hold the text of custom tones, which is entered by
 * the user and stored. Built-in tones carry [labelRes] and [descriptionRes]
 * instead, so the screen follows the app language; [displayLabel] and
 * [displayDescription] pick the right one.
 */
data class Tone(
    val key: String,
    val label: String,
    val description: String,
    val instruction: String,
    val isCustom: Boolean = false,
    @StringRes val labelRes: Int = 0,
    @StringRes val descriptionRes: Int = 0,
) {
    fun displayLabel(resources: Resources): String = if (labelRes != 0) resources.getString(labelRes) else label

    fun displayDescription(resources: Resources): String = if (descriptionRes != 0) resources.getString(descriptionRes) else description
}

object ToneManager {
    private const val PREFS = "app_tones"

    /** Stored description of a custom tone, kept English as data; shown via [R.string.tone_custom_desc]. */
    private const val CUSTOM_DESCRIPTION = "Custom tone."

    /** The file tones actually live in, so backups read/write the right store. */
    fun prefs(context: Context): android.content.SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    const val KEY_MAPPINGS = "mappings"
    const val KEY_CUSTOM_TONES = "custom_tones"
    const val KEY_OVERRIDES = "instruction_overrides"

    val TONES =
        listOf(
            Tone(
                key = "default",
                label = "",
                description = "",
                instruction = "",
                labelRes = R.string.tone_default,
                descriptionRes = R.string.tone_default_desc,
            ),
            Tone(
                key = "formal",
                label = "",
                description = "",
                instruction = "Formal register. Replace profanity and slang with neutral equivalents; use formal capitalization (e.g. German nouns capitalized, Sie instead of du). Do not add, drop, or restructure anything else — keep the speaker's sentences and wording intact.",
                labelRes = R.string.tone_formal,
                descriptionRes = R.string.tone_formal_desc,
            ),
            Tone(
                key = "casual",
                label = "",
                description = "",
                instruction = "Casual register. Keep slang, profanity, and contractions exactly as spoken. Change nothing beyond the base cleanup.",
                labelRes = R.string.tone_casual,
                descriptionRes = R.string.tone_casual_desc,
            ),
            Tone(
                key = "concise",
                label = "",
                description = "",
                instruction = "Delete filler words and redundant repetitions only. Keep every fact and keep the sentence structure; never compress ideas away.",
                labelRes = R.string.tone_concise,
                descriptionRes = R.string.tone_concise_desc,
            ),
            Tone(
                key = "email",
                label = "",
                description = "",
                instruction = "Format the text as a professional email: short greeting, well-structured paragraphs, appropriate sign-off. Do not change its content, facts, or meaning.",
                labelRes = R.string.tone_email,
                descriptionRes = R.string.tone_email_desc,
            ),
            Tone(
                key = "technical",
                label = "",
                description = "",
                instruction = "Keep technical terms, identifiers, and code references exactly as spoken. Fix only transcription errors and punctuation.",
                labelRes = R.string.tone_technical,
                descriptionRes = R.string.tone_technical_desc,
            ),
        )

    fun tone(key: String): Tone = TONES.firstOrNull { it.key == key } ?: TONES[0]

    // ---------- pure helpers (unit-tested) ----------

    fun makeCustomKey(
        label: String,
        instruction: String,
    ): String {
        val slug =
            label
                .lowercase()
                .replace(Regex("[^a-z0-9]+"), "-")
                .trim('-')
                .ifBlank { "tone" }
        return "custom_" + slug + "_" + Integer.toHexString(instruction.hashCode())
    }

    fun parseMappings(json: String?): List<AppToneMapping> {
        if (json.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(json)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                AppToneMapping(o.getString("pkg"), o.optString("label", o.getString("pkg")), o.getString("tone"))
            }
        }.getOrElse { emptyList() }
    }

    fun parseCustomTones(json: String?): List<Tone> {
        if (json.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(json)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val description = o.optString("description", CUSTOM_DESCRIPTION)
                Tone(
                    o.getString("key"),
                    o.getString("label"),
                    description,
                    o.getString("instruction"),
                    isCustom = true,
                    descriptionRes = if (description.isBlank() || description == CUSTOM_DESCRIPTION) R.string.tone_custom_desc else 0,
                )
            }
        }.getOrElse { emptyList() }
    }

    fun parseOverrides(json: String?): Map<String, String> {
        if (json.isNullOrBlank()) return emptyMap()
        return runCatching {
            val o = JSONObject(json)
            o.keys().asSequence().associateWith { o.getString(it) }
        }.getOrElse { emptyMap() }
    }

    /** Built-in tones with instruction overrides applied, followed by custom tones. */
    fun resolveTones(
        customsJson: String?,
        overridesJson: String?,
    ): List<Tone> {
        val overrides = parseOverrides(overridesJson)
        val builtIns =
            TONES.map { tone ->
                val override = overrides[tone.key]
                if (override != null) tone.copy(instruction = override) else tone
            }
        return builtIns + parseCustomTones(customsJson)
    }

    fun pruneToneFromMappings(
        mappings: List<AppToneMapping>,
        toneKey: String,
    ): List<AppToneMapping> = mappings.filterNot { it.toneKey == toneKey }

    /**
     * Mapping list after the app picker closes for [toneKey]. Selected packages
     * point at that tone, packages deselected for it lose their mapping, and
     * assignments belonging to other tones stay untouched.
     *
     * Selection, not visibility, decides: an app filtered out by the picker's
     * search box keeps its mapping because it is still in [selected].
     */
    fun applySelection(
        existing: List<AppToneMapping>,
        selected: Set<String>,
        labels: Map<String, String>,
        toneKey: String,
    ): List<AppToneMapping> {
        val kept = existing.filter { it.toneKey != toneKey && it.packageName !in selected }
        val assigned =
            selected.map { pkg ->
                val label =
                    labels[pkg]
                        ?: existing.firstOrNull { it.packageName == pkg }?.appLabel
                        ?: pkg
                AppToneMapping(pkg, label, toneKey)
            }
        return kept + assigned
    }

    fun toneFor(
        mappings: List<AppToneMapping>,
        packageName: String?,
        tones: List<Tone> = TONES,
    ): Tone {
        if (packageName == null) return TONES[0]
        val key = mappings.firstOrNull { it.packageName == packageName }?.toneKey ?: return TONES[0]
        return tones.firstOrNull { it.key == key } ?: TONES[0]
    }

    // ---------- context-backed storage ----------

    private var mappingsCache: Pair<String?, List<AppToneMapping>>? = null

    @Synchronized
    fun mappings(context: Context): List<AppToneMapping> {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_MAPPINGS, null)
        mappingsCache?.let { if (it.first == raw) return it.second }
        val parsed = parseMappings(raw)
        mappingsCache = raw to parsed
        return parsed
    }

    fun upsert(
        context: Context,
        mapping: AppToneMapping,
    ) {
        val list = mappings(context).filterNot { it.packageName == mapping.packageName } + mapping
        writeMappings(context, list)
    }

    fun remove(
        context: Context,
        packageName: String,
    ) {
        writeMappings(context, mappings(context).filterNot { it.packageName == packageName })
    }

    /** Replaces the whole mapping table, e.g. with the result of [applySelection]. */
    fun replaceMappings(
        context: Context,
        mappings: List<AppToneMapping>,
    ) = writeMappings(context, mappings)

    fun effectiveTones(context: Context): List<Tone> {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return resolveTones(prefs.getString(KEY_CUSTOM_TONES, null), prefs.getString(KEY_OVERRIDES, null))
    }

    fun instructionFor(
        context: Context,
        packageName: String?,
    ): String = toneFor(mappings(context), packageName, effectiveTones(context)).instruction

    fun addCustomTone(
        context: Context,
        label: String,
        instruction: String,
    ): Tone {
        val tone =
            Tone(
                makeCustomKey(label, instruction),
                label.trim(),
                CUSTOM_DESCRIPTION,
                instruction.trim(),
                isCustom = true,
                descriptionRes = R.string.tone_custom_desc,
            )
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val customs = parseCustomTones(prefs.getString(KEY_CUSTOM_TONES, null)) + tone
        val arr = JSONArray()
        customs.forEach {
            arr.put(
                JSONObject()
                    .put("key", it.key)
                    .put("label", it.label)
                    .put("description", it.description)
                    .put("instruction", it.instruction),
            )
        }
        prefs.edit().putString(KEY_CUSTOM_TONES, arr.toString()).apply()
        return tone
    }

    /** Edits a custom tone's instruction, or stores an override for a built-in tone. */
    fun setInstructionOverride(
        context: Context,
        key: String,
        instruction: String,
    ) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val customs = parseCustomTones(prefs.getString(KEY_CUSTOM_TONES, null))
        if (customs.any { it.key == key }) {
            val arr = JSONArray()
            customs.forEach {
                arr.put(
                    JSONObject()
                        .put("key", it.key)
                        .put("label", it.label)
                        .put("description", it.description)
                        .put("instruction", if (it.key == key) instruction.trim() else it.instruction),
                )
            }
            prefs.edit().putString(KEY_CUSTOM_TONES, arr.toString()).apply()
            return
        }
        if (TONES.none { it.key == key }) return
        val overrides = parseOverrides(prefs.getString(KEY_OVERRIDES, null)) + (key to instruction.trim())
        prefs.edit().putString(KEY_OVERRIDES, JSONObject(overrides).toString()).apply()
    }

    /** Removes a built-in tone's override, restoring its default instruction. */
    fun resetInstruction(
        context: Context,
        key: String,
    ) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val overrides = parseOverrides(prefs.getString(KEY_OVERRIDES, null)) - key
        prefs.edit().putString(KEY_OVERRIDES, JSONObject(overrides).toString()).apply()
    }

    /** Deletes a custom tone, its override (if any), and every app mapping pointing at it. */
    fun deleteCustomTone(
        context: Context,
        key: String,
    ) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val customs = parseCustomTones(prefs.getString(KEY_CUSTOM_TONES, null)).filterNot { it.key == key }
        val arr = JSONArray()
        customs.forEach {
            arr.put(
                JSONObject()
                    .put("key", it.key)
                    .put("label", it.label)
                    .put("description", it.description)
                    .put("instruction", it.instruction),
            )
        }
        val overrides = parseOverrides(prefs.getString(KEY_OVERRIDES, null)) - key
        prefs
            .edit()
            .putString(KEY_CUSTOM_TONES, arr.toString())
            .putString(KEY_OVERRIDES, JSONObject(overrides).toString())
            .apply()
        writeMappings(context, pruneToneFromMappings(mappings(context), key))
    }

    private fun writeMappings(
        context: Context,
        list: List<AppToneMapping>,
    ) {
        val arr = JSONArray()
        list.forEach {
            arr.put(JSONObject().put("pkg", it.packageName).put("label", it.appLabel).put("tone", it.toneKey))
        }
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_MAPPINGS, arr.toString()).apply()
        mappingsCache = arr.toString() to list
    }
}
