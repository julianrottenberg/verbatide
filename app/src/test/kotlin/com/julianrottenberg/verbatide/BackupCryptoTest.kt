package com.julianrottenberg.verbatide

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupCryptoTest {
    private val plain = """{"app":"verbatide","secrets":{"stt_api_key_groq":"gsk_live_secret"}}"""

    @Test fun `round trip with the right password`() {
        val enc = BackupCrypto.encrypt(plain, "correct horse".toCharArray())
        assertTrue(BackupCrypto.isEncrypted(enc))
        assertFalse(enc.contains("gsk_live_secret"))
        assertEquals(plain, BackupCrypto.decrypt(enc, "correct horse".toCharArray()))
    }

    @Test(expected = BackupCrypto.WrongPassword::class)
    fun `wrong password fails`() {
        val enc = BackupCrypto.encrypt(plain, "correct horse".toCharArray())
        BackupCrypto.decrypt(enc, "battery staple".toCharArray())
    }

    @Test(expected = BackupCrypto.WrongPassword::class)
    fun `tampered ciphertext fails`() {
        val o = JSONObject(BackupCrypto.encrypt(plain, "correct horse".toCharArray()))
        val ct = java.util.Base64.getDecoder().decode(o.getString("ciphertext"))
        ct[0] = (ct[0].toInt() xor 1).toByte()
        o.put("ciphertext", java.util.Base64.getEncoder().encodeToString(ct))
        BackupCrypto.decrypt(o.toString(), "correct horse".toCharArray())
    }

    @Test fun `new exports use 600,000 iterations and older 310,000 ones still open`() {
        val pw = "correct horse".toCharArray()
        assertEquals(600_000, org.json.JSONObject(BackupCrypto.encrypt("{}", pw.copyOf())).getInt("iterations"))
        val old = BackupCrypto.encrypt("""{"a":1}""", pw.copyOf(), iterations = 310_000)
        assertEquals(310_000, org.json.JSONObject(old).getInt("iterations"))
        assertEquals("""{"a":1}""", BackupCrypto.decrypt(old, pw.copyOf()))
    }

    @Test fun `each export uses a fresh salt and iv`() {
        val a = JSONObject(BackupCrypto.encrypt(plain, "correct horse".toCharArray()))
        val b = JSONObject(BackupCrypto.encrypt(plain, "correct horse".toCharArray()))
        assertNotEquals(a.getString("salt"), b.getString("salt"))
        assertNotEquals(a.getString("iv"), b.getString("iv"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `short passwords are refused`() {
        BackupCrypto.encrypt(plain, "short".toCharArray())
    }

    @Test(expected = IllegalArgumentException::class)
    fun `absurd iteration counts from a hostile file are refused`() {
        val o = JSONObject(BackupCrypto.encrypt(plain, "correct horse".toCharArray()))
        o.put("iterations", 2_000_000_000)
        BackupCrypto.decrypt(o.toString(), "correct horse".toCharArray())
    }

    @Test fun `plain backups are not mistaken for encrypted ones`() {
        assertFalse(BackupCrypto.isEncrypted(plain))
        assertFalse(BackupCrypto.isEncrypted("not json"))
    }
}
