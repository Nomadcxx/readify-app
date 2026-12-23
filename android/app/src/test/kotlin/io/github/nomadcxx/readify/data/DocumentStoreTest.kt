package io.github.nomadcxx.readify.data

import android.database.sqlite.SQLiteDatabase
import io.github.nomadcxx.readify.model.SpeechChunk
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
    private var database = open()
    private var store: DocumentStore = RoomDocumentStore(database)

    private fun open() = ReadifyDatabase.open(RuntimeEnvironment.getApplication())

    private fun reopen() {
        database.close()
        database = open()
        store = RoomDocumentStore(database)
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
            it.execSQL("ALTER TABLE documents DROP COLUMN url")
            it.execSQL("DROP TABLE room_master_table")
            it.version = 1
        }

        database = open()
        store = RoomDocumentStore(database)

        assertEquals(document("a", ReadingPosition(1, "block-1", 4)), store.load("a"))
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
}
