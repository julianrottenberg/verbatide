package com.julianrottenberg.verbatide

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle

/**
 * Every clipboard write in the app goes through here, so dictated text is
 * always flagged sensitive: Android 13+ hides it from the clipboard preview,
 * and keyboards that honour the flag keep it out of their clipboard history.
 */
object SensitiveClip {
    /** Returns false when the clipboard refused the clip (it then still holds whatever was there before). */
    fun copy(
        context: Context,
        text: String,
        label: String = "Verbatide dictation",
    ): Boolean {
        val clip = ClipData.newPlainText(label, text)
        clip.description.extras =
            PersistableBundle().apply {
                // Same key on every API level; the constant only exists from 33.
                putBoolean(
                    if (Build.VERSION.SDK_INT >= 33) ClipDescription.EXTRA_IS_SENSITIVE else "android.content.extra.IS_SENSITIVE",
                    true,
                )
            }
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
        return runCatching { cm.setPrimaryClip(clip) }.isSuccess
    }
}
