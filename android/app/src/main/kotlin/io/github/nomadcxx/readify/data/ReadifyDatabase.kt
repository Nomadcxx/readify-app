package io.github.nomadcxx.readify.data

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import kotlinx.coroutines.flow.Flow

/** [lastUsed] is a counter rather than a time, so changing the phone's clock cannot reorder documents. */
@Entity(tableName = "documents")
data class DocumentRow(
    @PrimaryKey val id: String,
    val title: String,
    val positionChunk: Int?,
    val positionBlock: String?,
    val positionChar: Int?,
    val lastUsed: Long,
    val url: String? = null,
    @ColumnInfo(defaultValue = "0") val totalChars: Int = 0,
    @ColumnInfo(defaultValue = "0") val readChars: Int = 0,
    @ColumnInfo(defaultValue = "0") val isFinished: Boolean = false,
    /** Its place in "Up next", lowest first. Null if it is not waiting there. */
    val queuePlace: Long? = null,
    /** Hidden while the user can still undo, then deleted. */
    @ColumnInfo(defaultValue = "0") val isRemoved: Boolean = false,
    /** The file itself is in [PdfFiles], and there is no text. */
    @ColumnInfo(defaultValue = "0") val isPdf: Boolean = false,
)

/** The text in pieces, because Android cannot read a row over about 2 MB. */
@Entity(
    tableName = "document_text",
    primaryKeys = ["documentId", "part"],
    foreignKeys = [
        ForeignKey(
            entity = DocumentRow::class,
            parentColumns = ["id"],
            childColumns = ["documentId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class TextRow(val documentId: String, val part: Int, val text: String)

@Entity(
    tableName = "passages",
    primaryKeys = ["documentId", "chunkIndex"],
    foreignKeys = [
        ForeignKey(
            entity = DocumentRow::class,
            parentColumns = ["id"],
            childColumns = ["documentId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class PassageRow(
    val documentId: String,
    val chunkIndex: Int,
    val blockId: String,
    val sentenceStartIndex: Int,
    val sentenceEndIndex: Int,
    val blockCharOffset: Int,
    val text: String,
    val pageNumber: Int?,
)

/** Describes one file in the audio folder, which is named [keyHash]. */
@Entity(tableName = "audio")
data class AudioRow(
    @PrimaryKey val keyHash: String,
    val mimeType: String,
    val marks: String,
    val byteLength: Long,
    val lastUsed: Long,
)

@Dao
interface DocumentDao {
    @Query("SELECT IFNULL(MAX(lastUsed), 0) + 1 FROM documents")
    suspend fun nextUse(): Long

    @Query("DELETE FROM documents WHERE id = :id")
    suspend fun delete(id: String)

    @Insert
    suspend fun insert(document: DocumentRow)

    @Insert
    suspend fun insertText(parts: List<TextRow>)

    @Insert
    suspend fun insertPassages(passages: List<PassageRow>)

    @Transaction
    suspend fun replace(document: DocumentRow, text: List<TextRow>, passages: List<PassageRow>) {
        val lastUsed = nextUse()
        val queuePlace = find(document.id)?.queuePlace
        delete(document.id)
        insert(document.copy(lastUsed = lastUsed, queuePlace = queuePlace))
        insertText(text)
        insertPassages(passages)
    }

    @Query(
        "UPDATE documents SET positionChunk = :chunk, positionBlock = :block, positionChar = :char, isFinished = 0, " +
            "readChars = (SELECT IFNULL(SUM(CASE WHEN chunkIndex < :chunk THEN LENGTH(text) ELSE :char - blockCharOffset END), 0) " +
            "FROM passages WHERE documentId = :id AND chunkIndex <= :chunk), " +
            "lastUsed = (SELECT MAX(lastUsed) + 1 FROM documents) WHERE id = :id",
    )
    suspend fun setPosition(id: String, chunk: Int, block: String, char: Int)

    /** Listening again starts from the beginning. */
    @Query(
        "UPDATE documents SET positionChunk = NULL, positionBlock = NULL, positionChar = NULL, " +
            "isFinished = 1, readChars = totalChars WHERE id = :id",
    )
    suspend fun finish(id: String)

    @Query("SELECT * FROM documents WHERE isRemoved = 0 ORDER BY lastUsed DESC")
    fun all(): Flow<List<DocumentRow>>

    @Query("UPDATE documents SET queuePlace = (SELECT IFNULL(MAX(queuePlace), 0) + 1 FROM documents) WHERE id = :id")
    suspend fun queueLast(id: String)

    @Query("UPDATE documents SET queuePlace = (SELECT IFNULL(MIN(queuePlace), 0) - 1 FROM documents) WHERE id = :id")
    suspend fun queueFirst(id: String)

    @Query("UPDATE documents SET queuePlace = NULL WHERE id = :id")
    suspend fun unqueue(id: String)

    @Query("SELECT id FROM documents WHERE queuePlace IS NOT NULL AND isRemoved = 0 AND id != :current ORDER BY queuePlace LIMIT 1")
    suspend fun nextId(current: String): String?

    @Query("UPDATE documents SET isRemoved = :isRemoved WHERE id = :id")
    suspend fun setRemoved(id: String, isRemoved: Boolean)

    @Query("SELECT id FROM documents WHERE isRemoved = 1 AND id = IFNULL(:id, id)")
    suspend fun removedIds(id: String?): List<String>

    @Query("SELECT id FROM documents")
    suspend fun ids(): List<String>

    @Query("DELETE FROM documents WHERE isRemoved = 1 AND id = IFNULL(:id, id)")
    suspend fun deleteRemoved(id: String?)

    @Query("SELECT * FROM documents WHERE id = :id")
    suspend fun find(id: String): DocumentRow?

    @Query("SELECT id FROM documents WHERE isRemoved = 0 AND isFinished = 0 ORDER BY lastUsed DESC LIMIT 1")
    suspend fun latestId(): String?

    @Query("SELECT id FROM documents WHERE url = :url AND isRemoved = 0 ORDER BY lastUsed DESC LIMIT 1")
    suspend fun idOf(url: String): String?

    @Query("SELECT text FROM document_text WHERE documentId = :id ORDER BY part")
    suspend fun text(id: String): List<String>

    @Query("SELECT * FROM passages WHERE documentId = :id ORDER BY chunkIndex")
    suspend fun passages(id: String): List<PassageRow>

    @Transaction
    suspend fun load(id: String): LoadedDocument? =
        find(id)?.let { LoadedDocument(it, text(id), passages(id)) }
}

class LoadedDocument(val row: DocumentRow, val text: List<String>, val passages: List<PassageRow>)

@Dao
interface AudioDao {
    @Query("SELECT IFNULL(MAX(lastUsed), 0) + 1 FROM audio")
    suspend fun nextUse(): Long

    @Insert
    suspend fun insert(row: AudioRow)

    @Query("SELECT * FROM audio WHERE keyHash = :keyHash")
    suspend fun find(keyHash: String): AudioRow?

    @Query("UPDATE audio SET lastUsed = (SELECT MAX(lastUsed) + 1 FROM audio) WHERE keyHash = :keyHash")
    suspend fun touch(keyHash: String)

    @Query("SELECT keyHash, byteLength FROM audio ORDER BY lastUsed")
    suspend fun oldestFirst(): List<AudioSize>

    @Query("DELETE FROM audio WHERE keyHash = :keyHash")
    suspend fun delete(keyHash: String)

    @Query("DELETE FROM audio")
    suspend fun deleteAll()
}

data class AudioSize(val keyHash: String, val byteLength: Long)

@Database(
    entities = [DocumentRow::class, TextRow::class, PassageRow::class, AudioRow::class],
    version = 4,
    exportSchema = false,
)
abstract class ReadifyDatabase : RoomDatabase() {
    abstract fun documents(): DocumentDao

    abstract fun audio(): AudioDao

    companion object {
        fun open(context: Context): ReadifyDatabase =
            Room.databaseBuilder(context, ReadifyDatabase::class.java, "readify.db")
                .addMigrations(AddUrl, AddLibrary, AddPdf)
                .build()

        private val AddUrl = object : Migration(1, 2) {
            override fun migrate(connection: SQLiteConnection) = connection.execSQL("ALTER TABLE documents ADD COLUMN url TEXT")
        }

        private val AddPdf = object : Migration(3, 4) {
            override fun migrate(connection: SQLiteConnection) =
                connection.execSQL("ALTER TABLE documents ADD COLUMN isPdf INTEGER NOT NULL DEFAULT 0")
        }

        private val AddLibrary = object : Migration(2, 3) {
            override fun migrate(connection: SQLiteConnection) {
                for (column in listOf("totalChars", "readChars", "isFinished", "isRemoved")) {
                    connection.execSQL("ALTER TABLE documents ADD COLUMN $column INTEGER NOT NULL DEFAULT 0")
                }
                connection.execSQL("ALTER TABLE documents ADD COLUMN queuePlace INTEGER")
                connection.execSQL(
                    "UPDATE documents SET totalChars = " +
                        "(SELECT IFNULL(SUM(LENGTH(text)), 0) FROM passages WHERE documentId = documents.id)",
                )
                connection.execSQL(
                    "UPDATE documents SET readChars = (SELECT IFNULL(SUM(CASE WHEN chunkIndex < positionChunk " +
                        "THEN LENGTH(text) ELSE positionChar - blockCharOffset END), 0) FROM passages " +
                        "WHERE documentId = documents.id AND chunkIndex <= positionChunk)",
                )
            }
        }
    }
}
