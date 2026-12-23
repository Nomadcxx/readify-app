package io.github.nomadcxx.readify.tts

import io.github.nomadcxx.readify.model.ProviderId
import io.github.nomadcxx.readify.model.WordMark
import io.github.nomadcxx.readify.tts.ProviderException.Kind
import java.text.Collator
import java.util.Base64
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request

/** Kotlin version of `src/providers/speechify.ts`. [baseUrl] changes only in tests. */
class SpeechifyProvider(
    apiKey: String,
    private val baseUrl: String = "https://api.speechify.ai",
) : TtsProvider {
    override val id = ProviderId.SPEECHIFY

    private val apiKey = apiKey.trim()

    override suspend fun listVoices(): List<VoiceInfo> {
        val voices = LinkedHashMap<String, JsonObject>()
        var cursor: String? = null
        for (page in 1..MAX_VOICE_PAGES) {
            val reply = voicePage(cursor)
            for (voice in reply.voices().filterIsInstance<JsonObject>()) {
                voice.string("id")?.let { voices.putIfAbsent(it, voice) }
            }
            cursor = nextCursor(reply) ?: break
        }
        return voices.values
            .sortedWith(
                compareBy<JsonObject> { it.string("type") != "personal" }
                    .thenBy { it.number("staff_pick_rank") ?: Double.MAX_VALUE }
                    .thenBy(Collator.getInstance()) { it.displayName() },
            )
            .map(::voiceInfo)
    }

    override suspend fun synthesize(request: SynthesisRequest): SynthesisResult {
        val body = buildJsonObject {
            put("input", request.text)
            put("voice_id", request.voiceId)
            put("model", request.model)
            put("audio_format", "mp3")
            putJsonObject("options") {
                put("text_normalization", request.textNormalization)
                put("loudness_normalization", request.loudnessNormalization)
            }
            request.language?.trim()?.ifEmpty { null }?.let { put("language", it) }
        }
        val reply = call(url("v1/audio/speech")) { postJson(body) } as? JsonObject ?: throw badResponse(NAME)
        return SynthesisResult(
            audio = decodeAudio(reply.string("audio_data")),
            mimeType = when (reply.string("audio_format")) {
                "ogg" -> "audio/ogg"
                "wav" -> "audio/wav"
                else -> "audio/mpeg"
            },
            marks = wordMarks(reply["speech_marks"]),
            billableChars = reply.number("billable_characters_count")?.roundToInt() ?: request.text.length,
        )
    }

    override suspend fun testConnection(): Result<String> = connectionResult {
        val reply = voicePage(cursor = null)
        val more = if (nextCursor(reply) != null) "+" else ""
        "Connected to $NAME (${reply.voices().size}$more voices available)."
    }

    private fun url(path: String): HttpUrl = baseUrl.toHttpUrl().resolvePath(path)

    private suspend fun voicePage(cursor: String?): JsonElement {
        val url = url("v1/voices").newBuilder()
        if (cursor != null) url.addQueryParameter("cursor", cursor)
        return call(url.build())
    }

    private suspend fun call(url: HttpUrl, configure: Request.Builder.() -> Unit = {}): JsonElement {
        if (apiKey.isEmpty()) throw ProviderException(Kind.AUTH, "There is no $NAME key. Add one in Settings.")
        val request = Request.Builder().url(url).header("Accept", "application/json").key(apiKey).apply(configure)
        return providerHttpClient.send(request.build(), NAME).json(NAME)
    }

    private fun decodeAudio(encoded: String?): ByteArray = try {
        Base64.getDecoder().decode(encoded ?: throw badResponse(NAME))
    } catch (_: IllegalArgumentException) {
        throw badResponse(NAME)
    }

    private companion object {
        const val NAME = "Speechify AI"
        const val DEFAULT_MODEL = "simba-3.5"

        /** Stops a server that always reports another page. */
        const val MAX_VOICE_PAGES = 40
    }

    private fun nextCursor(page: JsonElement): String? {
        val hasMore = ((page as? JsonObject)?.get("has_more") as? JsonPrimitive)?.booleanOrNull == true
        return if (hasMore) page.string("next_cursor") else null
    }

    private fun JsonObject.displayName() = string("display_name") ?: string("id").orEmpty()

    private fun voiceInfo(voice: JsonObject) = VoiceInfo(
        id = voice.string("id").orEmpty(),
        name = voice.displayName(),
        locale = voice.string("locale") ?: "en-US",
        models = (voice["models"] as? JsonArray).orEmpty()
            .mapNotNull { (it as? JsonObject)?.string("name") }
            .ifEmpty { listOf(DEFAULT_MODEL) },
    )

    /** Collects the words from `speech_marks`, which nests them in sentences to any depth. */
    private fun wordMarks(root: JsonElement?): List<WordMark> {
        val marks = mutableListOf<WordMark>()
        fun visit(node: JsonElement) {
            if (node is JsonArray) return node.forEach(::visit)
            if (node !is JsonObject) return
            val children = (node["chunks"] ?: node["nested_chunks"]) as? JsonArray
            if (node.string("type") == "word" || children.isNullOrEmpty()) {
                wordMark(node)?.let(marks::add)
            } else {
                children.forEach(::visit)
            }
        }
        root?.let(::visit)
        return marks.sortedWith(compareBy({ it.startTimeMs }, { it.start }))
    }

    private fun wordMark(node: JsonObject): WordMark? {
        return WordMark(
            start = node.number("start")?.roundToInt() ?: return null,
            end = node.number("end")?.roundToInt() ?: return null,
            startTimeMs = node.number("start_time")?.roundToLong() ?: return null,
            endTimeMs = node.number("end_time")?.roundToLong() ?: return null,
            value = node.string("value") ?: if (node.string("type") == "word") "" else return null,
        )
    }

    private fun JsonObject.number(name: String): Double? =
        (get(name) as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull
}
