package io.github.nomadcxx.readify

import android.app.Application
import android.content.Intent
import android.net.ConnectivityManager
import androidx.annotation.VisibleForTesting
import io.github.nomadcxx.readify.data.DocumentStore
import io.github.nomadcxx.readify.data.FileAudioCache
import io.github.nomadcxx.readify.data.KeystoreSecretStore
import io.github.nomadcxx.readify.data.PdfFiles
import io.github.nomadcxx.readify.data.ReadifyDatabase
import io.github.nomadcxx.readify.data.RoomDocumentStore
import io.github.nomadcxx.readify.data.SecretStore
import io.github.nomadcxx.readify.data.Settings
import io.github.nomadcxx.readify.data.SettingsStore
import io.github.nomadcxx.readify.model.ProviderId
import io.github.nomadcxx.readify.net.EndpointPolicy
import io.github.nomadcxx.readify.net.isLocalNetworkGranted
import io.github.nomadcxx.readify.playback.PlaybackEngine
import io.github.nomadcxx.readify.playback.PlaybackService
import io.github.nomadcxx.readify.playback.VoiceContext
import io.github.nomadcxx.readify.tts.DeviceVoiceProvider
import io.github.nomadcxx.readify.tts.OpenAiCompatProvider
import io.github.nomadcxx.readify.tts.SpeechifyProvider
import io.github.nomadcxx.readify.tts.TtsProvider
import java.io.File
import java.net.InetAddress

/** Holds the one copy of everything the screens and the playback service share. */
class ReadifyApp : Application() {
    private val database by lazy { ReadifyDatabase.open(this) }

    val documents: DocumentStore by lazy { RoomDocumentStore(database, pdfs) }
    val pdfs by lazy { PdfFiles(File(filesDir, "pdfs")) }
    val audioCache by lazy { FileAudioCache(database, File(cacheDir, "audio")) }
    val secrets: SecretStore by lazy { KeystoreSecretStore(this) }
    val settings by lazy { SettingsStore(this) }

    val engine by lazy {
        PlaybackEngine(
            context = this,
            documents = documents,
            cache = audioCache,
            startService = { startService(Intent(this, PlaybackService::class.java)) },
            isOnline = { getSystemService(ConnectivityManager::class.java).activeNetwork != null },
        )
    }

    val endpointPolicy = EndpointPolicy { InetAddress.getAllByName(it).toList() }

    /** Replaces every provider in device tests, which must never reach a real one. */
    @VisibleForTesting
    var testProvider: TtsProvider? = null

    /** Answers for web sites in device tests: the page at an address, or null to really ask for it. */
    @VisibleForTesting
    var testPage: ((String) -> String?)? = null

    private var lastVoice: Pair<Any, VoiceContext>? = null

    /** The voice chosen in [settings]. The same object as last time if nothing changed, so playback is left alone. */
    suspend fun voice(): VoiceContext {
        val settings = this.settings.settings.value
        val id = settings.activeProvider
        val chosen = settings.voice(id)
        val key = secrets.get(id).orEmpty()
        val address = settings.openAiBaseUrl.takeIf { id == ProviderId.OPENAI_COMPAT }
        val identity = listOf(id, chosen.copy(name = ""), key, address, testProvider)
        lastVoice?.let { (before, voice) -> if (before == identity) return voice }
        return VoiceContext(
            provider(settings, key), chosen.voiceId, chosen.model, chosen.language.ifBlank { null },
            textNormalization = true, loudnessNormalization = true,
        ).also { lastVoice = identity to it }
    }

    fun provider(settings: Settings, key: String): TtsProvider {
        val id = settings.activeProvider
        val chosen = settings.voice(id)
        return testProvider ?: when (id) {
            ProviderId.SPEECHIFY -> SpeechifyProvider(key)
            ProviderId.OPENAI_COMPAT -> OpenAiCompatProvider(
                settings.openAiBaseUrl, key, chosen.model, chosen.voiceId, endpointPolicy,
            ) { isLocalNetworkGranted(this) }
            ProviderId.DEVICE -> DeviceVoiceProvider(this)
        }
    }
}
