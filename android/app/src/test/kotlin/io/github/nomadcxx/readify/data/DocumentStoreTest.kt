package io.github.nomadcxx.readify.data

import android.database.sqlite.SQLiteDatabase
import io.github.nomadcxx.readify.model.SpeechChunk
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class DocumentStoreTest {
    private val pdfs = PdfFiles(File(RuntimeEnvironment.getApplication().filesDir, "pdfs"))
    private var database = open()
    private var store: DocumentStore = RoomDocumentStore(database, pdfs)

    private fun open() = ReadifyDatabase.open(RuntimeEnvironment.getApplication())

    private fun reopen() {
        database.close()
        database = open()
        store = RoomDocumentStore(database, pdfs)
    }

    @After
    fun close() = database.close()

    private fun chunk(index: Int, text: String = "Passage $index.", page: Int? = null) =
        SpeechChunk(index, "block-$index", 0, 1, 0, text, page)

    private fun document(id: String, position: ReadingPosition? = null) =
        StoredDocument(id, "Title $id", "Passage 0. Passage 1.", listOf(chunk(0), chunk(1, page = 2)), position)

    @Test
    fun aDocumentAndItsPositionSurviveReopening() = runBlocking {
        store.save(document("a"))
        val position = ReadingPosition(chunkIndex = 1, blockId = "block-1", charInBlock = 4)
        store.savePosition("a", position)

        reopen()

        assertEquals(document("a", position), store.load("a"))
    }

    @Test
    fun savingAgainReplacesTheDocument() = runBlocking {
        store.save(document("a", ReadingPosition(1, "block-1", 4)))
        val replacement = StoredDocument("a", "New", "Only.", listOf(chunk(0, "Only.")), null)

        store.save(replacement)

        assertEquals(replacement, store.load("a"))
    }

    @Test
    fun findsTheLastArticleSavedFromAnAddress() = runBlocking {
        store.save(document("a").copy(url = "https://example.com/owls"))
        store.save(document("b").copy(url = "https://example.com/owls"))
        store.save(document("c"))

        assertEquals("b", store.findByUrl("https://example.com/owls")?.id)
        assertNull(store.findByUrl("https://example.com/bats"))
    }

    @Test
    fun keepsTextSavedByTheFirstVersion() = runBlocking {
        store.save(document("a", ReadingPosition(1, "block-1", 4)))
        database.close()
        val file = RuntimeEnvironment.getApplication().getDatabasePath("readify.db").path
        SQLiteDatabase.openDatabase(file, null, SQLiteDatabase.OPEN_READWRITE).use {
            for (column in LIBRARY_COLUMNS + "isPdf" + "url") it.execSQL("ALTER TABLE documents DROP COLUMN $column")
            it.execSQL("DROP TABLE room_master_table")
            it.version = 1
        }

        database = open()
        store = RoomDocumentStore(database, pdfs)

        assertEquals(document("a", ReadingPosition(1, "block-1", 4)), store.load("a"))
    }

    @Test
    fun articlesSavedBeforeTheListShowTheirProgress() = runBlocking {
        store.save(document("a", ReadingPosition(1, "block-1", 4)))
        store.save(document("b"))
        val before = store.library().first()
        database.close()
        val file = RuntimeEnvironment.getApplication().getDatabasePath("readify.db").path
        SQLiteDatabase.openDatabase(file, null, SQLiteDatabase.OPEN_READWRITE).use {
            for (column in LIBRARY_COLUMNS + "isPdf") it.execSQL("ALTER TABLE documents DROP COLUMN $column")
            it.execSQL("DROP TABLE room_master_table")
            it.version = 2
        }

        database = open()
        store = RoomDocumentStore(database, pdfs)

        assertEquals(before, store.library().first())
        assertEquals(listOf(0 to 20, 14 to 20), before.map { it.readChars to it.totalChars })
    }

    @Test
    fun theListFromBeforePdfsStaysAsItWas() = runBlocking {
        store.save(document("a", ReadingPosition(1, "block-1", 4)).copy(url = "https://example.com/owls"))
        store.save(document("b"))
        store.enqueue("b")
        val before = store.library().first()
        database.close()
        val file = RuntimeEnvironment.getApplication().getDatabasePath("readify.db").path
        SQLiteDatabase.openDatabase(file, null, SQLiteDatabase.OPEN_READWRITE).use {
            it.execSQL("ALTER TABLE documents DROP COLUMN isPdf")
            it.execSQL("DROP TABLE room_master_table")
            it.version = 3
        }

        database = open()
        store = RoomDocumentStore(database, pdfs)

        assertEquals(before, store.library().first())
    }

    @Test
    fun aPdfIsDeletedWithItsDocumentAndNoSooner() = runBlocking {
        val id = pdfs.add("%PDF-1.7 owls".byteInputStream())
        val file = File(pdfs.folder, "$id.pdf")
        val saved = document(id).copy(text = "", isPdf = true)
        store.save(saved)
        store.remove(id)
        assertEquals(true, file.exists())
        store.restore(id)
        store.deleteRemoved(id)
        store.deleteRemoved()
        assertEquals(true, file.exists())
        assertEquals(saved, store.load(id))
        store.remove(id)
        store.deleteRemoved(id)
        assertEquals(false, file.exists())
    }

    private suspend fun ids() = store.library().first().map { it.id }

    private suspend fun queue() = store.library().first().filter { it.queuePlace != null }.sortedBy { it.queuePlace }.map { it.id }

    @Test
    fun progressFollowsThePositionUntilTheEnd() = runBlocking {
        store.save(document("a"))
        store.savePosition("a", ReadingPosition(1, "block-1", 4))
        assertEquals(14, store.library().first().single().readChars)

        store.finish("a")
        store.library().first().single().let { assertEquals(true to 20, it.isFinished to it.readChars) }
        assertNull("it starts from the beginning next time", store.load("a")?.position)
        assertNull("nothing to go on with", store.latest())

        store.savePosition("a", ReadingPosition(0, "block-0", 3))
        store.library().first().single().let { assertEquals(false to 3, it.isFinished to it.readChars) }
    }

    @Test
    fun theQueueKeepsItsOrder() = runBlocking {
        for (id in listOf("a", "b", "c")) store.save(document(id))
        store.enqueue("a")
        store.enqueue("b")
        store.enqueue("c", first = true)
        assertEquals(listOf("c", "a", "b"), queue())
        assertEquals("a", store.next("c")?.id)

        store.save(document("a"))
        assertEquals("an article saved again keeps its place", listOf("c", "a", "b"), queue())
        store.dequeue("c")
        assertEquals("a", store.next("c")?.id)
    }

    @Test
    fun aRemovedDocumentCanComeBackUntilItIsDeleted() = runBlocking {
        for (id in listOf("a", "b")) store.save(document(id).copy(url = "https://example.com/$id"))
        store.enqueue("b")
        store.remove("b")
        assertEquals(listOf("a"), ids())
        assertEquals("a", store.latest()?.id)
        assertNull(store.next("a"))
        assertNull(store.findByUrl("https://example.com/b"))

        store.restore("b")
        assertEquals(listOf("b", "a"), ids())
        assertEquals("b", store.next("a")?.id)

        store.remove("b")
        store.deleteRemoved("a")
        assertEquals(listOf("a"), ids())
        store.deleteRemoved()
        store.restore("b")
        assertEquals(listOf("a"), ids())
        assertNull(store.load("b"))
    }

    @Test
    fun latestIsTheDocumentLastSavedOrRead() = runBlocking {
        assertNull(store.latest())
        store.save(document("a"))
        store.save(document("b"))
        assertEquals("b", store.latest()?.id)

        store.savePosition("a", ReadingPosition(0, "block-0", 0))
        assertEquals("a", store.latest()?.id)

        store.save(document("b"))
        reopen()
        assertEquals("b", store.latest()?.id)
    }

    @Test
    fun anUnknownDocumentIsNotCreatedByAPosition() = runBlocking {
        store.savePosition("missing", ReadingPosition(0, "block-0", 0))

        assertNull(store.load("missing"))
        assertNull(store.latest())
    }

    @Test
    fun aVeryLongDocumentLoads() = runBlocking {
        // Over the 2 MB that Android can read in one database row.
        val text = "Long é 😀 text. ".repeat(200_000)
        val long = StoredDocument("long", "Long", text, List(3_000) { chunk(it, "x".repeat(1_000)) }, null)

        store.save(long)

        assertEquals(long, store.load("long"))
    }

    private companion object {
        val LIBRARY_COLUMNS = listOf("totalChars", "readChars", "isFinished", "queuePlace", "isRemoved")
    }
}
