package io.github.nomadcxx.readify.data

import android.content.Context
import io.github.nomadcxx.readify.model.ProviderId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

@Serializable
enum class RenderMode {
    @SerialName("auto") AUTO,
    @SerialName("overlay") OVERLAY,
}

/** Sent to the reader page, which requires every field, so defaults are written out too. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class HighlightSettings(
    @EncodeDefault val enabled: Boolean = true,
    @EncodeDefault val autoScroll: Boolean = true,
    @EncodeDefault val sentenceLightColor: String = "rgba(99, 102, 241, 0.16)",
    @EncodeDefault val wordLightColor: String = "rgba(79, 70, 229, 0.36)",
    @EncodeDefault val sentenceDarkColor: String = "rgba(129, 140, 248, 0.22)",
    @EncodeDefault val wordDarkColor: String = "rgba(165, 180, 252, 0.45)",
    @EncodeDefault val renderMode: RenderMode = RenderMode.AUTO,
)

/** An empty [language] lets the provider decide. */
@Serializable
data class VoiceSettings(val voiceId: String, val model: String, val language: String, val name: String = "")

/** API keys are not here: they belong in [SecretStore]. */
@Serializable
data class Settings(
    val activeProvider: ProviderId = ProviderId.SPEECHIFY,
    val speed: Float = 1f,
    val openAiBaseUrl: String = "http://127.0.0.1:8004/v1",
    val highlight: HighlightSettings = HighlightSettings(),
    val blockAds: Boolean = true,
    private val voices: Map<ProviderId, VoiceSettings> = emptyMap(),
) {
    fun voice(provider: ProviderId): VoiceSettings = voices[provider] ?: when (provider) {
        ProviderId.SPEECHIFY -> VoiceSettings("harper_32", "simba-3.5", "en-US")
        ProviderId.OPENAI_COMPAT -> VoiceSettings("alloy", "tts-1", "")
        ProviderId.DEVICE -> VoiceSettings("", "", "")
    }

    fun withVoice(provider: ProviderId, voice: VoiceSettings) = copy(voices = voices + (provider to voice))
}

class SettingsStore(context: Context) {
    private val preferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val current = MutableStateFlow(read())

    val settings: StateFlow<Settings> = current.asStateFlow()

    @Synchronized
    fun update(change: (Settings) -> Settings) {
        val changed = withSpeedInRange(change(current.value))
        preferences.edit().putString(KEY, json.encodeToString(changed)).apply()
        current.value = changed
    }

    private fun read(): Settings {
        val saved = preferences.getString(KEY, null) ?: return Settings()
        return try {
            withSpeedInRange(json.decodeFromString<Settings>(saved))
        } catch (_: SerializationException) {
            Settings()
        }
    }

    private fun withSpeedInRange(settings: Settings) =
        settings.copy(speed = if (settings.speed.isNaN()) 1f else settings.speed.coerceIn(0.5f, 4f))

    private companion object {
        const val KEY = "settings"
        val json = Json {
            ignoreUnknownKeys = true
            coerceInputValues = true
        }
    }
}
