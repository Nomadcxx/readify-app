package io.github.nomadcxx.readify.data

import io.github.nomadcxx.readify.model.SpeechChunk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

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
    /** Then [text] is empty, and the file is in [PdfFiles] under [id]. */
    val isPdf: Boolean = false,
)

/** A saved document without its text, for the list. */
data class LibraryItem(
    val id: String,
    val title: String,
    val url: String?,
    val totalChars: Int,
    val readChars: Int,
    val isFinished: Boolean,
    val queuePlace: Long?,
    val isPdf: Boolean,
)

interface DocumentStore {
    /** Everything saved, the last used first. */
    fun library(): Flow<List<LibraryItem>>

    /** Replaces any document with the same ID, position included. It keeps its place in the queue. */
    suspend fun save(document: StoredDocument)

    suspend fun load(id: String): StoredDocument?

    /** The document most recently saved or read, unless it was heard to the end. */
    suspend fun latest(): StoredDocument?

    /** The last article saved from that address. */
    suspend fun findByUrl(url: String): StoredDocument?

    /** Does nothing if the document is not stored. */
    suspend fun savePosition(id: String, position: ReadingPosition)

    /** The document was heard to the end. */
    suspend fun finish(id: String)

    /** Puts it at the end of the queue, or at the front. */
    suspend fun enqueue(id: String, first: Boolean = false)

    suspend fun dequeue(id: String)

    /** What to play after [current]. */
    suspend fun next(current: String): StoredDocument?

    /** Hides it until [restore] or [deleteRemoved]. */
    suspend fun remove(id: String)

    suspend fun restore(id: String)

    /** Deletes [id] if it was removed, or everything that was. With a PDF goes its file. */
    suspend fun deleteRemoved(id: String? = null)
}

class RoomDocumentStore(database: ReadifyDatabase, private val pdfs: PdfFiles) : DocumentStore {
    private val documents = database.documents()

    override fun library(): Flow<List<LibraryItem>> = documents.all().map { rows ->
        rows.map { LibraryItem(it.id, it.title, it.url, it.totalChars, it.readChars, it.isFinished, it.queuePlace, it.isPdf) }
    }

    override suspend fun save(document: StoredDocument) = documents.replace(
        DocumentRow(
            id = document.id,
            title = document.title,
            positionChunk = document.position?.chunkIndex,
            positionBlock = document.position?.blockId,
            positionChar = document.position?.charInBlock,
            lastUsed = 0,
            url = document.url,
            totalChars = document.chunks.sumOf { it.text.length },
            readChars = document.position?.let { position ->
                document.chunks.filter { it.chunkIndex <= position.chunkIndex }.sumOf {
                    if (it.chunkIndex < position.chunkIndex) it.text.length else position.charInBlock - it.blockCharOffset
                }
            } ?: 0,
            isPdf = document.isPdf,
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
            isPdf = row.isPdf,
        )
    }

    override suspend fun latest(): StoredDocument? = documents.latestId()?.let { load(it) }

    override suspend fun findByUrl(url: String): StoredDocument? = documents.idOf(url)?.let { load(it) }

    override suspend fun savePosition(id: String, position: ReadingPosition) =
        documents.setPosition(id, position.chunkIndex, position.blockId, position.charInBlock)

    override suspend fun finish(id: String) = documents.finish(id)

    override suspend fun enqueue(id: String, first: Boolean) = if (first) documents.queueFirst(id) else documents.queueLast(id)

    override suspend fun dequeue(id: String) = documents.unqueue(id)

    override suspend fun next(current: String): StoredDocument? = documents.nextId(current)?.let { load(it) }

    override suspend fun remove(id: String) = documents.setRemoved(id, true)

    override suspend fun restore(id: String) = documents.setRemoved(id, false)

    override suspend fun deleteRemoved(id: String?) {
        val removed = documents.removedIds(id)
        documents.deleteRemoved(id)
        val kept = if (id == null) documents.ids().toSet() else null
        withContext(Dispatchers.IO) { if (kept != null) pdfs.keepOnly(kept) else removed.forEach(pdfs::delete) }
    }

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
