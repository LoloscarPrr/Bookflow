package app.bookflow.reader.test

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.speech.tts.TextToSpeech
import android.os.SystemClock
import android.provider.Settings
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import app.bookflow.reader.MainActivity
import app.bookflow.reader.core.data.BookSessionStore
import app.bookflow.reader.core.domain.BookDocument
import app.bookflow.reader.narration.NarrationPlaybackPhase
import app.bookflow.reader.narration.NarrationPlaybackService
import app.bookflow.reader.narration.NarrationPlaybackState
import app.bookflow.reader.narration.NarrationPlaybackStateHolder
import app.bookflow.reader.narration.nextNarrationChunk
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NarrationPlaybackTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val store = BookSessionStore(context)

    private fun awaitState(book: BookDocument, phase: NarrationPlaybackPhase, minOffset: Int = 0): NarrationPlaybackState {
        val deadline = SystemClock.elapsedRealtime() + 30_000
        while (SystemClock.elapsedRealtime() < deadline) {
            val state = NarrationPlaybackStateHolder.state.value
            if (state.bookUri == book.uriString) {
                check(state.phase != NarrationPlaybackPhase.ERROR) { state.status }
                if (state.phase == phase && state.offset >= minOffset) return state
            }
            SystemClock.sleep(50)
        }
        error("Expected $phase, got ${NarrationPlaybackStateHolder.state.value.phase}")
    }

    @Test fun systemTtsWavThroughMediaSession() {
        // Never change the configured voice on a developer's own phone.
        assertEquals(instrumentation.context.packageName,
            Settings.Secure.getString(context.contentResolver, "tts_default_synth"))
        val engine = Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE)
            .setPackage(instrumentation.context.packageName)
        val services = context.packageManager.queryIntentServices(engine, PackageManager.MATCH_DEFAULT_ONLY)
        assertEquals("Test engine must be discoverable before playback", 1, services.size)
        val text = "¡Qué día más frío! Vamos a leer. ".repeat(250).trim()
        fun fixture(name: String): BookDocument {
            val file = File(context.cacheDir, name).apply { writeText(text) }
            return BookDocument(Uri.fromFile(file).toString(), file.name, "text/plain")
        }
        val a = fixture("a.txt")
        val b = fixture("b.txt")
        val start = 245
        store.saveNarrationOffset(a.uriString, start)
        ActivityScenario.launch(MainActivity::class.java).use {
            val token = SessionToken(context, ComponentName(context, NarrationPlaybackService::class.java))
            val future = MediaController.Builder(context, token).buildAsync()
            val controller = future.get(15, TimeUnit.SECONDS)
            try {
                NarrationPlaybackService.play(context, a, store.loadNarrationOffset(a.uriString))
                awaitState(a, NarrationPlaybackPhase.PLAYING, start + 1)
                instrumentation.runOnMainSync { controller.pause() }
                val paused = awaitState(a, NarrationPlaybackPhase.PAUSED, start + 1)
                assertEquals(paused.offset, store.loadNarrationOffset(a.uriString))
                instrumentation.runOnMainSync { controller.play() }
                val boundary = nextNarrationChunk(text, start).end
                awaitState(a, NarrationPlaybackPhase.PLAYING, boundary + 1)
                val directory = File(context.cacheDir, "levtor-speech")
                assertTrue(directory.listFiles().orEmpty().size in 1..4)
                NarrationPlaybackService.play(context, b, 120)
                awaitState(b, NarrationPlaybackPhase.PLAYING, 121)
                assertTrue(store.loadNarrationOffset(a.uriString) >= boundary)
                NarrationPlaybackService.play(context, b, 3000, forceSeek = true)
                awaitState(b, NarrationPlaybackPhase.PLAYING, 3001)
                NarrationPlaybackService.stop(context)
                val stopped = awaitState(b, NarrationPlaybackPhase.PAUSED, 3001)
                instrumentation.waitForIdleSync()
                assertEquals(stopped.offset, BookSessionStore(context).loadNarrationOffset(b.uriString))
                assertTrue(directory.listFiles().orEmpty().isEmpty())
                NarrationPlaybackService.rewind(context, b)
                val deadline = SystemClock.elapsedRealtime() + 5000
                while (store.loadNarrationOffset(b.uriString) == stopped.offset &&
                    SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(50)
                assertEquals(stopped.offset - 1150, store.loadNarrationOffset(b.uriString))
                NarrationPlaybackService.play(context, b, text.length - 100)
                awaitState(b, NarrationPlaybackPhase.COMPLETED)
                assertEquals(text.length, store.loadNarrationOffset(b.uriString))
            } finally {
                instrumentation.runOnMainSync { MediaController.releaseFuture(future) }
            }
        }
    }
}
