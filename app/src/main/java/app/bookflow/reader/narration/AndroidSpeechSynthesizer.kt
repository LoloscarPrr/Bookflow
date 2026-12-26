package app.bookflow.reader.narration

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.io.File
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Android system-TTS adapter for Levtor's incremental narration migration.
 * Synthesizes one passage into a local WAV file so the existing Media3 player
 * can retain its playback controls and offset handling.
 *
 * This adapter is not yet wired into NarrationPlaybackService.
 */
internal class AndroidSpeechSynthesizer(context: Context) : AutoCloseable {
    private val engine = TextToSpeech(context.applicationContext) { status ->
        synchronized(this) {
            initialized = status == TextToSpeech.SUCCESS
            initializationFinished = true
            pendingInit?.invoke(initialized)
            pendingInit = null
        }
    }
    private var initialized = false
    private var initializationFinished = false
    private var pendingInit: ((Boolean) -> Unit)? = null

    suspend fun synthesize(passage: String, destination: File, speed: Float = 1f): File {
        require(passage.isNotBlank()) { "Cannot synthesize an empty passage." }
        val ready = suspendCancellableCoroutine<Boolean> { continuation ->
            synchronized(this) {
                if (initializationFinished) continuation.resume(initialized)
                else pendingInit = { success ->
                    if (continuation.isActive) continuation.resume(success)
                }
            }
            continuation.invokeOnCancellation {
                synchronized(this) { pendingInit = null }
            }
        }
        check(ready) { "Android TTS engine is unavailable." }
        destination.parentFile?.mkdirs()
        return suspendCancellableCoroutine { continuation ->
            val utteranceId = UUID.randomUUID().toString()
            engine.language = Locale.forLanguageTag("es-ES")
            engine.setSpeechRate(speed.coerceIn(0.6f, 1.5f))
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String) = Unit
                override fun onDone(id: String) {
                    if (id == utteranceId && continuation.isActive) continuation.resume(destination)
                }
                override fun onError(id: String) {
                    if (id == utteranceId && continuation.isActive) {
                        continuation.resumeWith(Result.failure(IllegalStateException("Android TTS synthesis failed.")))
                    }
                }
                override fun onError(id: String, errorCode: Int) = onError(id)
            })
            continuation.invokeOnCancellation { engine.stop(); destination.delete() }
            val result = engine.synthesizeToFile(passage, Bundle.EMPTY, destination, utteranceId)
            if (result == TextToSpeech.ERROR && continuation.isActive) {
                continuation.resumeWith(Result.failure(IllegalStateException("Android TTS refused the passage.")))
            }
        }
    }

    override fun close() {
        engine.stop()
        engine.shutdown()
    }
}
