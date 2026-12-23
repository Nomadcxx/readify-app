package io.github.nomadcxx.readify.web

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

private val IN_TEXT = Regex("""https?://[^\s<>"“”]+""", RegexOption.IGNORE_CASE)
private val BARE = Regex("""(?:[\w-]+\.)+[a-z]{2,}(?:[/?#]\S*)?""", RegexOption.IGNORE_CASE)

/** More than this around a link is something to read, not a caption for the link. */
private const val CAPTION_CHARS = 400

/** The page [text] points to, if it is a link and nothing else. */
fun pageLink(text: String): String? {
    val trimmed = text.trim()
    return when {
        IN_TEXT.matches(trimmed) -> pageAddress(trimmed)
        BARE.matches(trimmed) -> pageAddress("https://$trimmed")
        else -> null
    }
}

/** Also finds the link in what apps share, which often has a title or a short quote with it. */
fun sharedPageLink(text: String): String? {
    pageLink(text)?.let { return it }
    val trimmed = text.trim()
    val link = IN_TEXT.find(trimmed)?.value ?: return null
    if (trimmed.length - link.length > CAPTION_CHARS) return null
    return pageAddress(link.trimEnd('.', ',', ')', ']', '!', '\'', '’'))
}

/** Always HTTPS, because what the user signs in with must not be readable on the way. Null if [url] is no web address. */
fun pageAddress(url: String): String? {
    val parsed: HttpUrl = url.toHttpUrlOrNull() ?: return null
    if (parsed.isHttps) return parsed.toString()
    return parsed.newBuilder().scheme("https").apply { if (parsed.port == 80) port(443) }.build().toString()
}
