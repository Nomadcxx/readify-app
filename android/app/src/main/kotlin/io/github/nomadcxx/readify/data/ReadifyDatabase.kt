package io.github.nomadcxx.readify.data

import android.content.Context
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
        delete(document.id)
        insert(document.copy(lastUsed = lastUsed))
        insertText(text)
        insertPassages(passages)
    }

    @Query(
        "UPDATE documents SET positionChunk = :chunk, positionBlock = :block, positionChar = :char, " +
            "lastUsed = (SELECT MAX(lastUsed) + 1 FROM documents) WHERE id = :id",
    )
    suspend fun setPosition(id: String, chunk: Int, block: String, char: Int)

    @Query("SELECT * FROM documents WHERE id = :id")
    suspend fun find(id: String): DocumentRow?

    @Query("SELECT id FROM documents ORDER BY lastUsed DESC LIMIT 1")
    suspend fun latestId(): String?

    @Query("SELECT id FROM documents WHERE url = :url ORDER BY lastUsed DESC LIMIT 1")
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
    version = 2,
    exportSchema = false,
)
abstract class ReadifyDatabase : RoomDatabase() {
    abstract fun documents(): DocumentDao

    abstract fun audio(): AudioDao

    companion object {
        fun open(context: Context): ReadifyDatabase =
            Room.databaseBuilder(context, ReadifyDatabase::class.java, "readify.db")
                .addMigrations(AddUrl)
                .build()

        private val AddUrl = object : Migration(1, 2) {
            override fun migrate(connection: SQLiteConnection) = connection.execSQL("ALTER TABLE documents ADD COLUMN url TEXT")
        }
    }
}
