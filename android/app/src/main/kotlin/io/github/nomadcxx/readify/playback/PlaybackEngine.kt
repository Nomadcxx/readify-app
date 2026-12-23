package io.github.nomadcxx.readify.playback

import android.content.Context
import android.os.SystemClock
import androidx.annotation.MainThread
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.mp3.Mp3Extractor
import io.github.nomadcxx.readify.data.AudioCache
import io.github.nomadcxx.readify.data.DocumentStore
import io.github.nomadcxx.readify.data.ReadingPosition
import io.github.nomadcxx.readify.data.StoredDocument
import io.github.nomadcxx.readify.model.ActiveSyncPosition
import io.github.nomadcxx.readify.model.ProviderId
import io.github.nomadcxx.readify.model.SpeechChunk
import io.github.nomadcxx.readify.model.WordMark
import io.github.nomadcxx.readify.tts.ProviderException
import io.github.nomadcxx.readify.tts.SynthesisResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** More than this is not read in a paid voice before the user agrees. */
const val COST_WARNING_CHARS = 50_000

enum class Waiting { PROVIDER, NO_CONNECTION }

sealed interface PlaybackStatus {
    data object Idle : PlaybackStatus

    data class Buffering(val reason: Waiting) : PlaybackStatus

    data object Playing : PlaybackStatus

    data object Paused : PlaybackStatus

    data class Failed(val kind: ProviderException.Kind, val provider: ProviderId) : PlaybackStatus
}

data class PlaybackState(
    val documentId: String? = null,
    val title: String = "",
    val status: PlaybackStatus = PlaybackStatus.Idle,
    val position: ReadingPosition? = null,
    val sync: ActiveSyncPosition? = null,
    val speed: Float = 1f,
    val remainingChars: Int = 0,
    val totalChars: Int = 0,
    val passages: Int = 0,
    /** What providers have charged for since this document was opened. */
    val billedChars: Int = 0,
    /** Android would not let playback start from the background. The user must open Readify. */
    val startRefused: Boolean = false,
)

/**
 * The only owner of playback state. Screens, the notification and headset buttons all go through it.
 * Every function must be called on the main thread.
 */
@OptIn(UnstableApi::class)
@MainThread
class PlaybackEngine(
    context: Context,
    private val documents: DocumentStore,
    cache: AudioCache,
    private val startService: () -> Unit,
    private val isOnline: () -> Boolean,
    renderers: RenderersFactory = DefaultRenderersFactory(context),
) {
    /** Which passages the player may ask for. It would otherwise read far ahead, at the user's cost. */
    private data class Gate(val session: Int, val lastIndex: Int)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val loader = PassageLoader(cache, CoroutineScope(SupervisorJob() + Dispatchers.Default))
    private val gate = MutableStateFlow(Gate(session = 0, lastIndex = -1))
    private val saving = Mutex()

    private var document: StoredDocument? = null
    private var voice: VoiceContext? = null
    private var position: ReadingPosition? = null
    private var sync: ActiveSyncPosition? = null
    private var failure: PlaybackStatus.Failed? = null
    private var startRefused = false
    private var billedBefore = 0

    /** Only looking at a document must not change where it goes on from. */
    private var wasMoved = false

    /** False while [position] is somewhere the player has not been sent yet. */
    private var playerAtPosition = false
    private var starting: Job? = null
    private var ticking: Job? = null
    private var lastSaved = 0L

    private val mutableState = MutableStateFlow(PlaybackState())
    val state: StateFlow<PlaybackState> = mutableState.asStateFlow()

    private val player: ExoPlayer = ExoPlayer.Builder(context, renderers)
        .setMediaSourceFactory(
            ProgressiveMediaSource.Factory(
                { PassageDataSource(::resolve) },
                // Finds the exact place in MP3s whose bit rate varies, so words stay in step.
                DefaultExtractorsFactory().setMp3ExtractorFlags(Mp3Extractor.FLAG_ENABLE_INDEX_SEEKING),
            ).setLoadErrorHandlingPolicy(NoRetries),
        )
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
                .build(),
            /* handleAudioFocus = */ true,
        )
        .setHandleAudioBecomingNoisy(true)
        .setWakeMode(C.WAKE_MODE_NETWORK)
        .build()

    /** What the notification, lock screen and headset control. */
    val sessionPlayer: Player = SessionPlayer(this, player)

    init {
        player.addListener(PlayerListener())
        scope.launch { loader.billedChars.collect { publish() } }
    }

    /** Shows a document, paused. Nothing is requested before [play]. Reopening the current one changes nothing. */
    suspend fun open(documentId: String, at: ReadingPosition? = null) {
        if (document?.id == documentId) {
            at?.let(::seekTo)
            return
        }
        val opened = documents.load(documentId)?.takeIf { it.chunks.isNotEmpty() } ?: return
        stop()
        show(opened, at)
        publish()
    }

    private fun show(opened: StoredDocument, at: ReadingPosition? = null) {
        document = opened
        wasMoved = false
        moveTo(opened.resolve(at ?: opened.position ?: opened.startOf(0)))
        voice?.let { newSession(opened, it) }
    }

    fun play() {
        val document = document ?: return
        if (voice == null || document.chunks.isEmpty()) return
        startRefused = false
        wasMoved = true
        try {
            startService()
        } catch (_: IllegalStateException) {
            backgroundStartRefused()
            return
        }
        scope.launch { documents.dequeue(document.id) }
        // Puts it at the top of the list at once.
        savePosition()
        player.play()
        if (!playerAtPosition || player.playbackState == Player.STATE_IDLE) start()
        publish()
    }

    fun pause() {
        player.pause()
        publish()
    }

    /** Closes the document. */
    fun stop() {
        savePosition()
        starting?.cancel()
        player.stop()
        player.clearMediaItems()
        player.pause()
        voice?.let { loader.reset(emptyList(), it) }
        document = null
        position = null
        sync = null
        failure = null
        playerAtPosition = false
        billedBefore = loader.billedChars.value
        publish()
    }

    fun seekTo(position: ReadingPosition) {
        val document = document ?: return
        moveTo(document.resolve(position))
        wasMoved = true
        savePosition()
        if (player.playWhenReady) start()
        publish()
    }

    fun next() = move(1)

    fun previous() = move(-1)

    private fun move(by: Int) {
        val document = document ?: return
        val index = (position ?: return).chunkIndex + by
        if (index in document.chunks.indices) seekTo(document.startOf(index))
    }

    fun setSpeed(speed: Float) {
        player.setPlaybackSpeed(speed.coerceIn(0.5f, 4f))
        publish()
    }

    /** Starts the current passage again, because its audio has to be fetched in the new voice. */
    fun setVoice(voice: VoiceContext) {
        if (voice == this.voice) return
        this.voice = voice
        val document = document ?: return
        val index = position?.chunkIndex ?: return
        newSession(document, voice)
        moveTo(document.startOf(index))
        if (player.playWhenReady) start()
        publish()
    }

    /** Goes on from where a failure stopped. */
    fun retry() = play()

    /** Android refused to let the service come to the foreground. */
    fun backgroundStartRefused() {
        player.pause()
        savePosition()
        startRefused = true
        publish()
    }

    private fun newSession(document: StoredDocument, voice: VoiceContext) {
        starting?.cancel()
        val session = gate.value.session + 1
        gate.value = Gate(session, lastIndex = -1)
        loader.reset(document.chunks, voice)
        val metadata = MediaMetadata.Builder().setTitle(document.title.ifBlank { "Readify" }).build()
        player.setMediaItems(
            document.chunks.indices.map {
                MediaItem.Builder()
                    .setMediaId("$it")
                    .setUri(PassageDataSource.uri(session, it))
                    .setMediaMetadata(metadata)
                    .build()
            },
            position?.chunkIndex ?: 0,
            0,
        )
    }

    private fun moveTo(target: ReadingPosition) {
        position = target
        playerAtPosition = false
        failure = null
        val chunk = document!!.chunks[target.chunkIndex]
        val loaded = loader.loaded(target.chunkIndex)
        sync = syncPosition(chunk, loaded?.marks.orEmpty(), startTime(chunk, loaded?.marks.orEmpty(), target), 0)
    }

    /** Sends the player to [position], which needs the passage's word timings first. */
    private fun start() {
        val document = document ?: return
        val target = position ?: return
        val index = target.chunkIndex
        val session = gate.value.session
        wasMoved = true
        failure = null
        starting?.cancel()
        // Holds the audio back until the starting word is known, while the player shows as buffering.
        gate.value = Gate(session, lastIndex = -1)
        player.seekTo(index, 0)
        player.prepare()
        loader.moveTo(index)
        starting = scope.launch {
            val result = try {
                loader.load(index)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(index, e)
                return@launch
            }
            player.seekTo(index, startTime(document.chunks[index], result.marks, target))
            playerAtPosition = true
            gate.value = Gate(session, index + PREFETCH_PASSAGES)
            loader.prefetchAfter(index)
            // Audio may start earlier than asked, at the passage's start, so say where it really is.
            sync = null
            followPlayer()
            publish()
        }
    }

    private fun startTime(chunk: SpeechChunk, marks: List<WordMark>, target: ReadingPosition): Long {
        val char = target.charInBlock - chunk.blockCharOffset
        return if (char <= 0) 0 else marks.lastOrNull { it.start <= char }?.startTimeMs ?: 0
    }

    /** Called on the player's loading threads. */
    private suspend fun resolve(session: Int, index: Int): SynthesisResult {
        val open = gate.first { it.session != session || index <= it.lastIndex }
        if (open.session != session) throw CancellationException("Another voice or document")
        return loader.load(index)
    }

    private fun fail(index: Int, cause: Throwable?) {
        val document = document ?: return
        val provider = voice?.provider?.id ?: return
        player.pause()
        player.stop()
        // Keeps the word when the passage already being read is the one that failed.
        moveTo(position?.takeIf { it.chunkIndex == index } ?: document.startOf(index))
        val kind = (cause as? ProviderException)?.kind ?: ProviderException.Kind.BAD_RESPONSE
        failure = PlaybackStatus.Failed(kind, provider)
        savePosition()
        publish()
    }

    private fun finish() {
        val done = document ?: return
        moveTo(done.startOf(0))
        wasMoved = false
        scope.launch { saving.withLock { documents.finish(done.id) } }
        // The player still wants to play in between, so the service stays in the foreground.
        starting?.cancel()
        starting = scope.launch {
            val next = documents.next(done.id)?.takeIf { it.chunks.isNotEmpty() }
            if (next == null || !player.playWhenReady) player.pause() else goOnTo(next)
            publish()
        }
        publish()
    }

    /** Leaves the document for the next in the queue, if there is one. */
    suspend fun skipToNext(): Boolean {
        val left = document ?: return false
        val next = documents.next(left.id)?.takeIf { it.chunks.isNotEmpty() } ?: return false
        if (document !== left || !player.playWhenReady) return false
        savePosition()
        goOnTo(next)
        publish()
        return true
    }

    private fun goOnTo(next: StoredDocument) {
        starting?.cancel()
        billedBefore = loader.billedChars.value
        show(next)
        // The user has to agree to spending this much, which needs the screen.
        if (needsConnection() && remainingChars() > COST_WARNING_CHARS) return player.pause()
        scope.launch { documents.dequeue(next.id) }
        start()
    }

    private fun followPlayer() {
        val document = document ?: return
        if (!playerAtPosition || player.currentTimeline.isEmpty) return
        val index = player.currentMediaItemIndex
        val chunk = document.chunks.getOrNull(index) ?: return
        val marks = loader.loaded(index)?.marks.orEmpty()
        val duration = player.duration.takeIf { it != C.TIME_UNSET } ?: 0
        val now = syncPosition(chunk, marks, player.currentPosition, duration)
        val before = sync
        val sameWord = before != null && before.chunkIndex == now.chunkIndex &&
            before.wordStartInBlock == now.wordStartInBlock && before.wordEndInBlock == now.wordEndInBlock
        if (sameWord && now.currentTimeMs - before.currentTimeMs in 0 until SAME_WORD_UPDATE_MS) return
        sync = now
        position = ReadingPosition(index, chunk.blockId, now.wordStartInBlock)
    }

    private fun savePosition() {
        followPlayer()
        if (!wasMoved) return
        val id = document?.id ?: return
        val position = position ?: return
        lastSaved = SystemClock.elapsedRealtime()
        // One at a time, so an older position can never overwrite a newer one.
        scope.launch { saving.withLock { documents.savePosition(id, position) } }
    }

    private fun publish() {
        val document = document
        mutableState.value = PlaybackState(
            documentId = document?.id,
            title = document?.title.orEmpty(),
            status = when {
                document == null -> PlaybackStatus.Idle
                failure != null -> failure!!
                !player.playWhenReady ||
                    player.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE -> PlaybackStatus.Paused
                player.playbackState == Player.STATE_READY && playerAtPosition -> PlaybackStatus.Playing
                else -> PlaybackStatus.Buffering(if (needsConnection() && !isOnline()) Waiting.NO_CONNECTION else Waiting.PROVIDER)
            },
            position = position,
            sync = sync,
            speed = player.playbackParameters.speed,
            remainingChars = remainingChars(),
            totalChars = document?.chunks.orEmpty().sumOf { it.text.length },
            passages = document?.chunks.orEmpty().size,
            billedChars = loader.billedChars.value - billedBefore,
            startRefused = startRefused,
        )
    }

    private fun needsConnection() = voice?.provider?.id != ProviderId.DEVICE

    private fun remainingChars(): Int {
        val document = document ?: return 0
        val position = position ?: return 0
        val done = position.charInBlock - document.chunks[position.chunkIndex].blockCharOffset
        return (position.chunkIndex..document.chunks.lastIndex).sumOf { document.chunks[it].text.length } - done
    }

    /** Runs while the user wants sound, including while waiting for it. */
    private fun keepTicking() {
        if (!player.playWhenReady) {
            ticking?.cancel()
            return
        }
        if (ticking?.isActive == true) return
        lastSaved = SystemClock.elapsedRealtime()
        ticking = scope.launch {
            while (isActive) {
                delay(TICK_MS)
                followPlayer()
                if (player.isPlaying && SystemClock.elapsedRealtime() - lastSaved >= SAVE_EVERY_MS) savePosition()
                publish()
            }
        }
    }

    private inner class PlayerListener : Player.Listener {
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (!playWhenReady) savePosition()
            keepTicking()
        }

        override fun onPlaybackSuppressionReasonChanged(reason: Int) {
            if (reason != Player.PLAYBACK_SUPPRESSION_REASON_NONE) savePosition()
        }

        override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
            if (reason != Player.DISCONTINUITY_REASON_AUTO_TRANSITION || !playerAtPosition) return
            val index = new.mediaItemIndex
            loader.moveTo(index)
            gate.value = gate.value.copy(lastIndex = index + PREFETCH_PASSAGES)
            loader.prefetchAfter(index)
            savePosition()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_ENDED && playerAtPosition) finish()
        }

        override fun onPlayerError(error: PlaybackException) {
            val cause = generateSequence<Throwable>(error) { it.cause }
            val passage = cause.filterIsInstance<PassageException>().firstOrNull()
            if (passage != null) return fail(passage.index, passage.cause)
            // Unplayable audio. The player may still be on the passage before it.
            val period = (error as? ExoPlaybackException)?.mediaPeriodId?.periodUid
            val index = period?.let { player.currentTimeline.getIndexOfPeriod(it) }?.takeIf { it >= 0 }
            fail(index ?: player.currentMediaItemIndex, error)
        }

        override fun onEvents(player: Player, events: Player.Events) = publish()
    }

    /** Providers already retry once. A second layer of retries would be paid for. */
    private object NoRetries : DefaultLoadErrorHandlingPolicy() {
        override fun getRetryDelayMsFor(info: LoadErrorHandlingPolicy.LoadErrorInfo) = C.TIME_UNSET

        override fun getMinimumLoadableRetryCount(dataType: Int) = 0
    }

    private companion object {
        const val TICK_MS = 50L
        const val SAME_WORD_UPDATE_MS = 250L
        const val SAVE_EVERY_MS = 5_000L
    }
}

private fun StoredDocument.startOf(index: Int) =
    chunks[index].let { ReadingPosition(index, it.blockId, it.blockCharOffset) }

/** Block and character decide, since passages can be cut differently after an update. */
private fun StoredDocument.resolve(position: ReadingPosition): ReadingPosition {
    val inBlock = chunks.indices.filter { chunks[it].blockId == position.blockId }
    val index = inBlock.lastOrNull { chunks[it].blockCharOffset <= position.charInBlock }
        ?: inBlock.firstOrNull()
        ?: return startOf(position.chunkIndex.coerceIn(chunks.indices))
    val chunk = chunks[index]
    val char = position.charInBlock.coerceIn(chunk.blockCharOffset, chunk.blockCharOffset + chunk.text.length)
    return ReadingPosition(index, chunk.blockId, char)
}
