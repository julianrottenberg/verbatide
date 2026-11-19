package com.julianrottenberg.verbatide.ui.screens

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.julianrottenberg.verbatide.DictEntry
import com.julianrottenberg.verbatide.DictionaryManager
import com.julianrottenberg.verbatide.ui.mainPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class DictionaryUiState(
    val entries: List<DictEntry> = emptyList(),
    val enabled: Boolean = true,
    val isLoading: Boolean = true,
)

internal data class DictionaryEntryDeleted(
    val entry: DictEntry,
)

internal class DictionaryViewModel(
    application: Application,
) : AndroidViewModel(application) {
    private val _uiState = MutableStateFlow(DictionaryUiState())
    val uiState: StateFlow<DictionaryUiState> = _uiState.asStateFlow()

    private val _deletions = MutableSharedFlow<DictionaryEntryDeleted>(extraBufferCapacity = 2)
    val deletions: SharedFlow<DictionaryEntryDeleted> = _deletions

    /** A change could not be written; the list on screen still shows what is on disk. */
    private val _saveFailures = MutableSharedFlow<Unit>(extraBufferCapacity = 2)
    val saveFailures: SharedFlow<Unit> = _saveFailures

    private var reloadJob: Job? = null

    init {
        reload()
    }

    fun reload() {
        if (reloadJob?.isActive == true) return
        reloadJob =
            viewModelScope.launch {
                val (entries, enabled) =
                    withContext(Dispatchers.IO) {
                        val context = getApplication<Application>()
                        DictionaryManager.load(context) to DictionaryManager.enabled(context.mainPrefs())
                    }
                _uiState.update { it.copy(entries = entries, enabled = enabled, isLoading = false) }
            }
    }

    fun setEnabled(enabled: Boolean) {
        _uiState.update { it.copy(enabled = enabled) }
        viewModelScope.launch(Dispatchers.IO) {
            DictionaryManager.setEnabled(getApplication(), enabled)
        }
    }

    fun upsert(entry: DictEntry) {
        viewModelScope.launch {
            val saved = withContext(Dispatchers.IO) { DictionaryManager.upsert(getApplication(), entry) }
            if (saved) updateEntry(entry) else _saveFailures.emit(Unit)
        }
    }

    fun delete(entry: DictEntry) {
        viewModelScope.launch {
            val saved = withContext(Dispatchers.IO) { DictionaryManager.remove(getApplication(), entry.id) }
            if (!saved) {
                _saveFailures.emit(Unit)
                return@launch
            }
            _uiState.update { state -> state.copy(entries = state.entries.filterNot { it.id == entry.id }) }
            _deletions.emit(DictionaryEntryDeleted(entry))
        }
    }

    private fun updateEntry(entry: DictEntry) {
        _uiState.update { state ->
            val remaining = state.entries.filterNot { it.id == entry.id }
            state.copy(entries = (remaining + entry).sortedBy { it.pattern.lowercase() })
        }
    }
}
