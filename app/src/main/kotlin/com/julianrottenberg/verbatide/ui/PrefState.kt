package com.julianrottenberg.verbatide.ui

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.julianrottenberg.verbatide.AppPrefs

/** The app's main settings file. The name is part of the on-disk format: changing it would orphan every stored setting. */
const val MAIN_PREFS = AppPrefs.NAME

fun Context.mainPrefs(): SharedPreferences = getSharedPreferences(MAIN_PREFS, Context.MODE_PRIVATE)

@Composable
fun rememberMainPrefs(): SharedPreferences {
    val context = LocalContext.current
    return remember(context) { context.applicationContext.mainPrefs() }
}

/**
 * A counter that increments whenever any key in [prefs] changes, from this
 * screen, another screen or the accessibility service. Read it inside a
 * `remember(tick) { ... }` to recompute derived summaries, so a subtitle always
 * shows the value that is currently stored, even when another screen or the
 * accessibility service wrote it.
 */
@Composable
fun rememberPrefsTick(prefs: SharedPreferences): State<Int> {
    val tick = remember(prefs) { mutableIntStateOf(0) }
    DisposableEffect(prefs) {
        // Held strongly here: SharedPreferences keeps listeners in a weak map.
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> tick.intValue++ }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return tick
}

private class PrefState<T>(
    private val prefs: SharedPreferences,
    private val key: String,
    private val read: SharedPreferences.() -> T,
    private val write: SharedPreferences.Editor.(T) -> Unit,
) : MutableState<T> {
    val backing = mutableStateOf(prefs.read())
    override var value: T
        get() = backing.value
        set(v) {
            backing.value = v
            prefs.edit().apply { write(v) }.apply()
        }

    override fun component1(): T = value

    override fun component2(): (T) -> Unit = { value = it }

    fun refresh() {
        backing.value = prefs.read()
    }

    fun key() = key
}

@Composable
private fun <T> rememberPref(
    prefs: SharedPreferences,
    key: String,
    read: SharedPreferences.() -> T,
    write: SharedPreferences.Editor.(T) -> Unit,
): MutableState<T> {
    val state = remember(prefs, key) { PrefState(prefs, key, read, write) }
    DisposableEffect(prefs, key) {
        val listener =
            SharedPreferences.OnSharedPreferenceChangeListener { _, changed ->
                if (changed == null || changed == key) state.refresh()
            }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        state.refresh()
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return state
}

/** Two-way bound boolean preference that also follows changes made elsewhere. */
@Composable
fun rememberBooleanPref(
    key: String,
    default: Boolean,
    prefs: SharedPreferences = rememberMainPrefs(),
): MutableState<Boolean> = rememberPref(prefs, key, { getBoolean(key, default) }, { putBoolean(key, it) })

@Composable
fun rememberStringPref(
    key: String,
    default: String,
    prefs: SharedPreferences = rememberMainPrefs(),
): MutableState<String> = rememberPref(prefs, key, { getString(key, default) ?: default }, { putString(key, it) })

@Composable
fun rememberIntPref(
    key: String,
    default: Int,
    prefs: SharedPreferences = rememberMainPrefs(),
): MutableState<Int> = rememberPref(prefs, key, { getInt(key, default) }, { putInt(key, it) })
