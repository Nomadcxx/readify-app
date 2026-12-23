package io.github.nomadcxx.readify.tts

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import io.github.nomadcxx.readify.model.ProviderId
import io.github.nomadcxx.readify.tts.ProviderException.Kind
import java.io.File
import java.util.Locale
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Speaks with the phone's own text-to-speech engine. Each call connects to the engine and shuts it
 * down again, so nothing stays bound between passages and there is nothing to close.
 */
class DeviceVoiceProvider(private val context: Context) : TtsProvider {
    override val id = ProviderId.DEVICE

    override suspend fun listVoices(): List<VoiceInfo> = withEngine { engine ->
        engine.voices.orEmpty().filter(::worksOffline)
            .map { VoiceInfo(it.name, "${it.locale.displayName} (${it.name})", it.locale.toLanguageTag(), emptyList()) }
            .sortedBy { it.name }
    }

    /** The voice decides the language. */
    override suspend fun synthesize(request: SynthesisRequest): SynthesisResult = withEngine { engine ->
        val voice = chooseVoice(engine.voices.orEmpty(), engine.defaultVoice, request.voiceId)
        if (engine.setVoice(voice) != TextToSpeech.SUCCESS) throw synthesisFailed()
        val file = File.createTempFile("device-voice", ".wav", context.cacheDir)
        try {
            engine.speakTo(file, request.text)
            val audio = file.readBytes()
            if (audio.isEmpty()) throw synthesisFailed()
            SynthesisResult(audio, "audio/wav", marks = emptyList(), billableChars = 0)
        } finally {
            // Stop first, or the engine could still be writing.
            engine.stop()
            file.delete()
        }
    }

    override suspend fun testConnection(): Result<String> = connectionResult {
        val count = listVoices().size
        if (count == 0) throw noOfflineVoice()
        "Ready ($count ${if (count == 1) "voice" else "voices"} on this phone)."
    }

    private suspend fun <T> withEngine(use: suspend (TextToSpeech) -> T): T = withContext(Dispatchers.IO) {
        val status = CompletableDeferred<Int>()
        val engine = TextToSpeech(context.applicationContext) { status.complete(it) }
        try {
            if (withTimeoutOrNull(START_TIMEOUT) { status.await() } != TextToSpeech.SUCCESS) {
                throw ProviderException(Kind.BAD_RESPONSE, "This phone's text-to-speech engine didn't start.")
            }
            use(engine)
        } finally {
            engine.shutdown()
        }
    }

    private suspend fun TextToSpeech.speakTo(file: File, text: String) {
        val finished = CompletableDeferred<Boolean>()
        setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String) = Unit

            override fun onDone(utteranceId: String) {
                finished.complete(true)
            }

            override fun onStop(utteranceId: String, interrupted: Boolean) {
                finished.complete(false)
            }

            override fun onError(utteranceId: String, errorCode: Int) {
                finished.complete(false)
            }

            @Deprecated("Android calls the version with an error code")
            override fun onError(utteranceId: String) {
                finished.complete(false)
            }
        })
        if (synthesizeToFile(text, null, file, "passage") != TextToSpeech.SUCCESS) throw synthesisFailed()
        // An engine that crashes never reports back.
        if (withTimeoutOrNull(SPEAK_TIMEOUT) { finished.await() } != true) throw synthesisFailed()
    }

    private fun synthesisFailed() =
        ProviderException(Kind.BAD_RESPONSE, "This phone's text-to-speech engine couldn't read the passage.")

    private companion object {
        val START_TIMEOUT = 15.seconds
        val SPEAK_TIMEOUT = 2.minutes
    }
}

/**
 * An empty [id] means the phone's default voice, or the nearest one that works offline. A voice the
 * user chose is never swapped for another.
 */
internal fun chooseVoice(voices: Collection<Voice>, default: Voice?, id: String): Voice {
    val offline = voices.filter(::worksOffline)
    if (id.isNotEmpty()) {
        return offline.find { it.name == id } ?: throw ProviderException(
            Kind.BAD_REQUEST,
            "That voice doesn't work offline on this phone. Choose another in Settings.",
        )
    }
    val locale = default?.locale ?: Locale.getDefault()
    return offline.find { it.name == default?.name }
        ?: offline.find { it.locale == locale }
        ?: offline.find { it.locale.language == locale.language }
        ?: offline.firstOrNull()
        ?: throw noOfflineVoice()
}

/** False for voices still to be downloaded, and for ones that send the text to a server. */
private fun worksOffline(voice: Voice) = !voice.isNetworkConnectionRequired &&
    TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in voice.features.orEmpty()

private fun noOfflineVoice() =
    ProviderException(Kind.BAD_RESPONSE, "This phone has no voice that works offline.")
