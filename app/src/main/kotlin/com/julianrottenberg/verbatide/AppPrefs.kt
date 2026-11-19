package com.julianrottenberg.verbatide

import android.content.Context
import android.content.SharedPreferences

/**
 * The app's main settings file. The name predates the rename to Verbatide
 * and is kept so upgrades find their settings; use [AppPrefs.of] instead of
 * spelling it out.
 */
object AppPrefs {
    const val NAME = "phonewhisper"

    fun of(context: Context): SharedPreferences = context.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)
}
