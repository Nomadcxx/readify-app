package io.github.nomadcxx.readify.web

import io.github.nomadcxx.readify.reader.Article
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** What `src/android-reader/capture.ts` found on a page. The page could have made up any of it. */
@Serializable
data class PageCapture(
    val url: String,
    val article: Article,
    val isPreview: Boolean,
    val isSignIn: Boolean,
    val signInUrl: String,
) {
    val chars: Int get() = article.blocks.sumOf { block -> block.runs.sumOf { it.text.length } }

    val canBeRead: Boolean get() = !isSignIn && chars in 1..MAX_CHARS

    /** A sign-in page elsewhere could be a trap, so only the page's own site and Substack are followed. */
    fun trustedSignInUrl(pageUrl: String): String? {
        val signIn = signInUrl.toHttpUrlOrNull()?.takeIf { it.isHttps } ?: return null
        return signInUrl.takeIf { signIn.host == "substack.com" || signIn.host == pageUrl.toHttpUrlOrNull()?.host }
    }

    companion object {
        /** About 18 hours of listening. */
        const val MAX_CHARS = 1_000_000

        private val json = Json { ignoreUnknownKeys = true }

        /** Null if the script failed on that page. */
        fun parse(result: String?): PageCapture? = try {
            result?.let { json.decodeFromString<PageCapture?>(it) }
        } catch (_: SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}
