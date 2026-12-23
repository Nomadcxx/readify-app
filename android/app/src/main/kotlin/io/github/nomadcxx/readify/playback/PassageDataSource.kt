package io.github.nomadcxx.readify.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import io.github.nomadcxx.readify.tts.SynthesisResult
import java.io.IOException
import java.io.InterruptedIOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking

/** Says which passage failed, because the player reports it while still playing the one before. */
class PassageException(val index: Int, override val cause: Exception) : IOException(cause)

/** Feeds the player `readify://passage/<session>/<index>`. [resolve] may wait as long as it needs to. */
@OptIn(UnstableApi::class)
class PassageDataSource(
    private val resolve: suspend (session: Int, index: Int) -> SynthesisResult,
) : BaseDataSource(/* isNetwork = */ false) {
    private var uri: Uri? = null
    private var audio = ByteArray(0)
    private var position = 0
    private var remaining = 0

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        val (session, index) = dataSpec.uri.pathSegments.map { it.toInt() }
        audio = try {
            // The player calls this on a loading thread of its own, and interrupts it to give up.
            runBlocking { resolve(session, index) }.audio
        } catch (_: InterruptedException) {
            throw InterruptedIOException()
        } catch (e: CancellationException) {
            throw IOException("No longer needed", e)
        } catch (e: Exception) {
            throw PassageException(index, e)
        }
        uri = dataSpec.uri
        position = minOf(dataSpec.position, audio.size.toLong()).toInt()
        remaining = audio.size - position
        if (dataSpec.length != C.LENGTH_UNSET.toLong()) remaining = minOf(remaining.toLong(), dataSpec.length).toInt()
        transferStarted(dataSpec)
        return remaining.toLong()
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0) return C.RESULT_END_OF_INPUT
        val count = minOf(length, remaining)
        audio.copyInto(buffer, offset, position, position + count)
        position += count
        remaining -= count
        bytesTransferred(count)
        return count
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        audio = ByteArray(0)
        if (uri != null) {
            uri = null
            transferEnded()
        }
    }

    companion object {
        fun uri(session: Int, index: Int): Uri = Uri.parse("readify://passage/$session/$index")
    }
}
