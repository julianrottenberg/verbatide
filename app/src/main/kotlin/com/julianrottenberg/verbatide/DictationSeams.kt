package com.julianrottenberg.verbatide

import android.content.Context
import android.os.Handler
import android.os.SystemClock
import android.util.Log
import kotlin.concurrent.thread

// Production implementations of the DictationPipeline interfaces.

class HandlerDictationThreads(
    private val handler: Handler,
) : DictationThreads {
    override fun background(
        name: String,
        task: () -> Unit,
    ) {
        thread(name = name) { task() }
    }

    override fun post(task: () -> Unit) {
        handler.post(task)
    }

    override fun postDelayed(
        delayMs: Long,
        task: () -> Unit,
    ): Cancellable {
        val r = Runnable { task() }
        handler.postDelayed(r, delayMs)
        return Cancellable { handler.removeCallbacks(r) }
    }
}

class EngineLocalStt(
    private val ctx: Context,
) : LocalStt {
    override fun ensureLoaded(): Boolean = LocalEngine.ensureLoaded(ctx)

    override fun modelName(): String = LocalEngine.loadedModel.ifBlank { LocalTranscriber.resolveModel(ctx) }

    override fun transcribe(
        pcm: ByteArray,
        stillWanted: () -> Boolean,
    ): String? = LocalEngine.transcribe(pcm, AudioCapture.SAMPLE_RATE, stillWanted)
}

class ContextDictationLookups(
    private val ctx: Context,
) : DictationLookups {
    override fun hasSttKey(provider: Provider): Boolean = SecurePrefs.getSttApiKey(ctx, provider).isNotBlank()

    override fun hasChatKey(provider: Provider): Boolean = SecurePrefs.getChatApiKey(ctx, provider).isNotBlank()

    override fun outputTerms(): List<String> = DictionaryManager.outputTerms(ctx)

    override fun toneInstruction(packageName: String?): String = ToneManager.instructionFor(ctx, packageName)
}

class LogStoreDictationLog(
    private val tag: String,
) : DictationLog {
    override fun diag(message: String) = LogStore.add(tag, message)

    override fun trace(message: String) {
        Log.i(tag, message)
    }

    override fun error(
        message: String,
        error: Throwable,
    ) {
        Log.e(tag, message, error)
    }
}

object SystemDictationClock : DictationClock {
    override fun elapsedMs(): Long = SystemClock.elapsedRealtime()

    override fun nowMs(): Long = System.currentTimeMillis()
}

/**
 * `getString` for [UiStrings]. With no arguments it must not go through
 * `String.format`, or a message containing `%` would throw.
 */
fun android.content.Context.uiStrings(): UiStrings = UiStrings { id, args -> if (args.isEmpty()) getString(id) else getString(id, *args) }
