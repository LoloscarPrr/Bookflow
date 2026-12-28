package app.bookflow.reader.narration

import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class SpeechVoice(
    val name: String,
    val language: String,
    val country: String,
    val requiresNetwork: Boolean,
    val needsData: Boolean,
) {
    val isLocalSpanish: Boolean
        get() = language == "es" && !requiresNetwork && !needsData
}

internal fun preferredVoice(
    voices: List<SpeechVoice>,
    currentName: String?,
    country: String,
): SpeechVoice? = voices.filter { it.isLocalSpanish }.minWithOrNull(
    compareByDescending<SpeechVoice> { it.name == currentName }
        .thenByDescending { it.country == country }
        .thenBy { it.name },
)

/** The caller owns returned files. A failed or cancelled render never transfers ownership. */
internal class SpeechSegments(private val directory: File) {
    private var initialized = false

    suspend fun render(passage: String, synthesize: suspend (String, File) -> Unit): File {
        val destination = File(directory, "segment-${UUID.randomUUID()}.wav")
        var delivered = false
        try {
            withContext(Dispatchers.IO) {
                check(directory.isDirectory || directory.mkdirs())
                if (!initialized) {
                    directory.listFiles()?.filter {
                        it.isFile && it.name.startsWith("segment-") && it.extension == "wav"
                    }?.forEach { it.delete() }
                    initialized = true
                }
            }
            synthesize(passage, destination)
            // A WAV header alone has no audio frames.
            check(destination.length() > 44L)
            delivered = true
            return destination
        } finally {
            if (!delivered) destination.delete()
        }
    }
}
