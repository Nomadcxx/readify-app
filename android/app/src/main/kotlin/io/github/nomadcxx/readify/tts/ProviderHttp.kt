package io.github.nomadcxx.readify.tts

import io.github.nomadcxx.readify.tts.ProviderException.Kind
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/**
 * Shared by the network providers. A redirect could take the key to another host, and OkHttp's own
 * retries could bill a passage twice, so those are off.
 */
internal val providerHttpClient: OkHttpClient by lazy {
    OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .writeTimeout(30, TimeUnit.SECONDS)
        // A server on a home computer can work on one passage for minutes before it answers.
        .readTimeout(3, TimeUnit.MINUTES)
        .addInterceptor { chain ->
            // Lists answer quickly or not at all.
            val quick = chain.request().method == "GET"
            (if (quick) chain.withReadTimeout(20, TimeUnit.SECONDS) else chain).proceed(chain.request())
        }
        // OkHttp resends some requests by itself, such as after a 503 with "Retry-After: 0". Failing here,
        // before it sees the status, leaves send() as the only place that retries.
        .addNetworkInterceptor { chain ->
            val response = chain.proceed(chain.request())
            if (!response.isSuccessful) response.use { throw StatusException(it.code) }
            response
        }
        .build()
}

private class StatusException(val status: Int) : IOException("HTTP $status")

/** True if the server answered that it has nothing at this path. */
internal val ProviderException.isMissingEndpoint: Boolean
    get() = (cause as? StatusException)?.status in setOf(404, 405, 410, 501)

internal class HttpReply(val contentType: String?, val body: ByteArray)

/** Sends [request], once more after a rate limit, server or network error. [server] names it in messages. */
internal suspend fun OkHttpClient.send(request: Request, server: String): HttpReply = try {
    sendOnce(request, server)
} catch (e: ProviderException) {
    if (e.kind != Kind.RATE_LIMIT && e.kind != Kind.NETWORK) throw e
    delay(RETRY_DELAY_MS)
    sendOnce(request, server)
}

private const val RETRY_DELAY_MS = 650L

private suspend fun OkHttpClient.sendOnce(request: Request, server: String): HttpReply =
    suspendCancellableCoroutine { continuation ->
        val call = newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onResponse(call: Call, response: Response) {
                val reply = try {
                    response.use { HttpReply(it.header("Content-Type"), it.body.bytes()) }
                } catch (e: IOException) {
                    return onFailure(call, e)
                }
                continuation.resume(reply)
            }

            override fun onFailure(call: Call, e: IOException) {
                continuation.resumeWithException(
                    when (e) {
                        is ProviderException -> e
                        is StatusException -> statusError(e.status, server).apply { initCause(e) }
                        else -> ProviderException(Kind.NETWORK, "Couldn't reach $server.")
                    },
                )
            }
        })
    }

private fun statusError(status: Int, server: String) = when (status) {
    401, 403 -> ProviderException(Kind.AUTH, "$server refused the key ($status). Check it in Settings.")
    402 -> ProviderException(Kind.QUOTA, "$server says the account is out of credit ($status).")
    429 -> ProviderException(Kind.RATE_LIMIT, "$server is receiving too many requests ($status).")
    in 500..599 -> ProviderException(Kind.NETWORK, "$server had an error ($status).")
    in 400..499 -> ProviderException(Kind.BAD_REQUEST, "$server refused the request ($status).")
    in 300..399 -> ProviderException(Kind.BAD_RESPONSE, "$server redirected to another address ($status).")
    else -> badResponse(server)
}

internal fun badResponse(server: String) =
    ProviderException(Kind.BAD_RESPONSE, "$server sent a response Readify can't use.")

/** Adds the user's key. One that cannot be sent in a header was not copied correctly. */
internal fun Request.Builder.key(key: String) = apply {
    if (key.any { it !in ' '..'~' }) {
        throw ProviderException(Kind.AUTH, "The key contains characters that can't be used. Check it in Settings.")
    }
    header("Authorization", "Bearer $key")
}

internal fun Request.Builder.postJson(json: JsonObject) =
    post(json.toString().encodeToByteArray().toRequestBody("application/json".toMediaType()))

internal fun HttpUrl.resolvePath(path: String): HttpUrl = newBuilder().addPathSegments(path).build()

internal fun HttpReply.json(server: String): JsonElement = try {
    Json.parseToJsonElement(body.decodeToString())
} catch (_: SerializationException) {
    throw badResponse(server)
}

internal fun JsonObject.string(name: String): String? =
    (get(name) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.ifEmpty { null }

/** Voice lists come either bare or inside `voices`. */
internal fun JsonElement.voices(): List<JsonElement> =
    (this as? JsonArray ?: (this as? JsonObject)?.get("voices") as? JsonArray).orEmpty()
