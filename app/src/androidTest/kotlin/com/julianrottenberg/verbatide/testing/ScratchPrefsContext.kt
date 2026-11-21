package com.julianrottenberg.verbatide.testing

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences

/**
 * The app's Context with every SharedPreferences file renamed `scratch_<name>`.
 *
 * The key-storage tests run against the real AndroidKeyStore, but their
 * values must never land in (or delete) the files the app really uses, so a
 * developer who runs the suite on a phone that has Verbatide set up keeps
 * their keys. The Keystore key is the app's own (production creates the same
 * one on first use), so only the prefs files are redirected.
 */
class ScratchPrefsContext(
    base: Context,
) : ContextWrapper(base) {
    private fun scratch(name: String) = "scratch_$name"

    override fun getSharedPreferences(
        name: String,
        mode: Int,
    ): SharedPreferences = baseContext.getSharedPreferences(scratch(name), mode)

    override fun deleteSharedPreferences(name: String): Boolean = baseContext.deleteSharedPreferences(scratch(name))

    /** Where the file for [name] lives, for checking that it is gone. */
    fun prefsFile(name: String) = baseContext.dataDir.resolve("shared_prefs/${scratch(name)}.xml")

    fun cleanUp(vararg names: String) = names.forEach { baseContext.deleteSharedPreferences(scratch(it)) }
}
