package io.github.nomadcxx.readify.playback

import io.github.nomadcxx.readify.model.ActiveSyncPosition
import io.github.nomadcxx.readify.model.SpeechChunk
import io.github.nomadcxx.readify.model.WordMark

/**
 * The word being spoken, given [marks] in time order. Gaps hold the word before, so the highlight
 * does not flicker, and leading silence already shows the first word.
 */
fun findActiveWordMark(marks: List<WordMark>, timeMs: Long): WordMark? {
    val found = marks.binarySearchBy(timeMs) { it.startTimeMs }
    return marks.getOrNull(if (found >= 0) found else maxOf(-found - 2, 0))
}

fun syncPosition(chunk: SpeechChunk, marks: List<WordMark>, timeMs: Long, durationMs: Long): ActiveSyncPosition {
    val mark = findActiveWordMark(marks, timeMs)
    return ActiveSyncPosition(
        chunkIndex = chunk.chunkIndex,
        blockId = chunk.blockId,
        sentenceIndex = chunk.sentenceStartIndex,
        sentenceEndIndex = chunk.sentenceEndIndex,
        wordStartInBlock = chunk.blockCharOffset + (mark?.start ?: 0),
        wordEndInBlock = chunk.blockCharOffset + (mark?.end ?: 0),
        chunkEndInBlock = chunk.blockCharOffset + chunk.text.length,
        wordValue = mark?.value.orEmpty(),
        currentTimeMs = timeMs,
        durationMs = durationMs,
        pageNumber = chunk.pageNumber,
    )
}
