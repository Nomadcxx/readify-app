package io.github.nomadcxx.readify.playback

import io.github.nomadcxx.readify.model.ActiveSyncPosition
import io.github.nomadcxx.readify.model.SpeechChunk
import io.github.nomadcxx.readify.model.WordMark
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WordSyncTest {
    private val marks = listOf(
        WordMark(0, 5, 120, 420, "Hello"),
        WordMark(6, 11, 450, 780, "world"),
        WordMark(12, 16, 800, 1200, "now."),
    )

    private fun wordAt(timeMs: Long) = findActiveWordMark(marks, timeMs)?.value

    @Test
    fun noMarksGiveNoWord() = assertNull(findActiveWordMark(emptyList(), 500))

    @Test
    fun leadingSilenceShowsTheFirstWord() {
        assertEquals("Hello", wordAt(0))
        assertEquals("Hello", wordAt(119))
    }

    @Test
    fun eachWordIsActiveDuringItsOwnTime() {
        assertEquals("Hello", wordAt(120))
        assertEquals("world", wordAt(500))
        assertEquals("now.", wordAt(950))
    }

    @Test
    fun gapsHoldTheWordBefore() {
        assertEquals("Hello", wordAt(435))
        assertEquals("world", wordAt(790))
    }

    @Test
    fun theLastWordStaysAfterTheEnd() = assertEquals("now.", wordAt(2500))

    @Test
    fun offsetsCountBothHalvesOfAnEmoji() {
        val chunk = SpeechChunk(3, "blk-2", 4, 5, 100, "👩‍🚀 Hi")

        val position = syncPosition(chunk, listOf(WordMark(6, 8, 0, 300, "Hi")), 100, 900)

        assertEquals("Hi", chunk.text.substring(6, 8))
        assertEquals(
            ActiveSyncPosition(3, "blk-2", 4, 5, 106, 108, 108, "Hi", 100, 900),
            position,
        )
    }

    @Test
    fun withoutMarksThePositionCoversThePassage() {
        val chunk = SpeechChunk(0, "blk-0", 0, 1, 10, "Hello.", pageNumber = 2)

        val position = syncPosition(chunk, emptyList(), 50, 900)

        assertEquals(10, position.wordStartInBlock)
        assertEquals(10, position.wordEndInBlock)
        assertEquals(16, position.chunkEndInBlock)
        assertEquals("", position.wordValue)
        assertEquals(2, position.pageNumber)
    }

    @Test
    fun aMissingPageNumberIsLeftOutBecauseThePageRejectsNull() {
        val json = Json.encodeToString(syncPosition(SpeechChunk(0, "b", 0, 0, 0, "Hi"), marks, 0, 900))

        assertEquals(
            """{"chunkIndex":0,"blockId":"b","sentenceIndex":0,"sentenceEndIndex":0,"wordStartInBlock":0,""" +
                """"wordEndInBlock":5,"chunkEndInBlock":2,"wordValue":"Hello","currentTimeMs":0,"durationMs":900}""",
            json,
        )
    }
}
