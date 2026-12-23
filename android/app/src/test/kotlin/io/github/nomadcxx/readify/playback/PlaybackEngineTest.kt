package io.github.nomadcxx.readify.playback

import android.content.Intent
import android.media.AudioManager
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.test.utils.FakeRenderer
import io.github.nomadcxx.readify.data.AudioCache
import io.github.nomadcxx.readify.data.CacheKey
import io.github.nomadcxx.readify.data.DocumentStore
import io.github.nomadcxx.readify.data.LibraryItem
import io.github.nomadcxx.readify.data.ReadingPosition
import io.github.nomadcxx.readify.data.StoredDocument
import io.github.nomadcxx.readify.model.ProviderId
import io.github.nomadcxx.readify.model.SpeechChunk
import io.github.nomadcxx.readify.model.WordMark
import io.github.nomadcxx.readify.tts.ProviderException
import io.github.nomadcxx.readify.tts.SynthesisRequest
import io.github.nomadcxx.readify.tts.SynthesisResult
import io.github.nomadcxx.readify.tts.TtsProvider
import io.github.nomadcxx.readify.tts.VoiceInfo
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** Uses the real player with real WAV audio; only the loudspeaker is replaced. */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
class PlaybackEngineTest {
    private class MemoryDocuments(document: StoredDocument) : DocumentStore {
        val documents = mutableMapOf(document.id to document)
        val saved = mutableListOf<ReadingPosition>()

        override suspend fun save(document: StoredDocument) {
            documents[document.id] = document
        }

        override suspend fun load(id: String) = documents[id]

        override suspend fun latest() = documents.values.lastOrNull()

        override suspend fun findByUrl(url: String) = documents.values.find { it.url == url }

        override suspend fun savePosition(id: String, position: ReadingPosition) {
            saved += position
            documents[id] = documents.getValue(id).copy(position = position)
        }

        val queue = mutableListOf<String>()
        val finished = mutableListOf<String>()

        override fun library() = emptyFlow<List<LibraryItem>>()

        override suspend fun finish(id: String) {
            finished += id
            documents[id] = documents.getValue(id).copy(position = null)
        }

        override suspend fun enqueue(id: String, first: Boolean) {
            queue += id
        }

        override suspend fun dequeue(id: String) {
            queue -= id
        }

        override suspend fun next(current: String) = queue.firstOrNull { it != current }?.let { documents[it] }

        override suspend fun remove(id: String) = Unit

        override suspend fun restore(id: String) = Unit

        override suspend fun deleteRemoved(id: String?) = Unit
    }

    private object NoCache : AudioCache {
        override suspend fun get(key: CacheKey): SynthesisResult? = null

        override suspend fun put(key: CacheKey, value: SynthesisResult) = Unit

        override suspend fun clear() = Unit
    }

    /** Each passage is "One two three four." with one word a second, and lasts [seconds]. */
    private class FakeProvider(
        val seconds: Int = 4,
        val marked: Boolean = true,
        val answer: suspend (SynthesisRequest) -> Unit = {},
    ) : TtsProvider {
        val texts = CopyOnWriteArrayList<String>()
        val cancelled = CopyOnWriteArrayList<String>()
        override val id = ProviderId.SPEECHIFY

        override suspend fun listVoices() = emptyList<VoiceInfo>()

        override suspend fun testConnection() = Result.success("")

        override suspend fun synthesize(request: SynthesisRequest): SynthesisResult {
            texts += request.text
            try {
                answer(request)
            } catch (e: CancellationException) {
                cancelled += request.text
                throw e
            }
            val marks = Regex("\\S+").findAll(request.text).mapIndexed { i, word ->
                WordMark(word.range.first, word.range.last + 1, i * 1000L, i * 1000L + 900, word.value)
            }.toList()
            return SynthesisResult(wav(seconds), "audio/wav", if (marked) marks else emptyList(), request.text.length)
        }

        private fun wav(seconds: Int): ByteArray {
            val rate = 8_000
            val size = rate * 2 * seconds
            return ByteBuffer.allocate(44 + size).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray()).putInt(36 + size).put("WAVEfmt ".toByteArray())
                putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
                put("data".toByteArray()).putInt(size)
            }.array()
        }
    }

    private val chunks = List(8) { SpeechChunk(it, "blk-$it", 0, 0, 10, "$it one two three.") }
    private val documents = MemoryDocuments(StoredDocument("doc", "Title", "", chunks, null))
    private var refuseStart = false
    private var online = true
    private var playersMade = mutableListOf<PlaybackEngine>()

    private fun engine(provider: TtsProvider?, at: ReadingPosition? = null) = PlaybackEngine(
        context = RuntimeEnvironment.getApplication(),
        documents = documents,
        cache = NoCache,
        startService = { if (refuseStart) throw IllegalStateException("background") },
        isOnline = { online },
        renderers = RenderersFactory { _, _, _, _, _ -> arrayOf<Renderer>(FakeRenderer(C.TRACK_TYPE_AUDIO)) },
    ).also { engine ->
        playersMade += engine
        provider?.let { engine.setVoice(voice(it)) }
        runBlocking { engine.open("doc", at) }
    }

    @After
    fun stopAll() = playersMade.forEach { it.stop() }

    private fun voice(provider: TtsProvider, id: String = "a") = VoiceContext(provider, id, "m", null, true, true)

    private fun startOf(index: Int) = ReadingPosition(index, "blk-$index", 10)

    /** Lets [ms] of playback go by, giving the player's own threads time to keep up. */
    private fun pass(ms: Long) = repeat((ms / STEP_MS).toInt()) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(STEP_MS))
        Thread.sleep(1)
    }

    private fun PlaybackEngine.waitFor(what: String, condition: (PlaybackState) -> Boolean) {
        repeat(1_500) {
            if (condition(state.value)) return
            pass(STEP_MS)
        }
        throw AssertionError("Never reached: $what. State: ${state.value}")
    }

    private fun PlaybackEngine.playUntilPlaying() {
        play()
        waitFor("playing") { it.status == PlaybackStatus.Playing }
    }

    @Test
    fun openingRequestsNothing() {
        val provider = FakeProvider()
        val engine = engine(provider)
        pass(500)

        assertEquals(emptyList<String>(), provider.texts)
        assertEquals(PlaybackStatus.Paused, engine.state.value.status)
        assertEquals(startOf(0), engine.state.value.position)
        assertEquals(8 * 16, engine.state.value.remainingChars)
    }

    @Test
    fun playingFetchesTwoAheadAndNoMoreHoweverShortThePassages() {
        val provider = FakeProvider(seconds = 1)
        val engine = engine(provider)

        engine.playUntilPlaying()
        pass(500)
        assertEquals(chunks.take(3).map { it.text }, provider.texts.sorted())
        assertEquals(3 * 16, engine.state.value.billedChars)

        engine.waitFor("passage 1") { it.position?.chunkIndex == 1 }
        pass(300)
        assertEquals(chunks.take(4).map { it.text }, provider.texts.sorted())
    }

    @Test
    fun theWordFollowsTheAudio() {
        val engine = engine(FakeProvider())

        engine.playUntilPlaying()
        engine.waitFor("second word") { it.sync?.wordValue == "one" }

        assertEquals(12, engine.state.value.sync?.wordStartInBlock)
        assertEquals(ReadingPosition(0, "blk-0", 12), engine.state.value.position)
    }

    @Test
    fun speedNeedsNoNewAudio() {
        val provider = FakeProvider()
        val engine = engine(provider)
        engine.playUntilPlaying()
        pass(200)
        val before = provider.texts.size

        engine.setSpeed(2f)
        pass(500)

        assertEquals(before, provider.texts.size)
        assertEquals(2f, engine.state.value.speed)
        engine.setSpeed(9f)
        assertEquals(4f, engine.state.value.speed)
    }

    @Test
    fun aNewVoiceRestartsThePassageAndCancelsTheOldRequests() {
        val old = FakeProvider { if (!it.text.startsWith("0")) awaitCancellation() }
        val engine = engine(old)
        engine.playUntilPlaying()
        engine.waitFor("second word") { it.sync?.wordValue == "one" }

        val new = FakeProvider()
        engine.setVoice(voice(new, "b"))
        assertEquals(startOf(0), engine.state.value.position)
        engine.waitFor("playing") { it.status == PlaybackStatus.Playing }

        assertEquals(chunks[0].text, new.texts.first())
        assertEquals(listOf(chunks[1].text, chunks[2].text), old.cancelled.sorted())
    }

    @Test
    fun aFailureLetsTheCurrentPassageFinishAndRetryGoesOn() {
        var failing = true
        val provider = FakeProvider(seconds = 2) {
            if (failing && it.text.startsWith("1")) throw ProviderException(ProviderException.Kind.QUOTA, "no credit")
        }
        val engine = engine(provider)
        engine.playUntilPlaying()
        engine.waitFor("last word before the failure") { it.sync?.wordValue == "one" }

        engine.waitFor("failure") { it.status is PlaybackStatus.Failed }
        assertEquals(
            PlaybackStatus.Failed(ProviderException.Kind.QUOTA, ProviderId.SPEECHIFY),
            engine.state.value.status,
        )
        assertEquals(startOf(1), engine.state.value.position)
        assertEquals(startOf(1), documents.saved.last())

        failing = false
        engine.retry()
        engine.waitFor("playing again") { it.status == PlaybackStatus.Playing }
        assertEquals(1, engine.state.value.position?.chunkIndex)
    }

    @Test
    fun aFirstPassageThatFailsIsRequestedOnce() {
        val provider = FakeProvider { throw ProviderException(ProviderException.Kind.AUTH, "bad key") }
        val engine = engine(provider)

        engine.play()
        engine.waitFor("failure") { it.status is PlaybackStatus.Failed }
        pass(500)

        assertEquals(listOf(chunks[0].text), provider.texts)
    }

    @Test
    fun positionIsSavedOnPauseSeekPassageChangeAndStop() {
        val engine = engine(FakeProvider(seconds = 2))
        engine.playUntilPlaying()
        engine.waitFor("second word") { it.sync?.wordValue == "one" }

        engine.pause()
        pass(50)
        assertEquals(ReadingPosition(0, "blk-0", 12), documents.saved.last())

        engine.play()
        engine.waitFor("next passage") { it.position?.chunkIndex == 1 }
        pass(50)
        assertEquals(1, documents.saved.last().chunkIndex)

        engine.seekTo(startOf(5))
        pass(50)
        assertEquals(startOf(5), documents.saved.last())
        engine.waitFor("playing") { it.status == PlaybackStatus.Playing }
        engine.waitFor("second word") { it.sync?.wordValue == "one" }

        engine.stop()
        pass(50)
        assertEquals(ReadingPosition(5, "blk-5", 12), documents.saved.last())
        assertEquals(PlaybackState(), engine.state.value)
    }

    @Test
    fun positionIsSavedEveryFiveSecondsWhilePlaying() {
        val engine = engine(FakeProvider(seconds = 60))
        engine.playUntilPlaying()
        documents.saved.clear()

        pass(11_000)

        assertEquals(2, documents.saved.size)
    }

    private fun queue(id: String, passages: List<SpeechChunk> = chunks.take(1)) {
        documents.documents[id] = StoredDocument(id, id, "", passages, null)
        documents.queue += id
    }

    @Test
    fun theNextInTheQueueFollowsTheEnd() {
        queue("second")
        queue("third")
        val engine = engine(FakeProvider(seconds = 1), startOf(7))
        engine.playUntilPlaying()

        engine.waitFor("the second") { it.documentId == "second" && it.status == PlaybackStatus.Playing }
        assertEquals(listOf("doc"), documents.finished)
        assertEquals(listOf("third"), documents.queue)

        engine.waitFor("the end of the third") { it.documentId == "third" && it.status == PlaybackStatus.Paused }
        pass(100)
        assertEquals(listOf("doc", "second", "third"), documents.finished)
        assertEquals(emptyList<String>(), documents.queue)
        assertEquals(startOf(0), engine.state.value.position)

        // Closing it must not make it look unheard.
        documents.saved.clear()
        engine.stop()
        pass(50)
        assertEquals(emptyList<ReadingPosition>(), documents.saved)
    }

    @Test
    fun aLongTextInTheQueueWaitsForTheUserToAgree() {
        queue("long", List(60) { SpeechChunk(it, "blk-$it", 0, 0, 0, "x".repeat(1_000)) })
        val provider = FakeProvider(seconds = 1)
        val engine = engine(provider, startOf(7))
        engine.playUntilPlaying()

        engine.waitFor("the long text") { it.documentId == "long" }
        pass(500)
        assertEquals(PlaybackStatus.Paused, engine.state.value.status)
        assertEquals(listOf(chunks[7].text), provider.texts)
    }

    @Test
    fun skippingGoesOnWithTheQueueOnlyWhilePlaying() {
        queue("second")
        val engine = engine(FakeProvider())
        assertEquals(false, runBlocking { engine.skipToNext() })
        engine.playUntilPlaying()

        assertEquals(true, runBlocking { engine.skipToNext() })
        engine.waitFor("the second") { it.documentId == "second" && it.status == PlaybackStatus.Playing }
        assertEquals("a skipped text was not heard to the end", emptyList<String>(), documents.finished)
    }

    @Test
    fun onlyLookingAtADocumentChangesNothing() {
        val engine = engine(FakeProvider())
        engine.stop()
        pass(50)
        assertEquals(emptyList<ReadingPosition>(), documents.saved)
    }

    @Test
    fun reopeningStartsAtTheSavedWord() {
        val provider = FakeProvider()
        val engine = engine(provider, ReadingPosition(3, "blk-3", 16))

        engine.playUntilPlaying()

        assertEquals("two", engine.state.value.sync?.wordValue)
        assertEquals(chunks[3].text, provider.texts.first())
    }

    @Test
    fun withoutWordTimingsReopeningStartsAtThePassage() {
        val engine = engine(FakeProvider(marked = false), ReadingPosition(3, "blk-3", 16))

        engine.playUntilPlaying()

        assertEquals(startOf(3), engine.state.value.position)
        assertTrue(engine.state.value.sync!!.currentTimeMs < 1_000)
    }

    @Test
    fun reopeningTheSameDocumentLeavesPlaybackAlone() {
        val provider = FakeProvider()
        val engine = engine(provider)
        engine.playUntilPlaying()
        pass(200)
        val before = provider.texts.size

        runBlocking { engine.open("doc") }
        pass(200)

        assertEquals(PlaybackStatus.Playing, engine.state.value.status)
        assertEquals(before, provider.texts.size)
    }

    @Test
    fun seekingWhilePausedRequestsNothing() {
        val provider = FakeProvider()
        val engine = engine(provider)

        engine.seekTo(startOf(4))
        engine.next()
        pass(500)

        assertEquals(startOf(5), engine.state.value.position)
        assertEquals(emptyList<String>(), provider.texts)
    }

    @Test
    fun nextKeepsTheRequestAlreadyMadeForIt() {
        val provider = FakeProvider()
        val engine = engine(provider)
        engine.playUntilPlaying()
        pass(300)

        engine.next()
        engine.waitFor("playing passage 1") { it.status == PlaybackStatus.Playing && it.position?.chunkIndex == 1 }
        pass(300)

        assertEquals(chunks.take(4).map { it.text }, provider.texts.sorted())
    }

    @Test
    fun theEndStopsAndGoesBackToTheStart() {
        val engine = engine(FakeProvider(seconds = 1), startOf(7))
        engine.playUntilPlaying()

        engine.waitFor("the end") { it.status == PlaybackStatus.Paused }

        assertEquals(startOf(0), engine.state.value.position)
    }

    @Test
    fun unpluggingHeadphonesPauses() {
        val engine = engine(FakeProvider())
        engine.playUntilPlaying()
        pass(200)

        RuntimeEnvironment.getApplication().sendBroadcast(Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY))

        engine.waitFor("paused") { it.status == PlaybackStatus.Paused }
    }

    @Test
    fun aCallPausesAndResumesButAnotherPlayerStopsForGood() {
        val engine = engine(FakeProvider(seconds = 30))
        engine.playUntilPlaying()
        val audio = shadowOf(RuntimeEnvironment.getApplication().getSystemService(AudioManager::class.java))
        fun focus(change: Int) {
            val request = audio.lastAudioFocusRequest
            (request.listener ?: focusListener(request.audioFocusRequest)).onAudioFocusChange(change)
        }

        focus(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        engine.waitFor("paused by the call") { it.status == PlaybackStatus.Paused }
        focus(AudioManager.AUDIOFOCUS_GAIN)
        engine.waitFor("resumed") { it.status == PlaybackStatus.Playing }

        focus(AudioManager.AUDIOFOCUS_LOSS)
        engine.waitFor("paused by another app") { it.status == PlaybackStatus.Paused }
        pass(1_000)
        assertEquals(PlaybackStatus.Paused, engine.state.value.status)
    }

    private fun focusListener(request: android.media.AudioFocusRequest): AudioManager.OnAudioFocusChangeListener =
        request.javaClass.getDeclaredMethod("getOnAudioFocusChangeListener").invoke(request)
            as AudioManager.OnAudioFocusChangeListener

    @Test
    fun waitingSaysWhy() {
        val engine = engine(FakeProvider { awaitCancellation() })

        engine.play()
        assertEquals(PlaybackStatus.Buffering(Waiting.PROVIDER), engine.state.value.status)

        online = false
        pass(100)
        assertEquals(PlaybackStatus.Buffering(Waiting.NO_CONNECTION), engine.state.value.status)
    }

    @Test
    fun aRefusedBackgroundStartSavesAndSaysSo() {
        val provider = FakeProvider()
        val engine = engine(provider, startOf(2))
        refuseStart = true

        engine.play()
        pass(100)

        assertEquals(PlaybackStatus.Paused, engine.state.value.status)
        assertTrue(engine.state.value.startRefused)
        assertEquals(startOf(2), documents.saved.last())
        assertEquals(emptyList<String>(), provider.texts)
    }

    @Test
    fun notificationButtonsWorkLikeTheAppsOwn() {
        val engine = engine(FakeProvider())

        engine.sessionPlayer.play()
        engine.waitFor("playing") { it.status == PlaybackStatus.Playing }
        engine.sessionPlayer.seekToNext()
        engine.waitFor("passage 1") { it.status == PlaybackStatus.Playing && it.position?.chunkIndex == 1 }
        engine.sessionPlayer.seekToPrevious()
        engine.waitFor("passage 0") { it.status == PlaybackStatus.Playing && it.position?.chunkIndex == 0 }
        engine.sessionPlayer.pause()

        engine.waitFor("paused") { it.status == PlaybackStatus.Paused }
    }

    private companion object {
        const val STEP_MS = 20L
    }
}
