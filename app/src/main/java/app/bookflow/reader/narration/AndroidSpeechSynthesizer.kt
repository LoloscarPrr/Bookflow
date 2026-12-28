package app.bookflow.reader.narration

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import java.io.File
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal class LocalVoiceUnavailable : IllegalStateException()

/** Owned by the service on Main. Only Media3 plays audio or applies the user's speed. */
internal class AndroidSpeechSynthesizer(context: Context) : AutoCloseable {
    private val appContext = context.applicationContext
    private val lock = Mutex()
    private var engine: TextToSpeech? = null

    private suspend fun openEngine(): TextToSpeech {
        // Some engines report a failure before the constructor returns.
        val initialized = CompletableDeferred<Boolean>()
        val tts = TextToSpeech(appContext) { initialized.complete(it == TextToSpeech.SUCCESS) }
        engine = tts
        if (withTimeoutOrNull(15_000L) { initialized.await() } != true) throw LocalVoiceUnavailable()
        withContext(Dispatchers.IO) {
            val voices = tts.voices.orEmpty().associateBy { it.name }
            val selected = preferredVoice(
                voices.values.map { it.description() }, tts.voice?.name, Locale.getDefault().country,
            ) ?: throw LocalVoiceUnavailable()
            if (tts.setVoice(voices.getValue(selected.name)) != TextToSpeech.SUCCESS ||
                tts.voice?.description()?.isLocalSpanish != true
            ) throw LocalVoiceUnavailable()
            check(tts.setSpeechRate(1f) == TextToSpeech.SUCCESS)
        }
        return tts
    }

    suspend fun synthesize(passage: String, destination: File) = lock.withLock {
        require(passage.isNotBlank() && passage.length <= TextToSpeech.getMaxSpeechInputLength())
        try {
            val tts = engine ?: openEngine()
            val utterance = UUID.randomUUID().toString()
            val finished = CompletableDeferred<Boolean>()
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String) = Unit
                override fun onDone(id: String) { if (id == utterance) finished.complete(true) }
                @Deprecated("Required for older TTS engines")
                override fun onError(id: String) { if (id == utterance) finished.complete(false) }
                override fun onError(id: String, errorCode: Int) {
                    if (id == utterance) finished.complete(false)
                }
                override fun onStop(id: String, interrupted: Boolean) {
                    if (id == utterance) finished.complete(false)
                }
            })
            val success = withTimeoutOrNull(60_000L) {
                withContext(Dispatchers.IO) {
                    if (tts.voice?.description()?.isLocalSpanish != true) throw LocalVoiceUnavailable()
                    tts.synthesizeToFile(passage, Bundle(), destination, utterance) == TextToSpeech.SUCCESS
                } && finished.await()
            }
            check(success == true)
        } catch (error: Exception) {
            // Includes cancellation, failed init and a missing callback. Retry with a fresh engine.
            close()
            throw error
        }
    }

    private fun Voice.description() = SpeechVoice(
        name, locale.language, locale.country, isNetworkConnectionRequired,
        TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED in features.orEmpty(),
    )

    override fun close() {
        val tts = engine ?: return
        engine = null
        runCatching { tts.stop() }
        runCatching { tts.shutdown() }
    }
}
