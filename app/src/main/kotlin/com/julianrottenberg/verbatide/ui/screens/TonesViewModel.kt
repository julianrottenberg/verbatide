package com.julianrottenberg.verbatide.ui.screens

import android.app.Application
import android.content.Intent
import android.graphics.drawable.Drawable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.julianrottenberg.verbatide.AppToneMapping
import com.julianrottenberg.verbatide.Tone
import com.julianrottenberg.verbatide.ToneManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class LauncherApp(
    val packageName: String,
    val label: String,
    val icon: ImageBitmap?,
)

internal data class TonesUiState(
    val tones: List<Tone> = emptyList(),
    val mappings: List<AppToneMapping> = emptyList(),
    val apps: List<LauncherApp> = emptyList(),
    val appsLoading: Boolean = true,
    val isLoading: Boolean = true,
)

internal class TonesViewModel(
    application: Application,
) : AndroidViewModel(application) {
    private val _uiState = MutableStateFlow(TonesUiState())
    val uiState: StateFlow<TonesUiState> = _uiState.asStateFlow()

    private val pickerQuery = MutableStateFlow("")
    private val iconCache = HashMap<String, ImageBitmap?>()
    private var reloadJob: Job? = null

    @OptIn(FlowPreview::class)
    val filteredApps: StateFlow<List<LauncherApp>> =
        combine(_uiState, pickerQuery.debounce(150).distinctUntilChanged()) { state, query ->
            if (query.isBlank()) {
                state.apps
            } else {
                state.apps.filter { app ->
                    app.label.contains(query, ignoreCase = true) || app.packageName.contains(query, ignoreCase = true)
                }
            }
        }.flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        reload()
        loadApps()
    }

    fun setPickerQuery(query: String) {
        pickerQuery.value = query
    }

    fun reload() {
        reloadJob?.cancel()
        reloadJob =
            viewModelScope.launch {
                withContext(Dispatchers.IO) { refreshFromDisk() }
            }
    }

    suspend fun createTone(
        label: String,
        instruction: String,
    ): String =
        withContext(Dispatchers.IO) {
            val tone = ToneManager.addCustomTone(getApplication(), label, instruction)
            refreshFromDisk()
            tone.key
        }

    suspend fun saveInstruction(
        toneKey: String,
        instruction: String,
    ) {
        withContext(Dispatchers.IO) {
            ToneManager.setInstructionOverride(getApplication(), toneKey, instruction)
            refreshFromDisk()
        }
    }

    suspend fun resetInstruction(toneKey: String) {
        withContext(Dispatchers.IO) {
            ToneManager.resetInstruction(getApplication(), toneKey)
            refreshFromDisk()
        }
    }

    suspend fun deleteTone(toneKey: String) {
        withContext(Dispatchers.IO) {
            ToneManager.deleteCustomTone(getApplication(), toneKey)
            refreshFromDisk()
        }
    }

    suspend fun removeMapping(packageName: String) {
        withContext(Dispatchers.IO) {
            ToneManager.remove(getApplication(), packageName)
            refreshFromDisk()
        }
    }

    suspend fun applySelection(
        toneKey: String,
        selected: Set<String>,
    ) {
        withContext(Dispatchers.IO) {
            val existing = ToneManager.mappings(getApplication())
            val labels = _uiState.value.apps.associate { it.packageName to it.label }
            val updated = ToneManager.applySelection(existing, selected, labels, toneKey)
            ToneManager.replaceMappings(getApplication(), updated)
            refreshFromDisk()
        }
    }

    private fun refreshFromDisk() {
        val context = getApplication<Application>()
        _uiState.update {
            it.copy(
                tones = ToneManager.effectiveTones(context),
                mappings = ToneManager.mappings(context),
                isLoading = false,
            )
        }
    }

    private fun loadApps() {
        viewModelScope.launch {
            val apps =
                withContext(Dispatchers.IO) {
                    val context = getApplication<Application>()
                    val pm = context.packageManager
                    val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                    @Suppress("DEPRECATION")
                    val resolved = pm.queryIntentActivities(intent, 0)
                    val launcherApps =
                        resolved
                            .map { info ->
                                val packageName = info.activityInfo.packageName
                                packageName to info.loadLabel(pm).toString()
                            }.distinctBy { it.first }
                            .sortedBy { it.second.lowercase() }
                    val mappings = ToneManager.mappings(context)
                    val iconPackages = (launcherApps.map { it.first } + mappings.map { it.packageName }).distinct()
                    iconPackages.forEach { packageName ->
                        if (!iconCache.containsKey(packageName)) {
                            val drawable =
                                runCatching {
                                    resolved.firstOrNull { it.activityInfo.packageName == packageName }?.loadIcon(pm)
                                        ?: pm.getApplicationIcon(packageName)
                                }.getOrNull()
                            iconCache[packageName] = drawable.toAppIcon()
                        }
                    }
                    launcherApps.map { (packageName, label) -> LauncherApp(packageName, label, iconCache[packageName]) }
                }
            _uiState.update { it.copy(apps = apps, appsLoading = false) }
        }
    }

    private fun Drawable?.toAppIcon(): ImageBitmap? =
        try {
            this?.toBitmap(width = ICON_SIZE_PX, height = ICON_SIZE_PX)?.asImageBitmap()
        } catch (_: Exception) {
            null
        }

    private companion object {
        const val ICON_SIZE_PX = 128
    }
}
