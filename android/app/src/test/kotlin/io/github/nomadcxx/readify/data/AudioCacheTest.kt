package io.github.nomadcxx.readify.data

import io.github.nomadcxx.readify.model.ProviderId
import io.github.nomadcxx.readify.model.WordMark
import io.github.nomadcxx.readify.tts.SynthesisResult
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class AudioCacheTest {
    private val context = RuntimeEnvironment.getApplication()
    private val database = ReadifyDatabase.open(context)
    private val directory = File(context.cacheDir, "audio")

    @After
    fun close() = database.close()

    private fun cache(maxBytes: Long = 1_000, maxEntries: Int = 10) =
        FileAudioCache(database, directory, maxBytes, maxEntries)

    private fun key(text: String = "Hello.") =
        CacheKey(ProviderId.SPEECHIFY, "simba-3.5", "harper_32", "en-US", true, true, text)

    private fun speech(size: Int = 10, fill: Int = 1) = SynthesisResult(
        audio = ByteArray(size) { fill.toByte() },
        mimeType = "audio/mpeg",
        marks = listOf(WordMark(0, 5, 0, 400, "Hello")),
        billableChars = 6,
    )

    private fun files() = directory.list().orEmpty().sorted()

    @Test
    fun aHitReturnsTheAudioAndCostsNothing() = runBlocking {
        cache().put(key(), speech())

        val hit = cache().get(key())!!

        assertArrayEquals(speech().audio, hit.audio)
        assertEquals("audio/mpeg", hit.mimeType)
        assertEquals(speech().marks, hit.marks)
        assertEquals(0, hit.billableChars)
    }

    @Test
    fun changingAnyKeyFieldMisses() = runBlocking {
        val cache = cache()
        cache.put(key(), speech())

        val others = listOf(
            key().copy(provider = ProviderId.OPENAI_COMPAT),
            key().copy(model = "simba-3.2"),
            key().copy(voiceId = "beatrice_32"),
            key().copy(language = "en-GB"),
            key().copy(language = null),
            key().copy(textNormalization = false),
            key().copy(loudnessNormalization = false),
            key("Hello!"),
        )

        for (other in others) assertNull(other.toString(), cache.get(other))
    }

    @Test
    fun fieldsCannotRunIntoEachOther() = runBlocking {
        val cache = cache()
        cache.put(key().copy(model = "a,b", voiceId = "c"), speech())

        assertNull(cache.get(key().copy(model = "a", voiceId = "b,c")))
        cache.put(key("\uD800"), speech())
        assertNull("unpaired surrogate", cache.get(key("?")))
    }

    @Test
    fun noLanguageAndAnEmptyLanguageAreTheSame() = runBlocking {
        val cache = cache()
        cache.put(key().copy(language = null), speech())

        assertNotNull(cache.get(key().copy(language = "")))
    }

    @Test
    fun theDefaultLimitIsFiveHundredEntries() = runBlocking {
        val cache = FileAudioCache(database, directory)
        repeat(501) { cache.put(key("$it"), speech(1)) }

        assertNull(cache.get(key("0")))
        assertNotNull(cache.get(key("1")))
        assertEquals(500, files().size)
    }

    @Test
    fun theDefaultLimitIs150MiB() {
        assertEquals(150L * 1024 * 1024, FileAudioCache.MAX_BYTES)
        assertEquals(500, FileAudioCache.MAX_ENTRIES)
    }

    @Test
    fun goingOverTheSizeLimitRemovesTheLeastRecentlyUsed() = runBlocking {
        val cache = cache(maxBytes = 30)
        cache.put(key("a"), speech(10))
        cache.put(key("b"), speech(10))
        cache.put(key("c"), speech(10))
        cache.get(key("a"))

        cache.put(key("d"), speech(11))

        assertNull(cache.get(key("b")))
        assertNull(cache.get(key("c")))
        assertNotNull(cache.get(key("a")))
        assertNotNull(cache.get(key("d")))
        assertEquals(2, files().size)
    }

    @Test
    fun goingOverTheCountLimitRemovesTheLeastRecentlyUsed() = runBlocking {
        val cache = cache(maxEntries = 2)
        cache.put(key("a"), speech())
        cache.put(key("b"), speech())
        cache.get(key("a"))

        cache.put(key("c"), speech())

        assertNull(cache.get(key("b")))
        assertNotNull(cache.get(key("a")))
        assertNotNull(cache.get(key("c")))
        assertEquals(2, files().size)
    }

    @Test
    fun audioTooBigToKeepLeavesTheOthersAlone() = runBlocking {
        val cache = cache(maxBytes = 30)
        cache.put(key("a"), speech(10))

        cache.put(key("big"), speech(31))

        assertNull(cache.get(key("big")))
        assertNotNull(cache.get(key("a")))
        assertEquals(1, files().size)
    }

    @Test
    fun replacingKeepsOneFileAndTheNewAudio() = runBlocking {
        val cache = cache(maxBytes = 30)
        cache.put(key(), speech(20, fill = 1))

        cache.put(key(), speech(25, fill = 2))

        assertArrayEquals(speech(25, fill = 2).audio, cache.get(key())!!.audio)
        assertEquals(1, files().size)
    }

    @Test
    fun aMissingFileIsAMissAndItsRowGoes() = runBlocking {
        val cache = cache(maxEntries = 2)
        cache.put(key("kept"), speech())
        cache.put(key("lost"), speech())
        directory.listFiles()!!.forEach { it.delete() }

        assertNull(cache.get(key("lost")))
        assertNull(cache.get(key("kept")))
        assertEquals(0, database.audio().oldestFirst().size)
    }

    @Test
    fun aTruncatedFileIsAMiss() = runBlocking {
        val cache = cache()
        cache.put(key(), speech(10))
        directory.listFiles()!!.single().writeBytes(ByteArray(4))

        assertNull(cache.get(key()))
        assertEquals(emptyList<String>(), files())
        assertEquals(0, database.audio().oldestFirst().size)
    }

    @Test
    fun aDeletedDirectoryIsCreatedAgain() = runBlocking {
        val cache = cache()
        cache.put(key("a"), speech())
        directory.deleteRecursively()

        cache.put(key("b"), speech())

        assertNotNull(cache.get(key("b")))
    }

    @Test
    fun aFailedWriteLeavesNothingBehind() = runBlocking {
        val cache = cache()
        cache.put(key(), speech())
        val file = directory.listFiles()!!.single()
        // A folder with something in it cannot be replaced by the new file.
        file.delete()
        File(file, "in-the-way").apply { parentFile!!.mkdirs() }.createNewFile()

        assertThrows(IOException::class.java) { runBlocking { cache.put(key(), speech()) } }

        assertNull(cache.get(key()))
        assertEquals(emptyList<String>(), files().filter { it != file.name })
        assertEquals(0, database.audio().oldestFirst().size)
    }

    @Test
    fun filesLeftByAKilledProcessAreRemoved() = runBlocking {
        directory.mkdirs()
        File(directory, "put123.tmp").writeBytes(ByteArray(5))
        File(directory, "f".repeat(64)).writeBytes(ByteArray(5))

        cache().put(key(), speech())

        assertEquals(1, files().size)
        assertNotNull(cache().get(key()))
    }

    @Test
    fun clearRemovesEverything() = runBlocking {
        val cache = cache()
        cache.put(key("a"), speech())
        cache.put(key("b"), speech())

        cache.clear()

        assertNull(cache.get(key("a")))
        assertEquals(emptyList<String>(), files())
    }

    @Test
    fun overlappingCallsKeepFilesAndRowsTogether() = runBlocking {
        val cache = cache(maxBytes = 55, maxEntries = 4)

        withContext(Dispatchers.Default) {
            repeat(120) { i ->
                launch {
                    val key = key("${i % 9}")
                    when (i % 4) {
                        0, 1 -> cache.put(key, speech(10 + i % 5))
                        2 -> cache.get(key)
                        else -> if (i % 40 == 3) cache.clear() else cache.put(key, speech(12))
                    }
                }
            }
        }

        val rows = database.audio().oldestFirst()
        assertEquals(rows.map { it.keyHash }.sorted(), files())
        assert(rows.size <= 4 && rows.sumOf { it.byteLength } <= 55)
    }
}
