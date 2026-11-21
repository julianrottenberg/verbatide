package com.julianrottenberg.verbatide.testing

import android.app.Activity
import android.os.Bundle
import android.text.InputType
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout

/**
 * Host for the accessibility-service tests: a plain EditText that already
 * holds text, and a password EditText. Debug builds only (src/debug); the
 * release APK does not contain it. Nothing in the app refers to it.
 */
class FieldsActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val plain =
            EditText(this).apply {
                contentDescription = PLAIN_DESC
                setText(INITIAL_TEXT)
                setSelection(INITIAL_TEXT.length)
            }
        val password =
            EditText(this).apply {
                contentDescription = PASSWORD_DESC
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                setText(INITIAL_PASSWORD)
            }
        setContentView(
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                // Away from the right edge and the top, where the bubble sits.
                setPadding(48, 200, 160, 48)
                addView(plain, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                addView(password, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            },
        )
    }

    companion object {
        /** What the tests find the fields by (content descriptions). */
        const val PLAIN_DESC = "plain field"
        const val PASSWORD_DESC = "password field"
        const val INITIAL_TEXT = "Hello world"
        const val INITIAL_PASSWORD = "hunter2"
    }
}
