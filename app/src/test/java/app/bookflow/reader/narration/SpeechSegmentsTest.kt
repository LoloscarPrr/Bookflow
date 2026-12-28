package app.bookflow.reader.narration

import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SpeechSegmentsTest {
    @get:Rule val temp = TemporaryFolder()
    private val chile = SpeechVoice("chile", "es", "CL", false, false)
    private val argentina = chile.copy(name = "argentina", country = "AR")

    @Test fun honorsLocalPreferenceThenRegion() {
        val voices = listOf(argentina, chile)
        assertEquals(argentina, preferredVoice(voices, "argentina", "CL"))
        assertEquals(chile, preferredVoice(voices, null, "CL"))
        assertEquals(argentina, preferredVoice(voices.reversed(), null, "MX"))
    }

    @Test fun neverSelectsNetworkPendingOrForeignVoice() {
        val unavailable = listOf(
            chile.copy(requiresNetwork = true),
            chile.copy(name = "download", needsData = true),
            chile.copy(name = "english", language = "en"),
        )
        assertNull(preferredVoice(unavailable, "chile", "CL"))
        assertEquals(argentina, preferredVoice(unavailable + argentina, "chile", "CL"))
    }

    @Test fun keepsOnlyThisSessionsAudioAndPreservesAccents() = runBlocking {
        val segments = SpeechSegments(temp.root)
        val old = temp.newFile("segment-old.wav")
        val unrelated = temp.newFile("notes.txt")
        val text = "¿Mañana? ¡Sí, corazón!"
        val first = segments.render(text) { received, file ->
            assertEquals(text, received)
            file.writeBytes(ByteArray(128))
        }
        val second = segments.render(text) { _, file -> file.writeBytes(ByteArray(64)) }
        assertFalse(old.exists())
        assertTrue(unrelated.exists())
        assertTrue(first != second && first.exists() && second.exists())
    }

    @Test fun headerWithoutAudioNeverReachesPlayer() = runBlocking {
        val result = runCatching {
            SpeechSegments(temp.root).render("Voz") { _, file -> file.writeBytes(ByteArray(44)) }
        }
        assertTrue(result.isFailure)
        assertTrue(temp.root.listFiles().orEmpty().isEmpty())
    }

    @Test fun cancelledSynthesisDiscardsPartialFile() = runBlocking {
        val started = CompletableDeferred<File>()
        val job = launch {
            SpeechSegments(temp.root).render("Voz") { _, file ->
                file.writeBytes(ByteArray(64))
                started.complete(file)
                awaitCancellation()
            }
        }
        val partial = started.await()
        job.cancelAndJoin()
        assertFalse(partial.exists())
    }

    @Test fun unknownLengthDoesNotEraseCheckpoint() {
        assertEquals(1250, boundedNarrationOffset(1250, 0))
        assertEquals(900, boundedNarrationOffset(1250, 900))
        assertEquals(0, boundedNarrationOffset(-1, 0))
    }

    @Test fun browsingCannotReplaceRunningSession() {
        val holder = NarrationPlaybackStateHolder
        val saved = holder.state.value
        try {
            for (phase in listOf(NarrationPlaybackPhase.PREPARING, NarrationPlaybackPhase.PLAYING,
                NarrationPlaybackPhase.PAUSED)) {
                val running = NarrationPlaybackState("a", 42, 100, phase)
                holder.update(running)
                holder.restoreIfInactive("b", 75, 120, "otro")
                assertEquals(running, holder.state.value)
            }
        } finally {
            holder.update(saved)
        }
    }
}
