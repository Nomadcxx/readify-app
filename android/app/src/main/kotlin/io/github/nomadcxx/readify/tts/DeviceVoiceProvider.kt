package io.github.nomadcxx.readify.tts

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import io.github.nomadcxx.readify.model.ProviderId
import io.github.nomadcxx.readify.tts.ProviderException.Kind
import java.io.File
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
        engine.usableVoices()
            .map { VoiceInfo(it.name, "${it.locale.displayName} (${it.name})", it.locale.toLanguageTag(), emptyList()) }
            .sortedBy { it.name }
    }

    /** An empty voice ID means the phone's default voice. The voice decides the language. */
    override suspend fun synthesize(request: SynthesisRequest): SynthesisResult = withEngine { engine ->
        if (request.voiceId.isNotEmpty()) {
            val voice = engine.usableVoices().find { it.name == request.voiceId }
            if (voice == null || engine.setVoice(voice) != TextToSpeech.SUCCESS) {
                throw ProviderException(Kind.BAD_REQUEST, "That voice isn't installed on this phone. Choose another in Settings.")
            }
        }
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
        if (count == 0) throw ProviderException(Kind.BAD_RESPONSE, "This phone has no voices installed.")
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

    /** Leaves out voices still to be downloaded, and ones that send the text to a server. */
    private fun TextToSpeech.usableVoices(): List<Voice> = voices.orEmpty().filter {
        !it.isNetworkConnectionRequired && TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty()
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
