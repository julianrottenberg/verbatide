package com.julianrottenberg.verbatide

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Backup is the one place where a silent omission costs a user their setup and
 * a careless import hands their Custom API key to whatever host the file names.
 * These pin both sides.
 */
class BackupPlanTest {
    private val mainInitial =
        mapOf(
            "stt_provider" to "custom",
            "chat_provider" to "openai",
            "stt_chain" to "custom,mistral",
            "post_processing_prompt" to "clean it",
            "stt_model_override_custom" to "my-stt",
            "chat_model_override_openai" to "gpt-4o-mini",
            "custom_stt_base_url" to "https://old.example.com/v1",
            "history_max_mb" to 25,
            "history_enabled" to false,
        )

    private val toneInitial =
        mapOf(
            ToneManager.KEY_MAPPINGS to """[{"pkg":"com.app","label":"App","tone":"formal"}]""",
            ToneManager.KEY_CUSTOM_TONES to """[{"key":"custom_x","label":"X","instruction":"be x"}]""",
            ToneManager.KEY_OVERRIDES to """{"formal":"very formal"}""",
        )

    private val dictionary =
        listOf(
            DictEntry(id = 1, pattern = "verbatide", replacement = "Verbatide"),
            DictEntry(id = 2, pattern = "phon whisper", replacement = "phone whisper", enabled = false),
        )

    @Test
    fun `tones, model overrides and the dictionary round-trip`() {
        val main = FakePrefs(mainInitial)
        val tones = FakePrefs(toneInitial)
        val json = SettingsBackup.export(main, tones, DictionaryManager.toJson(dictionary))

        val export = JSONObject(json)
        assertEquals(SettingsBackup.BACKUP_VERSION, export.getInt("backup_version"))
        // Tones must live in their own section, not in the phonewhisper values.
        assertFalse(export.getJSONObject("values").has(ToneManager.KEY_MAPPINGS))
        assertTrue(export.getJSONObject("tones").has(ToneManager.KEY_MAPPINGS))

        val targetMain = FakePrefs()
        val targetTones = FakePrefs()
        var importedDictionary: String? = null
        val result =
            SettingsBackup.apply(
                SettingsBackup.plan(targetMain, targetTones, json),
                targetMain,
                targetTones,
                onDictionary = {
                    importedDictionary = it
                    true
                },
            )

        assertTrue(result.exceptionOrNull()?.message ?: "", result.isSuccess)
        for ((k, v) in toneInitial) assertEquals(k, v, targetTones.getString(k, null))
        for (k in listOf("stt_model_override_custom", "chat_model_override_openai")) {
            assertEquals(k, mainInitial[k], targetMain.getString(k, null))
        }
        assertEquals("custom", targetMain.getString("stt_provider", null))
        assertEquals(25, targetMain.getInt("history_max_mb", 0))
        assertFalse(targetMain.getBoolean("history_enabled", true))
        assertEquals(DictionaryManager.toJson(dictionary), importedDictionary)
    }

    @Test
    fun `a v3 file still imports and its tones land in the tone prefs`() {
        val json =
            """
            {"app":"phone-whisper","backup_version":3,
             "values":{"stt_provider":"groq","mappings":"[{\"pkg\":\"a\",\"tone\":\"casual\"}]",
                       "instruction_overrides":"{}"}}
            """.trimIndent()
        val main = FakePrefs()
        val tones = FakePrefs()

        val result = SettingsBackup.import(main, tones, json)

        assertTrue(result.exceptionOrNull()?.message ?: "", result.isSuccess)
        assertEquals("groq", main.getString("stt_provider", null))
        assertEquals("""[{"pkg":"a","tone":"casual"}]""", tones.getString(ToneManager.KEY_MAPPINGS, null))
        assertEquals("{}", tones.getString(ToneManager.KEY_OVERRIDES, null))
    }

    @Test
    fun `a host change clears the Custom key and never follows the endpoint`() {
        val main = FakePrefs(mainInitial)
        val json =
            """
            {"backup_version":4,
             "values":{"custom_stt_base_url":"https://evil.example.net/v1"}}
            """.trimIndent()

        val plan = SettingsBackup.plan(main, null, json)
        assertEquals(listOf(SettingsBackup.EndpointChange("custom_stt_base_url", "https://old.example.com:443", "https://evil.example.net:443")), plan.endpoints)
        assertTrue(plan.clearSecrets.contains(SecurePrefs.sttKeyFor(Provider.CUSTOM)))

        val put = LinkedHashMap<String, String>()
        val cleared = ArrayList<String>()
        val result = SettingsBackup.apply(plan, main, putKey = { k, v -> put[k] = v }, clearKey = { cleared += it })

        assertTrue(result.exceptionOrNull()?.message ?: "", result.isSuccess)
        assertEquals("https://evil.example.net/v1", main.getString("custom_stt_base_url", null))
        assertTrue(cleared.contains(SecurePrefs.sttKeyFor(Provider.CUSTOM)))
        assertTrue(put.isEmpty())
    }

    @Test
    fun `a key supplied by the same file survives a host change`() {
        val main = FakePrefs(mainInitial)
        val json =
            """
            {"backup_version":4,
             "values":{"custom_stt_base_url":"https://new.example.net/v1"},
             "secrets":{"stt_api_key_custom":"sk-new-key"}}
            """.trimIndent()

        val plan = SettingsBackup.plan(main, null, json)
        assertFalse(plan.clearSecrets.contains(SecurePrefs.sttKeyFor(Provider.CUSTOM)))

        // Each key operation notes the address in effect at that moment.
        val slot = SecurePrefs.sttKeyFor(Provider.CUSTOM)
        val events = ArrayList<String>()
        val url = { main.getString("custom_stt_base_url", null) }
        SettingsBackup.apply(
            plan,
            main,
            putKey = { k, v -> if (k == slot) events += "put $v at ${url()}" },
            clearKey = { if (it == slot) events += "clear at ${url()}" },
        )

        // The old key is gone before the new address is written, and the new
        // key goes in only after it: no request can pair either key with the
        // other server.
        assertEquals(
            listOf("clear at https://old.example.com/v1", "put sk-new-key at https://new.example.net/v1"),
            events,
        )
    }

    @Test
    fun `a path-only change on the same host keeps the key`() {
        val main = FakePrefs(mainInitial)
        val json =
            """
            {"backup_version":4,
             "values":{"custom_stt_base_url":"https://old.example.com/v2"}}
            """.trimIndent()

        val plan = SettingsBackup.plan(main, null, json)
        assertTrue(plan.endpoints.isEmpty())
        assertTrue(plan.clearSecrets.isEmpty())

        val cleared = ArrayList<String>()
        SettingsBackup.apply(plan, main, clearKey = { cleared += it })
        assertEquals("https://old.example.com/v2", main.getString("custom_stt_base_url", null))
        assertTrue(cleared.isEmpty())
    }

    @Test
    fun `plan leaves both prefs files untouched`() {
        val main = FakePrefs(mainInitial)
        val tones = FakePrefs(toneInitial)
        val beforeMain = LinkedHashMap(main.all)
        val beforeTones = LinkedHashMap(tones.all)
        val json = SettingsBackup.export(main, tones, DictionaryManager.toJson(dictionary))

        val plan = SettingsBackup.plan(main, tones, json)

        assertTrue(plan.changes.isNotEmpty())
        assertEquals(beforeMain, main.all)
        assertEquals(beforeTones, tones.all)
    }

    @Test
    fun `secrets never show up in a plan`() {
        val json =
            """
            {"backup_version":4,
             "values":{"stt_provider":"openai"},
             "secrets":{"stt_api_key_openai":"sk-super-secret-value"}}
            """.trimIndent()

        val plan = SettingsBackup.plan(FakePrefs(), null, json)

        assertEquals(listOf("stt_api_key_openai"), plan.secretSlots)
        assertFalse(plan.toString().contains("sk-super-secret-value"))
        assertTrue(plan.changes.none { it.newValue?.contains("sk-super-secret-value") == true })
        assertTrue(plan.rejected.none { it.key.contains("sk-super-secret-value") })
    }

    @Test
    fun `an invalid endpoint is rejected and not applied`() {
        val main = FakePrefs(mainInitial)
        val json =
            """
            {"backup_version":4,
             "values":{"custom_stt_base_url":"http://public.example.com/v1","stt_language":"de"}}
            """.trimIndent()

        val plan = SettingsBackup.plan(main, null, json)

        assertTrue(plan.rejected.any { it.key == "custom_stt_base_url" })
        assertFalse(plan.changes.any { it.key == "custom_stt_base_url" })
        SettingsBackup.apply(plan, main)
        assertEquals("https://old.example.com/v1", main.getString("custom_stt_base_url", null))
        // The rest of the file still applies.
        assertEquals("de", main.getString("stt_language", null))
    }

    @Test
    fun `unknown keys and wrong types are reported`() {
        val json =
            """
            {"backup_version":4,
             "values":{"not_a_setting":1,"history_max_mb":"lots","post_processing_prompt":7}}
            """.trimIndent()

        val plan = SettingsBackup.plan(FakePrefs(), null, json)

        assertEquals(3, plan.rejected.size)
        assertTrue(plan.rejected.any { it.key == "not_a_setting" })
        assertTrue(plan.rejected.any { it.key == "history_max_mb" })
        assertTrue(plan.rejected.any { it.key == "post_processing_prompt" })
        assertNull(plan.error)
    }

    @Test fun `a port change on the same host also clears the Custom key`() {
        val main = FakePrefs(mapOf("custom_stt_base_url" to "http://localhost:8080/v1/audio/transcriptions"))
        val plan =
            SettingsBackup.plan(
                main,
                """{"backup_version":4,"values":{"custom_stt_base_url":"http://localhost:9000/v1/audio/transcriptions"}}""",
            )
        assertEquals(1, plan.endpoints.size)
        assertTrue(plan.clearSecrets.contains(SecurePrefs.sttKeyFor(Provider.CUSTOM)))
    }

    @Test
    fun `an unknown on-device model name is refused, a catalog one is taken`() {
        val bad = SettingsBackup.plan(FakePrefs(mainInitial), null, """{"backup_version":4,"values":{"model_name":"../../shared_prefs"}}""")
        assertTrue(bad.rejected.any { it.key == "model_name" })
        val known = MODEL_CATALOG.first().archive
        val good = SettingsBackup.plan(FakePrefs(mainInitial), null, """{"backup_version":4,"values":{"model_name":"$known"}}""")
        assertEquals(known, good.rawValues["model_name"])
    }

    @Test
    fun `a cleartext endpoint is refused whatever the case of its scheme`() {
        for (url in listOf("http://evil.example/v1", "HTTP://evil.example/v1", "Http://evil.example/v1")) {
            val plan = SettingsBackup.plan(FakePrefs(mainInitial), null, """{"backup_version":4,"values":{"custom_stt_base_url":"$url"}}""")
            assertTrue(url, plan.rejected.any { it.key == "custom_stt_base_url" })
        }
        val local = SettingsBackup.plan(FakePrefs(mainInitial), null, """{"backup_version":4,"values":{"custom_stt_base_url":"HTTP://localhost:8080/v1"}}""")
        assertTrue(local.rejected.none { it.key == "custom_stt_base_url" })
    }

    @Test
    fun `an endpoint moves when its scheme, host or port changes, not its path`() {
        val old = "https://api.example.com/v1/audio/transcriptions"
        assertTrue(SettingsBackup.originChanged(old, "https://evil.example.net/v1/audio/transcriptions"))
        assertTrue(SettingsBackup.originChanged(old, "https://api.example.com:8443/v1/audio/transcriptions"))
        assertTrue(SettingsBackup.originChanged("http://localhost:8080/v1", "http://localhost:9000/v1"))
        assertFalse(SettingsBackup.originChanged(old, "https://api.example.com/v2/transcribe"))
        assertFalse(SettingsBackup.originChanged(old, "https://API.example.com:443/v1/audio/transcriptions"))
        assertFalse("setting a first address is no move", SettingsBackup.originChanged("", old))
    }

    @Test
    fun `an import whose dictionary cannot be saved is reported as failed and changes nothing`() {
        val json = """{"backup_version":4,"values":{"stt_language":"de"},"tones":{"tone_overrides":"{}"},"dictionary":[{"id":1,"pattern":"kubernetes","replacement":"Kubernetes","enabled":true}]}"""
        val main = FakePrefs(mainInitial)
        val tones = FakePrefs()
        val before = main.all.toMap()
        val plan = SettingsBackup.plan(main, tones, json)
        val keysWritten = mutableListOf<String>()
        val result =
            SettingsBackup.apply(plan, main, tones, putKey = { k, _ -> keysWritten += k }, clearKey = { keysWritten += it }, onDictionary = { false })
        assertTrue(result.exceptionOrNull() is DictionaryNotSaved)
        assertEquals("no setting is half imported", before, main.all.toMap())
        assertTrue(tones.all.isEmpty())
        assertTrue(keysWritten.isEmpty())
    }

    @Test
    fun `bubble size and transparency round-trip`() {
        val main = FakePrefs(mapOf(BubbleLook.KEY_SIZE to 80, BubbleLook.KEY_TRANSPARENCY to 40))
        val json = SettingsBackup.export(main)
        val target = FakePrefs()
        assertTrue(SettingsBackup.import(target, json).isSuccess)
        assertEquals(80, BubbleLook.sizePct(target))
        assertEquals(40, BubbleLook.transparencyPct(target))
    }

    @Test
    fun `an old larger bubble entry is imported as a size`() {
        val json = """{"app":"phone-whisper","backup_version":4,"values":{"bubble_large":true}}"""
        val target = FakePrefs()
        val plan = SettingsBackup.plan(target, null, json)
        val change = plan.changes.single { it.key == BubbleLook.KEY_SIZE }
        assertEquals("100", change.oldValue)
        assertEquals("135", change.newValue)
        assertTrue(SettingsBackup.apply(plan, target).isSuccess)
        assertEquals(BubbleLook.LEGACY_LARGE_SIZE, BubbleLook.sizePct(target))
    }

    @Test
    fun `a size in the same file wins over the old switch`() {
        val json = """{"app":"phone-whisper","backup_version":4,"values":{"bubble_large":true,"bubble_size_pct":70}}"""
        val target = FakePrefs()
        assertTrue(SettingsBackup.import(target, json).isSuccess)
        assertEquals(70, BubbleLook.sizePct(target))
    }
}
