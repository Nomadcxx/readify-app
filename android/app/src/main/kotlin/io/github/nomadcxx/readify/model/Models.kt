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
