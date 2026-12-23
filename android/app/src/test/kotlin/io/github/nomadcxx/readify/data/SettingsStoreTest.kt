package io.github.nomadcxx.readify.data

import android.content.Context
import io.github.nomadcxx.readify.model.ProviderId
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class SettingsStoreTest {
    private val context = RuntimeEnvironment.getApplication()

    @Test
    fun defaultsMatchTheExtension() {
        val settings = SettingsStore(context).settings.value

        assertEquals(ProviderId.SPEECHIFY, settings.activeProvider)
        assertEquals(1f, settings.speed)
        assertEquals(VoiceSettings("harper_32", "simba-3.5", "en-US"), settings.voice(ProviderId.SPEECHIFY))
        assertEquals(VoiceSettings("alloy", "tts-1", ""), settings.voice(ProviderId.OPENAI_COMPAT))
        assertEquals(VoiceSettings("", "", ""), settings.voice(ProviderId.DEVICE))
        assertEquals("http://127.0.0.1:8004/v1", settings.openAiBaseUrl)
    }

    @Test
    fun highlightSettingsReachThePageWithTheTypeScriptNames() {
        assertEquals(
            """{"enabled":true,"autoScroll":true,"sentenceLightColor":"rgba(99, 102, 241, 0.16)",""" +
                """"wordLightColor":"rgba(79, 70, 229, 0.36)","sentenceDarkColor":"rgba(129, 140, 248, 0.22)",""" +
                """"wordDarkColor":"rgba(165, 180, 252, 0.45)","renderMode":"auto"}""",
            Json.encodeToString(HighlightSettings()),
        )
    }

    @Test
    fun changesAreSeenAtOnceAndKept() {
        val store = SettingsStore(context)
        val voice = VoiceSettings("nova", "tts-1-hd", "fr-FR")

        store.update {
            it.copy(
                activeProvider = ProviderId.OPENAI_COMPAT,
                speed = 1.5f,
                openAiBaseUrl = "http://192.168.0.2:8004/v1",
                highlight = it.highlight.copy(autoScroll = false, renderMode = RenderMode.OVERLAY),
            ).withVoice(ProviderId.OPENAI_COMPAT, voice)
        }

        val changed = store.settings.value
        assertEquals(voice, changed.voice(ProviderId.OPENAI_COMPAT))
        assertEquals("harper_32", changed.voice(ProviderId.SPEECHIFY).voiceId)
        assertEquals(changed, SettingsStore(context).settings.value)
    }

    @Test
    fun speedStaysInRange() {
        val store = SettingsStore(context)

        for ((asked, kept) in listOf(0.1f to 0.5f, 9f to 4f, Float.NaN to 1f, 0.5f to 0.5f, 4f to 4f)) {
            store.update { it.copy(speed = asked) }
            assertEquals("$asked", kept, store.settings.value.speed)
        }
    }

    @Test
    fun unreadableSettingsFallBackToTheDefaults() {
        val preferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
        preferences.edit().putString("settings", "not json").commit()
        assertEquals(Settings(), SettingsStore(context).settings.value)

        preferences.edit().putString("settings", """{"speed":9,"gone":1}""").commit()
        assertEquals(Settings(speed = 4f), SettingsStore(context).settings.value)
    }
}
