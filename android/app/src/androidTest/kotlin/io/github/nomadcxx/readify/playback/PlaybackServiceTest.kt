package io.github.nomadcxx.readify.playback

import android.app.Notification
import android.app.NotificationManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.nomadcxx.readify.FakeProvider
import io.github.nomadcxx.readify.ReadifyApp
import io.github.nomadcxx.readify.allowNotifications
import io.github.nomadcxx.readify.data.StoredDocument
import io.github.nomadcxx.readify.model.SpeechChunk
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
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as ReadifyApp

    @Before
    fun prepare() = allowNotifications()

    @After
    fun stop() = instrumentation.runOnMainSync { app.engine.stop() }

    private suspend fun waitFor(condition: (PlaybackState) -> Boolean) =
        withTimeout(20_000) { app.engine.state.first(condition) }

    @Test
    fun playsThroughPassagesWithANotification() = runBlocking {
        val id = "test-${UUID.randomUUID()}"
        val chunks = List(8) { SpeechChunk(it, "blk-$it", 0, 0, 0, "Passage $id $it.") }
        app.documents.save(StoredDocument(id, "Service test", chunks.joinToString("\n\n") { it.text }, chunks, null))
        withContext(Dispatchers.Main) {
            app.engine.setVoice(VoiceContext(FakeProvider(wordMs = 700), "", "", null, true, true))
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
