package app.bookflow.reader.narration

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.media.audiofx.LoudnessEnhancer
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import app.bookflow.reader.core.data.BookSessionStore
import app.bookflow.reader.core.data.DocumentTextLoader
import app.bookflow.reader.core.diagnostics.CrashReporter
import app.bookflow.reader.core.diagnostics.DiagnosticArea
import app.bookflow.reader.core.domain.BookDocument
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@UnstableApi
class NarrationPlaybackService : MediaSessionService() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var player: ExoPlayer
    private lateinit var mediaSession: MediaSession
    private lateinit var synthesizer: AndroidSpeechSynthesizer
    private lateinit var segments: SpeechSegments
    private val filesByMediaId = mutableMapOf<String, File>()
    private var checkpoint = 0
    private var ticksSinceSave = 0
    private lateinit var loader: DocumentTextLoader
    private lateinit var store: BookSessionStore
    private var loadJob: Job? = null
    private var queueJob: Job? = null
    private var progressJob: Job? = null
    private var generationToken = 0L
    private var currentBook: BookDocument? = null
    private var currentText: String? = null
    private var activeChunk: NarrationChunk? = null
    private var nextChunkOffset = 0
    private var enhancer: LoudnessEnhancer? = null
    private var autoContinue = false
    private val chunksByMediaId = mutableMapOf<String, NarrationChunk>()

    override fun onCreate() {
        super.onCreate()
        CrashReporter.initialize(applicationContext)
        synthesizer = AndroidSpeechSynthesizer(applicationContext)
        segments = SpeechSegments(File(cacheDir, "levtor-speech"))
        loader = DocumentTextLoader(applicationContext)
        store = BookSessionStore(applicationContext)
        player = ExoPlayer.Builder(this).build().apply {
            setAudioAttributes(
                AudioAttributes.Builder()
                    .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
                    .setUsage(C.USAGE_MEDIA)
                    .build(),
                true,
            )
            setHandleAudioBecomingNoisy(true)
            setWakeMode(C.WAKE_MODE_LOCAL)
            addListener(playbackListener)
        }
        mediaSession = MediaSession.Builder(this, player).build()
        applyAudioSettings()
        progressJob = serviceScope.launch {
            while (isActive) {
                delay(PROGRESS_UPDATE_MS)
                if (player.isPlaying) {
                    publishLiveProgress()
                    if (++ticksSinceSave >= 6) persistOffset(currentPlaybackOffset())
                }
            }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession = mediaSession

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PLAY -> playBook(intent)
            ACTION_STOP -> stopNarration()
            ACTION_REWIND -> rewind(intent)
            ACTION_SETTINGS -> applyAudioSettings()
        }
        return super.onStartCommand(intent, flags, startId)
    }

    private fun applyAudioSettings() {
        val prefs = getSharedPreferences("bookflow_audio_settings", MODE_PRIVATE)
        val speed = prefs.getFloat("speed", 0.9f).coerceIn(0.6f, 1.5f)
        val volume = prefs.getInt("volume", 50).coerceIn(0, 100)
        player.setPlaybackSpeed(speed)
        player.volume = (volume / 50f).coerceIn(0f, 1f)
        runCatching {
            if (enhancer == null && player.audioSessionId != C.AUDIO_SESSION_ID_UNSET) {
                enhancer = LoudnessEnhancer(player.audioSessionId)
            }
            enhancer?.apply {
                setTargetGain(if (volume > 50) ((volume - 50) * 60).coerceAtMost(3000) else 0)
                enabled = volume > 50
            }
        }.onFailure { CrashReporter.recordNonFatal(DiagnosticArea.PLAYBACK, it) }
    }

    private fun playBook(intent: Intent) {
        val uri = intent.getStringExtra(EXTRA_URI)?.takeIf { it.isNotBlank() } ?: return
        val book = BookDocument(
            uri,
            intent.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { "Libro" },
            intent.getStringExtra(EXTRA_MIME).orEmpty(),
        )
        val requested = intent.getIntExtra(EXTRA_OFFSET, store.loadNarrationOffset(uri))
        if (currentBook?.uriString == uri && player.mediaItemCount > 0 && !intent.getBooleanExtra(EXTRA_FORCE_SEEK, false)) {
            autoContinue = true
            player.play()
            ensureQueue()
            return
        }

        if (currentBook != null) persistOffset(currentPlaybackOffset())
        resetSession()
        autoContinue = true
        currentBook = book
        nextChunkOffset = requested.coerceAtLeast(0)
        persistOffset(nextChunkOffset)
        store.saveLastBook(book)
        updateState(
            NarrationPlaybackPhase.PREPARING,
            nextChunkOffset,
            0,
            if (nextChunkOffset == 0) "Preparando la voz de Android…" else "Recuperando tu narración…",
        )

        val token = generationToken
        loadJob = serviceScope.launch {
            try {
                val text = withContext(Dispatchers.Default) { cleanNarratableText(loader.load(book)) }
                check(text.isNotBlank())
                if (token != generationToken || !autoContinue) return@launch
                currentText = text
                nextChunkOffset = requested.coerceIn(0, text.length).let {
                    if (it >= text.length) 0 else it
                }
                if (requested >= text.length) persistOffset(0)
                loadJob = null
                ensureQueue()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (token == generationToken) failNarration(error, DiagnosticArea.TEXT_IMPORT)
            }
        }
    }

    private fun ensureQueue() {
        val text = currentText ?: return
        if (!autoContinue || queueJob?.isActive == true || nextChunkOffset >= text.length) return
        val token = generationToken
        queueJob = serviceScope.launch(start = CoroutineStart.LAZY) {
            try {
                while (
                    autoContinue && token == generationToken && nextChunkOffset < text.length &&
                    preparedAheadCount() < PREFETCH_AHEAD_COUNT
                ) {
                    val chunk = nextNarrationChunk(text, nextChunkOffset)
                    if (chunk.text.isBlank()) break
                    if (player.mediaItemCount == 0) {
                        updateState(
                            NarrationPlaybackPhase.PREPARING,
                            chunk.start,
                            text.length,
                            "Preparando la voz de Android…",
                        )
                    }
                    val segment = segments.render(chunk.text, synthesizer::synthesize)
                    if (!autoContinue || token != generationToken) {
                        segment.delete()
                        return@launch
                    }

                    val mediaId = "narration-${token}-${chunk.start}-${chunk.end}"
                    filesByMediaId[mediaId] = segment
                    chunksByMediaId[mediaId] = chunk
                    nextChunkOffset = chunk.end
                    addPreparedItem(
                        MediaItem.Builder()
                            .setMediaId(mediaId)
                            .setUri(Uri.fromFile(segment))
                            .setMediaMetadata(
                                MediaMetadata.Builder()
                                    .setTitle(displayTitle(currentBook?.title.orEmpty()))
                                    .setArtist("Levtor · Voz de Android")
                                    .build(),
                            )
                            .build(),
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (token != generationToken) return@launch
                if (player.mediaItemCount == 0 || player.playbackState == Player.STATE_ENDED) {
                    failNarration(error)
                } else {
                    CrashReporter.recordNonFatal(DiagnosticArea.NARRATION, error)
                    // Keep playing buffered audio. The next transition will retry prefetch.
                }
            } finally {
                if (token == generationToken) queueJob = null
            }
        }
        queueJob?.start()
    }

    private fun addPreparedItem(item: MediaItem) {
        val wasEmpty = player.mediaItemCount == 0
        val hadEnded = player.playbackState == Player.STATE_ENDED
        val resume = player.playWhenReady
        player.addMediaItem(item)
        when {
            wasEmpty -> {
                player.prepare()
                if (autoContinue) player.play()
            }
            hadEnded -> {
                if (player.hasNextMediaItem()) player.seekToNextMediaItem()
                player.prepare()
                if (autoContinue && resume) player.play()
            }
        }
    }

    private fun preparedAheadCount(): Int {
        if (player.mediaItemCount == 0) return 0
        val current = player.currentMediaItemIndex.coerceAtLeast(0)
        return (player.mediaItemCount - current - 1).coerceAtLeast(0)
    }

    private fun stopNarration() {
        if (currentBook == null) return
        val offset = currentPlaybackOffset()
        persistOffset(offset)
        updateState(
            NarrationPlaybackPhase.PAUSED,
            offset,
            currentText?.length ?: 0,
            if (currentText == null) "Narración detenida." else "Narración detenida en ${progress(offset)}%.",
        )
        resetSession()
        stopSelf()
    }

    private fun rewind(intent: Intent) {
        val uri = intent.getStringExtra(EXTRA_URI) ?: return
        val active = currentBook?.uriString == uri
        val state = NarrationPlaybackStateHolder.state.value
        val total = if (active) currentText?.length ?: 0 else state.takeIf { it.bookUri == uri }?.totalChars ?: 0
        val offset = rewindNarrationOffset(if (active) currentPlaybackOffset() else store.loadNarrationOffset(uri))
        if (active) resetSession()
        store.saveNarrationOffset(uri, offset)
        if (currentBook == null) {
            NarrationPlaybackStateHolder.update(
                NarrationPlaybackState(uri, offset, total, NarrationPlaybackPhase.PAUSED, "Retrocediste un tramo."),
            )
            stopSelf()
        }
    }

    private fun currentPlaybackOffset(): Int {
        val chunk = activeChunk ?: return checkpoint
        if (player.playbackState == Player.STATE_ENDED) return chunk.end
        val duration = player.duration
        if (duration <= 0L) return checkpoint.coerceIn(chunk.start, chunk.end)
        return narrationOffsetForPlayback(chunk.start, chunk.end, player.currentPosition, duration)
    }

    private fun publishLiveProgress() {
        val text = currentText ?: return
        updateState(
            NarrationPlaybackPhase.PLAYING,
            currentPlaybackOffset(),
            text.length,
            if (preparedAheadCount() > 0) {
                "Reproduciendo sin pausas · audio preparado por adelantado"
            } else {
                "Reproduciendo · preparando el próximo tramo"
            },
        )
    }

    private fun finishBook(total: Int) {
        persistOffset(total)
        updateState(NarrationPlaybackPhase.COMPLETED, total, total, "Llegaste al final del libro.")
        resetSession()
        stopSelf()
    }

    private fun resetSession() {
        generationToken += 1
        autoContinue = false
        loadJob?.cancel()
        queueJob?.cancel()
        loadJob = null
        queueJob = null
        activeChunk = null
        currentText = null
        currentBook = null
        player.stop()
        player.clearMediaItems()
        chunksByMediaId.clear()
        filesByMediaId.values.forEach { it.delete() }
        filesByMediaId.clear()
        synthesizer.close()
    }

    private fun persistOffset(offset: Int) {
        val book = currentBook ?: return
        checkpoint = boundedNarrationOffset(offset, currentText?.length ?: 0)
        ticksSinceSave = 0
        store.saveNarrationOffset(book.uriString, checkpoint)
    }

    private fun failNarration(error: Exception, area: DiagnosticArea = DiagnosticArea.NARRATION) {
        val offset = currentPlaybackOffset()
        persistOffset(offset)
        CrashReporter.recordNonFatal(area, error)
        val message = when {
            error is LocalVoiceUnavailable ->
                "Instala una voz en español sin conexión en los ajustes de texto a voz de Android y vuelve a intentarlo."
            area == DiagnosticArea.TEXT_IMPORT -> "No pude leer el documento. Vuelve a abrirlo."
            area == DiagnosticArea.PLAYBACK -> "No pude reproducir este tramo. Inténtalo otra vez."
            else -> "La voz de Android no respondió. Vuelve a intentarlo."
        }
        updateState(NarrationPlaybackPhase.ERROR, offset, currentText?.length ?: 0, message)
        resetSession()
        stopSelf()
    }

    private fun updateState(phase: NarrationPlaybackPhase, offset: Int, total: Int, status: String) {
        NarrationPlaybackStateHolder.update(
            NarrationPlaybackState(
                currentBook?.uriString,
                boundedNarrationOffset(offset, total),
                total.coerceAtLeast(0),
                phase,
                status,
            ),
        )
    }

    private fun progress(offset: Int) = narrationProgressPercent(offset, currentText?.length ?: 0)

    private val playbackListener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (!autoContinue) return
            val next = mediaItem?.mediaId?.let(chunksByMediaId::get) ?: return
            activeChunk = next
            persistOffset(next.start)
            // Retire played audio only after Media3 has switched to the new file.
            val index = player.currentMediaItemIndex
            if (index > 0) {
                val retired = (0 until index).map { player.getMediaItemAt(it).mediaId }
                player.removeMediaItems(0, index)
                retired.forEach {
                    chunksByMediaId.remove(it)
                    filesByMediaId.remove(it)?.delete()
                }
            }
            if (player.isPlaying) publishLiveProgress()
            ensureQueue()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            val text = currentText ?: return
            if (isPlaying) {
                publishLiveProgress()
                ensureQueue()
            } else if (
                NarrationPlaybackStateHolder.state.value.phase == NarrationPlaybackPhase.PLAYING &&
                player.playbackState != Player.STATE_ENDED
            ) {
                val offset = currentPlaybackOffset()
                persistOffset(offset)
                updateState(
                    NarrationPlaybackPhase.PAUSED,
                    offset,
                    text.length,
                    "Pausado en ${progress(offset)}%.",
                )
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) applyAudioSettings()
            if (playbackState != Player.STATE_ENDED) return
            val text = currentText ?: return
            val completed = activeChunk?.end ?: currentPlaybackOffset()
            persistOffset(completed)
            if (completed >= text.length) {
                finishBook(text.length)
            } else if (autoContinue) {
                updateState(
                    NarrationPlaybackPhase.PREPARING,
                    completed,
                    text.length,
                    "Terminando de preparar el próximo tramo…",
                )
                ensureQueue()
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            if (autoContinue) failNarration(error, DiagnosticArea.PLAYBACK)
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!player.playWhenReady || player.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        if (currentBook != null) {
            val offset = currentPlaybackOffset()
            persistOffset(offset)
            updateState(NarrationPlaybackPhase.PAUSED, offset, currentText?.length ?: 0, "Narración en pausa.")
        }
        player.removeListener(playbackListener)
        resetSession()
        progressJob?.cancel()
        serviceScope.cancel()
        mediaSession.release()
        player.release()
        enhancer?.release()
        super.onDestroy()
    }

    private fun displayTitle(title: String) = title.substringBeforeLast('.')
        .replace('_', ' ').replace(Regex("\\s+"), " ").trim().ifBlank { "Libro" }

    companion object {
        private const val PREFETCH_AHEAD_COUNT = 3
        private const val PROGRESS_UPDATE_MS = 750L
        private const val ACTION_PLAY = "app.bookflow.reader.action.PLAY_BOOK"
        private const val ACTION_STOP = "app.bookflow.reader.action.STOP_NARRATION"
        private const val ACTION_REWIND = "app.bookflow.reader.action.REWIND_NARRATION"
        private const val ACTION_SETTINGS = "app.bookflow.reader.action.AUDIO_SETTINGS"
        private const val EXTRA_URI = "book_uri"
        private const val EXTRA_TITLE = "book_title"
        private const val EXTRA_MIME = "book_mime"
        private const val EXTRA_OFFSET = "book_offset"
        private const val EXTRA_FORCE_SEEK = "force_seek"

        fun play(context: Context, book: BookDocument, offset: Int, forceSeek: Boolean = false) {
            context.startService(
                Intent(context, NarrationPlaybackService::class.java)
                    .setAction(ACTION_PLAY)
                    .putExtra(EXTRA_URI, book.uriString)
                    .putExtra(EXTRA_TITLE, book.title)
                    .putExtra(EXTRA_MIME, book.mimeType)
                    .putExtra(EXTRA_OFFSET, offset.coerceAtLeast(0))
                    .putExtra(EXTRA_FORCE_SEEK, forceSeek),
            )
        }

        fun updateAudioSettings(context: Context, speed: Float, volume: Int) {
            context.getSharedPreferences("bookflow_audio_settings", Context.MODE_PRIVATE).edit()
                .putFloat("speed", speed.coerceIn(0.6f, 1.5f))
                .putInt("volume", volume.coerceIn(0, 100))
                .apply()
            context.startService(Intent(context, NarrationPlaybackService::class.java).setAction(ACTION_SETTINGS))
        }

        fun stop(context: Context) {
            context.startService(Intent(context, NarrationPlaybackService::class.java).setAction(ACTION_STOP))
        }

        fun rewind(context: Context, book: BookDocument) {
            context.startService(
                Intent(context, NarrationPlaybackService::class.java)
                    .setAction(ACTION_REWIND)
                    .putExtra(EXTRA_URI, book.uriString),
            )
        }
    }
}
