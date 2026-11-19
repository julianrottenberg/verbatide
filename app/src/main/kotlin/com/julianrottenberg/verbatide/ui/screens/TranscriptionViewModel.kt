package com.julianrottenberg.verbatide.ui.screens

import android.app.Application
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.julianrottenberg.verbatide.AppPrefs
import com.julianrottenberg.verbatide.LocalEngine
import com.julianrottenberg.verbatide.LocalTranscriber
import com.julianrottenberg.verbatide.DownloadState
import com.julianrottenberg.verbatide.LogStore
import com.julianrottenberg.verbatide.MODEL_CATALOG
import com.julianrottenberg.verbatide.Model
import com.julianrottenberg.verbatide.ModelDownloader
import com.julianrottenberg.verbatide.R
import com.julianrottenberg.verbatide.SecurePrefs
import com.julianrottenberg.verbatide.WhisperAccessibilityService
import com.julianrottenberg.verbatide.ui.mainPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Progress of one model download, keyed by the model's archive name. */
sealed interface ModelProgress {
    data class Downloading(
        val fraction: Float,
    ) : ModelProgress

    data object Extracting : ModelProgress

    data class Failed(
        val message: String,
    ) : ModelProgress
}

/**
 * Owns on-device model state for the Transcription screen so downloads survive
 * recomposition and rotation. Downloads run on [ModelDownloader]'s own thread;
 * its callbacks only update a StateFlow. Disk checks run on Dispatchers.IO.
 */
class TranscriptionViewModel(
    app: Application,
) : AndroidViewModel(app) {
    private val prefs = app.mainPrefs()

    private val _installed = MutableStateFlow<Set<String>>(emptySet())

    /** Archive names of models that are on disk. */
    val installed: StateFlow<Set<String>> = _installed.asStateFlow()

    private val _progress = MutableStateFlow<Map<String, ModelProgress>>(emptyMap())
    val progress: StateFlow<Map<String, ModelProgress>> = _progress.asStateFlow()

    private val _messages = Channel<String>(Channel.BUFFERED)

    /** One-shot messages for a Snackbar. */
    val messages = _messages.receiveAsFlow()

    private fun str(
        @StringRes id: Int,
        vararg args: Any,
    ): String = getApplication<Application>().getString(id, *args)

    init {
        refreshInstalled()
        // A download keeps running when the user leaves this screen (it is in
        // a foreground service); coming back shows its progress again instead
        // of a Download button for a model that is already on its way.
        for (model in MODEL_CATALOG) ModelDownloader.attach(model, listenerFor(model))
    }

    fun refreshInstalled() {
        viewModelScope.launch {
            val found =
                withContext(Dispatchers.IO) {
                    MODEL_CATALOG.filter { ModelDownloader.isInstalled(getApplication(), it) }.map { it.archive }.toSet()
                }
            _installed.value = found
        }
    }

    /** True while any model is downloading or extracting. Only one at a time. */
    fun isBusy(): Boolean = _progress.value.values.any { it !is ModelProgress.Failed }

    fun select(model: Model) {
        prefs.edit().putString(AppPrefs.KEY_MODEL_NAME, model.archive).apply()
        LocalEngine.reloadAsync(getApplication())
    }

    fun download(model: Model) {
        // Guard against a second tap, and against two big downloads at once.
        if (isBusy()) return
        _progress.update { it + (model.archive to ModelProgress.Downloading(0f)) }
        viewModelScope.launch(Dispatchers.IO) {
            ModelDownloader.download(getApplication(), model, listenerFor(model))
        }
    }

    /** What a download's progress does to this screen; shared by new and resumed listeners. */
    private fun listenerFor(model: Model): (DownloadState) -> Unit =
        { state ->
            when (state) {
                is DownloadState.Downloading ->
                    _progress.update { it + (model.archive to ModelProgress.Downloading(state.progress)) }
                DownloadState.Extracting -> _progress.update { it + (model.archive to ModelProgress.Extracting) }
                DownloadState.Done -> {
                    _progress.update { it - model.archive }
                    _installed.update { it + model.archive }
                    select(model)
                    _messages.trySend(str(R.string.transcription_model_ready, model.name))
                }
                is DownloadState.Error -> {
                    LogStore.add("model", "Download of ${model.name} failed: ${SecurePrefs.redact(state.message)}")
                    val reason =
                        when (state.reason) {
                            DownloadState.Error.Reason.NO_SPACE -> str(R.string.download_error_space, state.neededMb, state.freeMb)
                            DownloadState.Error.Reason.CANCELLED -> str(R.string.download_error_cancelled)
                            DownloadState.Error.Reason.VERIFY -> str(R.string.download_error_verify)
                            DownloadState.Error.Reason.NETWORK -> str(R.string.download_error_network)
                            DownloadState.Error.Reason.OTHER -> str(R.string.download_error_other)
                        } + if (state.resumable) " " + str(R.string.download_error_resume) else ""
                    _progress.update { it + (model.archive to ModelProgress.Failed(reason)) }
                    _messages.trySend(str(R.string.transcription_download_failed, model.name, reason))
                }
            }
        }

    /** Stops a download; the partial file stays, so Retry resumes it. */
    fun cancel(model: Model) {
        ModelDownloader.cancel(model)
    }

    fun delete(model: Model) {
        viewModelScope.launch {
            val app = getApplication<Application>()
            val ok =
                withContext(Dispatchers.IO) {
                    val deleted = ModelDownloader.delete(app, model)
                    // Deleting the model in use moves the choice to another
                    // installed one (or none), and the engine follows, so the
                    // next dictation and the Home status agree.
                    val prefs = AppPrefs.of(app)
                    if (prefs.getString(AppPrefs.KEY_MODEL_NAME, "") == model.archive) {
                        val next = LocalTranscriber.resolveModel(app).takeIf { it != model.archive }.orEmpty()
                        prefs.edit().putString(AppPrefs.KEY_MODEL_NAME, next).apply()
                    }
                    if (LocalEngine.loadedModel == model.archive) LocalEngine.reload(app)
                    deleted
                }
            _progress.update { it - model.archive }
            refreshInstalled()
            _messages.trySend(
                if (ok) str(R.string.transcription_model_deleted, model.name) else str(R.string.transcription_delete_failed, model.name),
            )
        }
    }
}
