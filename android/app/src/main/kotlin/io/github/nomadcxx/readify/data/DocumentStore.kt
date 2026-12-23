package io.github.nomadcxx.readify.data

import io.github.nomadcxx.readify.model.SpeechChunk

/** A place in the document, not a time in the audio, so it survives changes of voice and speed. */
data class ReadingPosition(val chunkIndex: Int, val blockId: String, val charInBlock: Int)

data class StoredDocument(
    val id: String,
    val title: String,
    val text: String,
    val chunks: List<SpeechChunk>,
    val position: ReadingPosition?,
    /** Where an article came from. Then [text] is an `Article` as JSON, and otherwise what the user pasted. */
    val url: String? = null,
)

interface DocumentStore {
    /** Replaces any document with the same ID, position included. */
    suspend fun save(document: StoredDocument)

    suspend fun load(id: String): StoredDocument?

    /** The document most recently saved or read. */
    suspend fun latest(): StoredDocument?

    /** The last article saved from that address. */
    suspend fun findByUrl(url: String): StoredDocument?

    /** Does nothing if the document is not stored. */
    suspend fun savePosition(id: String, position: ReadingPosition)
}

class RoomDocumentStore(database: ReadifyDatabase) : DocumentStore {
    private val documents = database.documents()

    override suspend fun save(document: StoredDocument) = documents.replace(
        DocumentRow(
            id = document.id,
            title = document.title,
            positionChunk = document.position?.chunkIndex,
            positionBlock = document.position?.blockId,
            positionChar = document.position?.charInBlock,
            lastUsed = 0,
            url = document.url,
        ),
        parts(document.text).mapIndexed { i, text -> TextRow(document.id, i, text) },
        document.chunks.map {
            PassageRow(
                document.id, it.chunkIndex, it.blockId, it.sentenceStartIndex, it.sentenceEndIndex,
                it.blockCharOffset, it.text, it.pageNumber,
            )
        },
    )

    override suspend fun load(id: String): StoredDocument? {
        val loaded = documents.load(id) ?: return null
        val row = loaded.row
        return StoredDocument(
            id = row.id,
            title = row.title,
            text = loaded.text.joinToString(""),
            chunks = loaded.passages.map {
                SpeechChunk(
                    it.chunkIndex, it.blockId, it.sentenceStartIndex, it.sentenceEndIndex,
                    it.blockCharOffset, it.text, it.pageNumber,
                )
            },
            position = if (row.positionChunk != null && row.positionBlock != null && row.positionChar != null) {
                ReadingPosition(row.positionChunk, row.positionBlock, row.positionChar)
            } else {
                null
            },
            url = row.url,
        )
    }

    override suspend fun latest(): StoredDocument? = documents.latestId()?.let { load(it) }

    override suspend fun findByUrl(url: String): StoredDocument? = documents.idOf(url)?.let { load(it) }

    override suspend fun savePosition(id: String, position: ReadingPosition) =
        documents.setPosition(id, position.chunkIndex, position.blockId, position.charInBlock)

    /** Never cuts between the two halves of an emoji: SQLite would replace each half. */
    private fun parts(text: String): List<String> = buildList {
        var start = 0
        while (start < text.length) {
            var end = minOf(start + PART_CHARS, text.length)
            if (end < text.length && text[end - 1].isHighSurrogate()) end--
            add(text.substring(start, end))
            start = end
        }
    }

    private companion object {
        const val PART_CHARS = 100_000
    }
}
