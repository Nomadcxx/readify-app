package io.github.nomadcxx.readify.playback

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.nomadcxx.readify.ReadifyApp
import io.github.nomadcxx.readify.data.StoredDocument
import io.github.nomadcxx.readify.model.ProviderId
import io.github.nomadcxx.readify.model.SpeechChunk
import io.github.nomadcxx.readify.tts.SynthesisRequest
import io.github.nomadcxx.readify.tts.SynthesisResult
import io.github.nomadcxx.readify.tts.TtsProvider
import io.github.nomadcxx.readify.tts.VoiceInfo
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The real service, player and audio output, with silent audio from a fake provider. */
@RunWith(AndroidJUnit4::class)
class PlaybackServiceTest {
    private object SilentProvider : TtsProvider {
        override val id = ProviderId.DEVICE

        override suspend fun listVoices() = emptyList<VoiceInfo>()

        override suspend fun testConnection() = Result.success("")

        override suspend fun synthesize(request: SynthesisRequest): SynthesisResult {
            val rate = 16_000
            val size = rate * 2 * 2
            val wav = ByteBuffer.allocate(44 + size).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray()).putInt(36 + size).put("WAVEfmt ".toByteArray())
                putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
                put("data".toByteArray()).putInt(size)
            }.array()
            return SynthesisResult(wav, "audio/wav", emptyList(), 0)
        }
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as ReadifyApp

    @Before
    fun allowNotifications() {
        if (Build.VERSION.SDK_INT >= 33) {
            instrumentation.uiAutomation.grantRuntimePermission(app.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    @After
    fun stop() = instrumentation.runOnMainSync { app.engine.stop() }

    private suspend fun waitFor(condition: (PlaybackState) -> Boolean) =
        withTimeout(20_000) { app.engine.state.first(condition) }

    @Test
    fun playsThroughPassagesWithANotification() = runBlocking {
        val id = "test-${UUID.randomUUID()}"
        val chunks = List(8) { SpeechChunk(it, "blk-$it", 0, 0, 0, "Passage $id $it.") }
        app.documents.save(StoredDocument(id, "Service test", "", chunks, null))
        withContext(Dispatchers.Main) {
            app.engine.setVoice(VoiceContext(SilentProvider, "", "", null, true, true))
            app.engine.open(id)
            app.engine.play()
        }

        waitFor { it.status == PlaybackStatus.Playing }
        val notifications = app.getSystemService(NotificationManager::class.java)
        // Without a foreground service, Android silences the audio once the app is out of sight.
        withTimeout(10_000) {
            while (notifications.activeNotifications.none {
                    it.notification.flags and Notification.FLAG_FOREGROUND_SERVICE != 0
                }
            ) delay(100)
        }

        waitFor { it.position?.chunkIndex == 2 }
        withContext(Dispatchers.Main) { app.engine.pause() }
        assertEquals(PlaybackStatus.Paused, app.engine.state.value.status)
        withTimeout(5_000) { while (app.documents.load(id)?.position?.chunkIndex != 2) delay(50) }
        assertTrue(notifications.activeNotifications.isNotEmpty())
    }
}
