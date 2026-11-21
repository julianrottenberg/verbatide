package com.julianrottenberg.verbatide.testing

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.julianrottenberg.verbatide.AppPrefs
import com.julianrottenberg.verbatide.CloudChatTransport
import com.julianrottenberg.verbatide.CloudSttTransport
import com.julianrottenberg.verbatide.ContextDictationLookups
import com.julianrottenberg.verbatide.DictationPipeline
import com.julianrottenberg.verbatide.DictationUi
import com.julianrottenberg.verbatide.DictionaryManager
import com.julianrottenberg.verbatide.EngineLocalStt
import com.julianrottenberg.verbatide.HandlerDictationThreads
import com.julianrottenberg.verbatide.LogStoreDictationLog
import com.julianrottenberg.verbatide.PendingRecording
import com.julianrottenberg.verbatide.PrefsHealthStore
import com.julianrottenberg.verbatide.SystemDictationClock
import com.julianrottenberg.verbatide.TextInjector
import com.julianrottenberg.verbatide.TranscriptProcessor
import com.julianrottenberg.verbatide.WhisperAccessibilityService
import com.julianrottenberg.verbatide.uiStrings
import java.util.concurrent.CountDownLatch

/**
 * One dictation through [DictationPipeline], wired as [WhisperAccessibilityService]
 * wires it (same production seams, the real [TextInjector]), except that the
 * recorded audio comes from [dictate]'s argument through the pipeline's own
 * `stopAudio` parameter instead of the microphone, and the [DictationUi] is a
 * recorder instead of the bubble's message pill.
 */
object PipelineHarness {
    class Result {
        val done = CountDownLatch(1)

        @Volatile var message: String? = null
    }

    fun dictate(
        ctx: Context,
        service: WhisperAccessibilityService,
        pcm: ByteArray,
    ): Result {
        val result = Result()
        val injector = TextInjector(service)
        val handler = Handler(Looper.getMainLooper())
        val prefs = AppPrefs.of(ctx)
        val pipeline =
            DictationPipeline(
                prefs = prefs,
                processor = TranscriptProcessor(ctx.uiStrings()) { DictionaryManager.applyReplacements(ctx, it) },
                local = EngineLocalStt(ctx),
                sttTransport = CloudSttTransport(ctx),
                chatTransport = CloudChatTransport(ctx),
                health = PrefsHealthStore(prefs),
                field = injector,
                recording = PendingRecording(ctx),
                lookups = ContextDictationLookups(ctx),
                ui =
                    object : DictationUi {
                        override fun progress(text: String) = Unit

                        override fun finished(
                            message: String?,
                            durationMs: Long,
                        ) {
                            result.message = message
                            result.done.countDown()
                        }
                    },
                strings = ctx.uiStrings(),
                threads = HandlerDictationThreads(handler),
                clock = SystemDictationClock,
                log = LogStoreDictationLog("VerbatideTest"),
            )
        // start() belongs on the main thread, as in the service.
        handler.post { pipeline.start(injector::captureTarget, null) { pcm } }
        return result
    }
}
