package io.github.nomadcxx.readify.playback

import io.github.nomadcxx.readify.data.AudioCache
import io.github.nomadcxx.readify.data.CacheKey
import io.github.nomadcxx.readify.model.SpeechChunk
import io.github.nomadcxx.readify.tts.SynthesisRequest
import io.github.nomadcxx.readify.tts.SynthesisResult
import io.github.nomadcxx.readify.tts.TtsProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** How many passages to fetch ahead. The user pays for each one. */
const val PREFETCH_PASSAGES = 2

data class VoiceContext(
    val provider: TtsProvider,
    val voiceId: String,
    val model: String,
    val language: String?,
    val textNormalization: Boolean,
    val loudnessNormalization: Boolean,
)

/** Fetches passages, never asking twice for one that is already on its way. Safe to call from any thread. */
class PassageLoader(private val cache: AudioCache, private val scope: CoroutineScope) {
    /** One document read in one voice. Replacing it makes anything still running irrelevant. */
    private class Session(val chunks: List<SpeechChunk>, val voice: VoiceContext) {
        val running = mutableMapOf<Int, Deferred<Result<SynthesisResult>>>()
        val loaded = mutableMapOf<Int, SynthesisResult>()
    }

    private val lock = Any()
    private var session: Session? = null
    private val billed = MutableStateFlow(0)

    /** Characters providers have charged for since this loader was created. */
    val billedChars: StateFlow<Int> = billed.asStateFlow()

    /** Cancels everything in progress. */
    fun reset(chunks: List<SpeechChunk>, voice: VoiceContext) {
        val old = synchronized(lock) {
            session.also { session = Session(chunks, voice) }?.running?.values?.toList()
        }
        old?.forEach { it.cancel() }
    }

    /** Throws [CancellationException] if [reset] is called meanwhile. */
    suspend fun load(index: Int): SynthesisResult {
        val request = synchronized(lock) {
            val session = checkNotNull(session) { "reset was not called" }
            session.loaded[index]?.let { return it }
            start(session, index)
        }
        return request.await().getOrThrow()
    }

    /** Reading has moved to [index]: cancels requests, and drops audio, that are no longer near it. */
    fun moveTo(index: Int) {
        val stale = synchronized(lock) {
            val session = session ?: return
            session.loaded.keys.retainAll(index - 1..index + PREFETCH_PASSAGES)
            session.running.filterKeys { it !in index..index + PREFETCH_PASSAGES }
                .onEach { session.running.remove(it.key) }.values
        }
        stale.forEach { it.cancel() }
    }

    /** Failures are dropped: [load] tries again if the passage is needed. */
    fun prefetchAfter(index: Int): Unit = synchronized(lock) {
        val session = session ?: return
        for (next in index + 1..minOf(index + PREFETCH_PASSAGES, session.chunks.lastIndex)) {
            if (next !in session.loaded) start(session, next)
        }
    }

    fun loaded(index: Int): SynthesisResult? = synchronized(lock) { session?.loaded?.get(index) }

    private fun start(session: Session, index: Int): Deferred<Result<SynthesisResult>> =
        session.running[index] ?: run {
            val chunk = session.chunks[index]
            // Lazy, so that a request that finishes at once is recorded before it is removed.
            scope.async(start = CoroutineStart.LAZY) {
                val result = try {
                    Result.success(fetch(chunk, session.voice))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Result.failure(e)
                }
                synchronized(lock) {
                    // A cancelled request may have been replaced already.
                    ensureActive()
                    session.running.remove(index)
                    result.onSuccess { session.loaded[index] = it }
                }
                result
            }.also {
                session.running[index] = it
                it.start()
            }
        }

    private suspend fun fetch(chunk: SpeechChunk, voice: VoiceContext): SynthesisResult {
        val key = CacheKey(
            voice.provider.id, voice.model, voice.voiceId, voice.language,
            voice.textNormalization, voice.loudnessNormalization, chunk.text,
        )
        ignoringStorageErrors { cache.get(key) }?.let { return it }
        val result = voice.provider.synthesize(
            SynthesisRequest(
                chunk.text, voice.voiceId, voice.model, voice.language,
                voice.textNormalization, voice.loudnessNormalization,
            ),
        )
        billed.update { it + result.billableChars }
        currentCoroutineContext().ensureActive()
        ignoringStorageErrors { cache.put(key, result) }
        return result
    }

    /** A full disk should cost the saved copy, not the audio the user has paid for. */
    private inline fun <T> ignoringStorageErrors(use: () -> T): T? = try {
        use()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}
