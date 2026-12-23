package io.github.nomadcxx.readify.tts

import android.media.MediaPlayer
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.nomadcxx.readify.tts.ProviderException.Kind
import java.io.File
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DeviceVoiceProviderTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val provider = DeviceVoiceProvider(context)

    private fun request(voiceId: String, text: String = "Hello from Readify.") =
        SynthesisRequest(text = text, voiceId = voiceId, model = "", language = null)

    private fun durationMs(audio: ByteArray): Int {
        val file = File.createTempFile("played", ".wav", context.cacheDir)
        val player = MediaPlayer()
        try {
            file.writeBytes(audio)
            player.setDataSource(file.path)
            player.prepare()
            return player.duration
        } finally {
            player.release()
            file.delete()
        }
    }

    private fun assertNoFilesLeft() = assertEquals(emptyList<String>(), context.cacheDir.list().orEmpty().filter { it.endsWith(".wav") })

    @Test
    fun speaksWithAListedVoice() = runBlocking {
        val voice = provider.listVoices().first { it.locale.startsWith("en") }

        val result = provider.synthesize(request(voice.id))

        assertTrue(durationMs(result.audio) > 0)
        assertEquals("audio/wav", result.mimeType)
        assertEquals(0, result.billableChars)
        assertTrue(result.marks.isEmpty())
        assertNoFilesLeft()
    }

    @Test
    fun speaksWithThePhonesDefaultVoice() = runBlocking {
        assertTrue(durationMs(provider.synthesize(request("")).audio) > 0)
    }

    @Test
    fun reportsAVoiceThatIsNotInstalled() = runBlocking {
        try {
            provider.synthesize(request("no-such-voice"))
            fail("Expected an error")
        } catch (e: ProviderException) {
            assertEquals(Kind.BAD_REQUEST, e.kind)
        }
    }

    private fun voice(name: String, locale: Locale, online: Boolean = false, features: Set<String> = emptySet()) =
        Voice(name, locale, Voice.QUALITY_NORMAL, Voice.LATENCY_NORMAL, online, features)

    private val british = voice("british", Locale.UK)
    private val american = voice("american", Locale.US)
    private val french = voice("french", Locale.FRANCE)
    private val online = voice("online", Locale.US, online = true)
    private val notInstalled = voice("missing", Locale.US, features = setOf(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED))

    @Test
    fun defaultVoiceIsUsedOnlyIfItWorksOffline() {
        val all = listOf(french, british, online, notInstalled, american)

        assertEquals(french, chooseVoice(all, french, ""))
        assertEquals("same locale first", american, chooseVoice(all, online, ""))
        assertEquals("not installed", american, chooseVoice(all, notInstalled, ""))
        assertEquals("then same language", british, chooseVoice(all - american, online, ""))
        assertEquals("then any", french, chooseVoice(listOf(online, french), online, ""))
        assertTrue(chooseVoice(all, null, "") in listOf(french, british, american))
    }

    @Test
    fun aChosenVoiceIsNeverSwapped() {
        val all = listOf(british, online, notInstalled)

        assertEquals(british, chooseVoice(all, online, "british"))
        for (id in listOf("online", "missing", "unknown")) {
            val error = assertThrows(ProviderException::class.java) { chooseVoice(all, british, id) }
            assertEquals(id, Kind.BAD_REQUEST, error.kind)
        }
    }

    @Test
    fun havingNoOfflineVoiceIsAnError() {
        val error = assertThrows(ProviderException::class.java) { chooseVoice(listOf(online, notInstalled), online, "") }

        assertEquals("This phone has no voice that works offline.", error.message)
    }

    @Test
    fun cancellingLeavesNoFileAndTheNextRequestWorks() = runBlocking {
        val job = launch { provider.synthesize(request("", "A long sentence to read. ".repeat(100))) }
        delay(700)
        job.cancel()
        job.join()

        assertTrue(job.isCancelled)
        assertNoFilesLeft()
        assertTrue(durationMs(provider.synthesize(request("")).audio) > 0)
    }

    @Test
    fun testsTheConnection() = runBlocking {
        assertTrue(provider.testConnection().getOrThrow().contains("voice"))
    }
}
