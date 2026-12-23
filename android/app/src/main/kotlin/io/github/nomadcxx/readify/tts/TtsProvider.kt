package io.github.nomadcxx.readify.tts

import io.github.nomadcxx.readify.model.ProviderId
import io.github.nomadcxx.readify.model.WordMark
import java.io.IOException

data class VoiceInfo(val id: String, val name: String, val locale: String, val models: List<String>)

data class SynthesisRequest(
    val text: String,
    val voiceId: String,
    val model: String,
    val language: String?,
    val textNormalization: Boolean = true,
    val loudnessNormalization: Boolean = true,
)

/** [marks] is empty when the provider gives no word timings. */
class SynthesisResult(
    val audio: ByteArray,
    val mimeType: String,
    val marks: List<WordMark>,
    val billableChars: Int,
)

/** The message is shown to the user and may be logged, so it never contains a key or reading text. */
class ProviderException(val kind: Kind, message: String) : IOException(message) {
    enum class Kind { AUTH, QUOTA, RATE_LIMIT, NETWORK, LOCAL_NETWORK_BLOCKED, BAD_REQUEST, BAD_RESPONSE }
}

/** Every function throws [ProviderException] on failure, except [testConnection], which returns it. */
interface TtsProvider {
    val id: ProviderId

    suspend fun listVoices(): List<VoiceInfo>

    suspend fun synthesize(request: SynthesisRequest): SynthesisResult

    /** Returns a message to show the user. */
    suspend fun testConnection(): Result<String>
}

internal inline fun connectionResult(test: () -> String): Result<String> = try {
    Result.success(test())
} catch (e: ProviderException) {
    Result.failure(e)
}
