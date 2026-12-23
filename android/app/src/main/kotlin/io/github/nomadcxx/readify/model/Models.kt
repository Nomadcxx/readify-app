package io.github.nomadcxx.readify.model

import kotlinx.serialization.Serializable

/** One passage to speak, as cut by the reader page. */
@Serializable
data class SpeechChunk(
    val chunkIndex: Int,
    val blockId: String,
    val sentenceStartIndex: Int,
    val sentenceEndIndex: Int,
    /** Where [text] starts in the block's spoken text. */
    val blockCharOffset: Int,
    val text: String,
    val pageNumber: Int? = null,
)

/** When one word is spoken. [start] and [end] are UTF-16 offsets in the passage. */
@Serializable
data class WordMark(
    val start: Int,
    val end: Int,
    val startTimeMs: Long,
    val endTimeMs: Long,
    val value: String,
)

enum class ProviderId { SPEECHIFY, OPENAI_COMPAT, DEVICE }

/** Where speech is now. The reader page rejects null, so [pageNumber] is left out when absent. */
@Serializable
data class ActiveSyncPosition(
    val chunkIndex: Int,
    val blockId: String,
    val sentenceIndex: Int,
    val sentenceEndIndex: Int,
    /** Both word offsets count from the start of the block. They are equal when there are no timings. */
    val wordStartInBlock: Int,
    val wordEndInBlock: Int,
    val chunkEndInBlock: Int,
    val wordValue: String,
    val currentTimeMs: Long,
    val durationMs: Long,
    val pageNumber: Int? = null,
)
