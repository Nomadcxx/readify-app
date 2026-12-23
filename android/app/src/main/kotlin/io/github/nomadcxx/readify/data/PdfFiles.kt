package io.github.nomadcxx.readify.data

import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.DigestInputStream
import java.security.MessageDigest

class NotAPdfException : IOException("Not a PDF")

class PdfTooLargeException : IOException("Too large")

/** Readify's own copies, so a PDF can still be read after its original has moved or gone. */
class PdfFiles(val folder: File, private val maxBytes: Long = MAX_BYTES) {
    /** Copies a PDF and returns its ID, which is the same each time for the same file. */
    fun add(source: InputStream): String {
        folder.mkdirs()
        val copy = File.createTempFile("copy", null, folder)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            copy.outputStream().use { output ->
                val input = DigestInputStream(source, digest)
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    if (total > maxBytes) throw PdfTooLargeException()
                    output.write(buffer, 0, count)
                }
            }
            if (!isPdf(copy)) throw NotAPdfException()
            val id = digest.digest().joinToString("") { "%02x".format(it) }
            if (!copy.renameTo(file(id))) throw IOException("Could not keep the PDF")
            return id
        } finally {
            copy.delete()
        }
    }

    fun delete(id: String) {
        file(id).delete()
    }

    /** Deletes what no document uses, such as a copy that was cut short. */
    fun keepOnly(ids: Set<String>) {
        folder.listFiles()?.filter { it.nameWithoutExtension !in ids }?.forEach { it.delete() }
    }

    private fun file(id: String) = File(folder, "$id.pdf")

    /** Some files have a little of something else in front. */
    private fun isPdf(file: File): Boolean {
        val start = ByteArray(minOf(file.length(), 1024L).toInt())
        DataInputStream(file.inputStream()).use { it.readFully(start) }
        return "%PDF-" in String(start, Charsets.ISO_8859_1)
    }

    private companion object {
        const val MAX_BYTES = 200L * 1024 * 1024
    }
}
