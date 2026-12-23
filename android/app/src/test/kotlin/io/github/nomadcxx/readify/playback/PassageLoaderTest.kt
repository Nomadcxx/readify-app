package io.github.nomadcxx.readify.playback

import io.github.nomadcxx.readify.data.AudioCache
import io.github.nomadcxx.readify.data.CacheKey
import io.github.nomadcxx.readify.model.ProviderId
import io.github.nomadcxx.readify.model.SpeechChunk
import io.github.nomadcxx.readify.tts.ProviderException
import io.github.nomadcxx.readify.tts.SynthesisRequest
import io.github.nomadcxx.readify.tts.SynthesisResult
import io.github.nomadcxx.readify.tts.TtsProvider
import io.github.nomadcxx.readify.tts.VoiceInfo
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PassageLoaderTest {
    private class MemoryCache : AudioCache {
        val entries = mutableMapOf<CacheKey, SynthesisResult>()

        override suspend fun get(key: CacheKey) =
            entries[key]?.let { SynthesisResult(it.audio, it.mimeType, it.marks, 0) }

        override suspend fun put(key: CacheKey, value: SynthesisResult) {
            entries[key] = value
        }

        override suspend fun clear() = entries.clear()
    }

    private class FakeProvider(
        val answer: suspend (SynthesisRequest) -> Unit = {},
    ) : TtsProvider {
        val requests = mutableListOf<SynthesisRequest>()
        override val id = ProviderId.SPEECHIFY

        override suspend fun listVoices() = emptyList<VoiceInfo>()

        override suspend fun testConnection() = Result.success("")

        override suspend fun synthesize(request: SynthesisRequest): SynthesisResult {
            requests += request
            answer(request)
            return SynthesisResult(byteArrayOf(9, 8, 7), "audio/mpeg", emptyList(), request.text.length)
        }
    }

    private val cache = MemoryCache()
    private val chunks = List(10) { SpeechChunk(it, "blk-$it", 0, 0, 0, "Passage $it.") }

    private fun voice(provider: TtsProvider) =
        VoiceContext(provider, "harper_32", "simba-3.5", "en-US", true, false)

    private fun TestScope.loader(provider: TtsProvider, cache: AudioCache = this@PassageLoaderTest.cache) =
        PassageLoader(cache, backgroundScope).apply { reset(chunks, voice(provider)) }

    private fun FakeProvider.texts() = requests.map { it.text }

    @Test
    fun loadingAsksForThePassageWithTheChosenVoice() = runTest {
        val provider = FakeProvider()

        loader(provider).load(0)

        assertEquals(
            listOf(SynthesisRequest("Passage 0.", "harper_32", "simba-3.5", "en-US", true, false)),
            provider.requests,
        )
    }

    @Test
    fun prefetchMakesExactlyTwoRequests() = runTest {
        val provider = FakeProvider()
        val loader = loader(provider)

        loader.prefetchAfter(0)
        runCurrent()
        loader.prefetchAfter(0)
        runCurrent()

        assertEquals(listOf("Passage 1.", "Passage 2."), provider.texts())
        assertNotNull(loader.loaded(2))
        assertNull(loader.loaded(3))
    }

    @Test
    fun prefetchStopsAtTheEnd() = runTest {
        val provider = FakeProvider()

        loader(provider).prefetchAfter(8)
        runCurrent()

        assertEquals(listOf("Passage 9."), provider.texts())
    }

    @Test
    fun replayingAfterAResetIsFreeAndMakesNoRequest() = runTest {
        val provider = FakeProvider()
        val loader = loader(provider)
        assertEquals("Passage 0.".length, loader.load(0).billableChars)

        loader.reset(chunks, voice(provider))

        assertEquals(0, loader.load(0).billableChars)
        assertEquals(1, provider.requests.size)
    }

    @Test
    fun billedCharactersCountPrefetchesButNotReplays() = runTest {
        val loader = loader(FakeProvider())

        loader.load(0)
        loader.prefetchAfter(0)
        runCurrent()
        loader.load(1)

        assertEquals(30, loader.billedChars.value)
    }

    @Test
    fun loadingTwiceAtOnceMakesOneRequest() = runTest {
        val provider = FakeProvider { delay(10) }
        val loader = loader(provider)

        val (first, second) = listOf(async { loader.load(3) }, async { loader.load(3) }).awaitAll()

        assertSame(first, second)
        assertEquals(1, provider.requests.size)
    }

    @Test
    fun aCancelledCallerDoesNotWasteThePassage() = runTest {
        val provider = FakeProvider { delay(10) }
        val loader = loader(provider)
        val caller = launch { loader.load(3) }
        runCurrent()

        caller.cancel()

        assertNotNull(loader.load(3))
        assertEquals(1, provider.requests.size)
    }

    @Test
    fun resetCancelsRunningRequests() = runTest {
        val cancelled = CompletableDeferred<Unit>()
        val loader = loader(
            FakeProvider {
                try {
                    delay(1_000)
                } catch (e: CancellationException) {
                    cancelled.complete(Unit)
                    throw e
                }
            },
        )
        val waiting = async { runCatching { loader.load(3) } }
        runCurrent()

        loader.reset(chunks, voice(FakeProvider()))
        runCurrent()

        assertTrue(cancelled.isCompleted)
        assertTrue(waiting.await().isFailure)
    }

    @Test
    fun aResultArrivingAfterAResetIsNotKept() = runTest {
        val loader = loader(FakeProvider { withContext(NonCancellable) { delay(50) } })
        loader.prefetchAfter(2)
        runCurrent()

        loader.reset(chunks, voice(FakeProvider()))
        delay(100)

        assertEquals(emptySet<CacheKey>(), cache.entries.keys)
        assertNull(loader.loaded(3))
    }

    @Test
    fun aResetBeforeTheRequestStartsPreventsIt() = runTest {
        val provider = FakeProvider()
        val loader = loader(provider)

        loader.prefetchAfter(0)
        loader.reset(chunks, voice(provider))
        runCurrent()

        assertEquals(0, provider.requests.size)
    }

    @Test
    fun aFailedPrefetchIsSilentAndTriedAgainWhenNeeded() = runTest {
        var failing = true
        val provider = FakeProvider {
            if (failing) throw ProviderException(ProviderException.Kind.NETWORK, "down")
        }
        val loader = loader(provider)
        loader.prefetchAfter(0)
        runCurrent()
        assertNull(loader.loaded(1))

        try {
            loader.load(1)
            fail("Expected the failure")
        } catch (e: ProviderException) {
            assertEquals(ProviderException.Kind.NETWORK, e.kind)
        }
        failing = false

        assertNotNull(loader.load(1))
    }

    @Test
    fun aBrokenCacheDoesNotStopPlaybackOrPayTwice() = runTest {
        val broken = object : AudioCache {
            override suspend fun get(key: CacheKey): SynthesisResult? = throw IOException("disk")

            override suspend fun put(key: CacheKey, value: SynthesisResult) = throw IOException("full")

            override suspend fun clear() = Unit
        }
        val provider = FakeProvider()
        val loader = loader(provider, broken)

        loader.load(0)
        loader.load(0)

        assertEquals(1, provider.requests.size)
    }

    @Test
    fun movingDropsAudioThatIsNoLongerNear() = runTest {
        val loader = loader(FakeProvider())
        loader.load(0)

        loader.moveTo(1)
        assertNotNull("one behind stays for quick rewinding", loader.loaded(0))
        loader.moveTo(5)

        assertNull(loader.loaded(0))
    }

    @Test
    fun movingKeepsNearbyRequestsAndCancelsTheRest() = runTest {
        val provider = FakeProvider { delay(10) }
        val loader = loader(provider)
        loader.prefetchAfter(0)
        runCurrent()

        loader.moveTo(2)
        loader.load(2)
        runCurrent()

        assertEquals(listOf("Passage 1.", "Passage 2."), provider.texts())
        assertNull(loader.loaded(1))
    }
}
