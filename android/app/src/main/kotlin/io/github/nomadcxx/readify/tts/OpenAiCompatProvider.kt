package io.github.nomadcxx.readify.tts

import io.github.nomadcxx.readify.model.ProviderId
import io.github.nomadcxx.readify.net.EndpointPolicy
import io.github.nomadcxx.readify.net.EndpointVerdict
import io.github.nomadcxx.readify.tts.ProviderException.Kind
import java.net.Proxy
import java.net.UnknownHostException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/** Kotlin version of `src/providers/openai-compat.ts`: any server with OpenAI's `/audio/speech`. */
class OpenAiCompatProvider(
    baseUrl: String,
    apiKey: String,
    private val model: String,
    /** Listed when the server has no voice list. */
    private val voiceId: String,
    private val policy: EndpointPolicy,
    private val localNetworkGranted: () -> Boolean,
) : TtsProvider {
    override val id = ProviderId.OPENAI_COMPAT

    private val apiKey = apiKey.trim()
    private val baseUrl = baseUrl.trim().trimEnd('/')
    private val client: OkHttpClient = providerHttpClient.newBuilder()
        .dns { host -> lookUpAllowed(host) }
        // Through a proxy the name would be looked up there, out of reach of the check above.
        .apply { if (!isHttps) proxy(Proxy.NO_PROXY) }
        .build()

    private val isHttps get() = baseUrl.toHttpUrlOrNull()?.isHttps == true

    override suspend fun listVoices(): List<VoiceInfo> {
        val voices = voiceList("audio/voices").ifEmpty { voiceList("voices") }
        return voices.ifEmpty { listOf(voiceInfo(voiceId, voiceId)) }
    }

    override suspend fun synthesize(request: SynthesisRequest): SynthesisResult {
        val body = buildJsonObject {
            put("model", request.model)
            put("voice", request.voiceId)
            put("input", request.text)
            put("response_format", "mp3")
        }
        val reply = call("audio/speech") { postJson(body) }
        val type = reply.contentType?.substringBefore(';')?.trim()?.lowercase()
        val mimeType = when {
            type == null || type == "application/octet-stream" -> "audio/mpeg"
            type.startsWith("audio/") -> type
            // Often a login page or an error sent with a success status.
            else -> throw badResponse(NAME)
        }
        if (reply.body.isEmpty()) throw badResponse(NAME)
        return SynthesisResult(reply.body, mimeType, marks = emptyList(), billableChars = request.text.length)
    }

    override suspend fun testConnection(): Result<String> = connectionResult {
        ifOffered { call("models") }
        val count = listVoices().size
        "Connected ($count ${if (count == 1) "voice" else "voices"})."
    }

    private suspend fun voiceList(path: String): List<VoiceInfo> {
        val reply = ifOffered { call(path) { header("Accept", "application/json") } } ?: return emptyList()
        val list = try {
            reply.json(NAME).voices()
        } catch (_: ProviderException) {
            // Servers with a web page often answer unknown paths with it.
            return emptyList()
        }
        return list.mapNotNull { voice ->
            when (voice) {
                is JsonPrimitive -> voice.content.takeIf { voice.isString }?.let { voiceInfo(it, it) }
                is JsonObject -> {
                    val id = voice.string("id") ?: voice.string("name") ?: return@mapNotNull null
                    voiceInfo(id, voice.string("name") ?: id)
                }
                else -> null
            }
        }
    }

    private fun voiceInfo(id: String, name: String) = VoiceInfo(id, name, "en-US", listOf(model))

    /** Many servers only offer speech, so a missing list is not a failure. */
    private inline fun <T> ifOffered(block: () -> T): T? = try {
        block()
    } catch (e: ProviderException) {
        if (!e.isMissingEndpoint) throw e
        null
    }

    private suspend fun call(path: String, configure: Request.Builder.() -> Unit = {}): HttpReply {
        refusal(withContext(Dispatchers.IO) { policy.check(baseUrl) })?.let { throw it }
        val url = baseUrl.toHttpUrlOrNull() ?: throw invalidAddress()
        val request = Request.Builder().url(url.resolvePath(path)).apply(configure)
        if (apiKey.isNotEmpty()) request.key(apiKey)
        return client.send(request.build(), NAME)
    }

    /** Judges the addresses OkHttp is about to use, as a name can change after [call] checked it. */
    private fun lookUpAllowed(host: String) = policy.lookUp(host, isHttps).run {
        if (addresses.isEmpty()) throw UnknownHostException(host)
        refusal(verdict)?.let { throw it }
        addresses
    }

    private fun refusal(verdict: EndpointVerdict): ProviderException? = when (verdict) {
        EndpointVerdict.OK -> null
        EndpointVerdict.NEEDS_LOCAL_PERMISSION -> if (localNetworkGranted()) {
            null
        } else {
            ProviderException(Kind.LOCAL_NETWORK_BLOCKED, "Readify isn't allowed to reach your local network.")
        }
        EndpointVerdict.INSECURE -> ProviderException(
            Kind.BAD_REQUEST,
            "The server address in Settings must start with https, unless it is on this phone or your local network.",
        )
        EndpointVerdict.INVALID -> invalidAddress()
    }

    private fun invalidAddress() =
        ProviderException(Kind.BAD_REQUEST, "The server address in Settings is not valid or can't be found.")

    private companion object {
        const val NAME = "The speech server"
    }
}
