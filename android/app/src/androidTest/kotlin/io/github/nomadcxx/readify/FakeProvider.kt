package io.github.nomadcxx.readify

import android.Manifest
import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import io.github.nomadcxx.readify.model.ProviderId
import io.github.nomadcxx.readify.model.WordMark
import io.github.nomadcxx.readify.tts.SynthesisRequest
import io.github.nomadcxx.readify.tts.SynthesisResult
import io.github.nomadcxx.readify.tts.TtsProvider
import io.github.nomadcxx.readify.tts.VoiceInfo
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger

/** Silent audio, [wordMs] for each word, with word timings. */
class FakeProvider(private val wordMs: Int) : TtsProvider {
    val requests = AtomicInteger()

    override val id = ProviderId.SPEECHIFY

    override suspend fun listVoices() =
        listOf(VoiceInfo("harper_32", "Harper", "en-US", emptyList()), VoiceInfo("oliver_32", "Oliver", "en-GB", emptyList()))

    override suspend fun testConnection() = Result.success("Connected")

    override suspend fun synthesize(request: SynthesisRequest): SynthesisResult {
        requests.incrementAndGet()
        val marks = Regex("\\S+").findAll(request.text).mapIndexed { i, word ->
            WordMark(word.range.first, word.range.last + 1, i * wordMs.toLong(), (i + 1) * wordMs.toLong(), word.value)
        }.toList()
        return SynthesisResult(silence(marks.size * wordMs), "audio/wav", marks, 0)
    }

    private fun silence(ms: Int): ByteArray {
        val size = RATE / 1000 * ms * 2
        return ByteBuffer.allocate(44 + size).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()).putInt(36 + size).put("WAVEfmt ".toByteArray())
            putInt(16).putShort(1).putShort(1).putInt(RATE).putInt(RATE * 2).putShort(2).putShort(16)
            put("data".toByteArray()).putInt(size)
        }.array()
    }

    private companion object {
        const val RATE = 16_000
    }
}

fun allowNotifications() {
    if (Build.VERSION.SDK_INT < 33) return
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    instrumentation.uiAutomation.grantRuntimePermission(
        instrumentation.targetContext.packageName,
        Manifest.permission.POST_NOTIFICATIONS,
    )
}
