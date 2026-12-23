package io.github.nomadcxx.readify.data

import io.github.nomadcxx.readify.model.ProviderId
import io.github.nomadcxx.readify.model.WordMark
import io.github.nomadcxx.readify.tts.SynthesisResult
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/** Everything that changes how a passage sounds. No language and an empty one are the same. */
data class CacheKey(
    val provider: ProviderId,
    val model: String,
    val voiceId: String,
    val language: String?,
    val textNormalization: Boolean,
    val loudnessNormalization: Boolean,
    val text: String,
)

interface AudioCache {
    /** A hit reports no billable characters, because nothing is paid for again. */
    suspend fun get(key: CacheKey): SynthesisResult?

    suspend fun put(key: CacheKey, value: SynthesisResult)

    suspend fun clear()
}

/**
 * Keeps audio in files and describes each one in a database row. Android may delete the files at any
 * time. Only one instance may use a folder at once.
 */
class FileAudioCache(
    database: ReadifyDatabase,
    private val directory: File,
    private val maxBytes: Long = MAX_BYTES,
    private val maxEntries: Int = MAX_ENTRIES,
) : AudioCache {
    private val rows = database.audio()
    private val mutex = Mutex()
    private var leftoversRemoved = false

    override suspend fun get(key: CacheKey): SynthesisResult? = exclusively {
        val name = hash(key)
        val row = rows.find(name) ?: return@exclusively null
        val audio = try {
            File(directory, name).readBytes().takeIf { it.size.toLong() == row.byteLength }
        } catch (_: IOException) {
            null
        }
        if (audio == null) {
            remove(name)
            return@exclusively null
        }
        rows.touch(name)
        SynthesisResult(audio, row.mimeType, Json.decodeFromString<List<WordMark>>(row.marks), billableChars = 0)
    }

    override suspend fun put(key: CacheKey, value: SynthesisResult) = exclusively {
        val name = hash(key)
        // The row goes first, so it can never describe a file that has since been replaced.
        rows.delete(name)
        val file = File(directory, name)
        if (value.audio.size > maxBytes) {
            file.delete()
            return@exclusively
        }
        directory.mkdirs()
        val temporary = File.createTempFile("put", ".tmp", directory)
        try {
            temporary.writeBytes(value.audio)
            Files.move(temporary.toPath(), file.toPath(), ATOMIC_MOVE)
            rows.insert(
                AudioRow(
                    keyHash = name,
                    mimeType = value.mimeType,
                    marks = Json.encodeToString(value.marks),
                    byteLength = value.audio.size.toLong(),
                    lastUsed = rows.nextUse(),
                ),
            )
        } catch (e: Exception) {
            temporary.delete()
            file.delete()
            throw e
        }
        evict()
    }

    override suspend fun clear() = exclusively {
        rows.deleteAll()
        directory.listFiles()?.forEach { it.delete() }
        Unit
    }

    /** Finishes what it starts even if the caller is cancelled, so files and rows stay in step. */
    private suspend fun <T> exclusively(block: suspend () -> T): T =
        withContext(Dispatchers.IO + NonCancellable) {
            mutex.withLock {
                if (!leftoversRemoved) {
                    val known = rows.oldestFirst().mapTo(HashSet()) { it.keyHash }
                    directory.listFiles()?.forEach { if (it.name !in known) it.delete() }
                    leftoversRemoved = true
                }
                block()
            }
        }

    private suspend fun evict() {
        val entries = rows.oldestFirst()
        var count = entries.size
        var bytes = entries.sumOf { it.byteLength }
        for (entry in entries) {
            if (count <= maxEntries && bytes <= maxBytes) break
            remove(entry.keyHash)
            count--
            bytes -= entry.byteLength
        }
    }

    private suspend fun remove(name: String) {
        rows.delete(name)
        File(directory, name).delete()
    }

    /** Writes each length before its text, so that fields cannot run into each other. */
    private fun hash(key: CacheKey): String {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            for (field in listOf(key.provider.name, key.model, key.voiceId, key.language.orEmpty(), key.text)) {
                out.writeInt(field.length)
                out.writeChars(field)
            }
            out.writeBoolean(key.textNormalization)
            out.writeBoolean(key.loudnessNormalization)
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }
    }

    companion object {
        const val MAX_BYTES = 150L * 1024 * 1024
        const val MAX_ENTRIES = 500
    }
}
