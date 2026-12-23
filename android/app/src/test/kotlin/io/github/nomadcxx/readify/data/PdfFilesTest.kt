package io.github.nomadcxx.readify.data

import java.io.File
import java.io.IOException
import java.io.InputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PdfFilesTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val folder by lazy { File(temporary.root, "pdfs") }
    private val files by lazy { PdfFiles(folder, maxBytes = 100_000) }

    private fun pdf(text: String) = "%PDF-1.7\n$text".toByteArray()

    private fun names() = folder.list()!!.toSet()

    @Test
    fun theSameFileIsKeptOnce() {
        val id = files.add(pdf("owls").inputStream())
        assertEquals(id, files.add(pdf("owls").inputStream()))
        assertNotEquals(id, files.add(pdf("bats").inputStream()))
        assertEquals(2, names().size)
        assertArrayEquals(pdf("owls"), File(folder, "$id.pdf").readBytes())
        // The page is told this name, and accepts nothing else.
        assertTrue(Regex("[\\w-]+").matches(id))
    }

    @Test
    fun leavesNothingBehindOfAFileItRefuses() {
        assertThrows(NotAPdfException::class.java) { files.add("<html>Sign in</html>".byteInputStream()) }
        assertThrows(NotAPdfException::class.java) { files.add(ByteArray(0).inputStream()) }
        assertThrows(PdfTooLargeException::class.java) { files.add(pdf("x".repeat(100_000)).inputStream()) }
        val cutShort = object : InputStream() {
            override fun read(): Int = throw IOException("Gone")
        }
        assertThrows(IOException::class.java) { files.add(cutShort) }
        assertEquals(emptySet<String>(), names())
    }

    @Test
    fun deletesWhatNoDocumentUses() {
        val owls = files.add(pdf("owls").inputStream())
        val bats = files.add(pdf("bats").inputStream())
        val moths = files.add(pdf("moths").inputStream())
        File(folder, "copy123.tmp").writeText("cut short")
        files.delete(bats)
        files.keepOnly(setOf(owls))
        assertEquals(setOf("$owls.pdf"), names())
        assertTrue(!File(folder, "$moths.pdf").exists())
    }
}
