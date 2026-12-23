package io.github.nomadcxx.readify.web

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Decides which of a page's requests to leave out. Called from several threads. */
class AdFilter(loadList: () -> Sequence<String>) {
    private val hosts by lazy { loadList().filterNot { it.startsWith('#') || it.isBlank() }.toHashSet() }

    @Volatile
    private var pageHost = ""

    /** Substack shows no adverts, and a sign-in that needs a blocked server would fail without saying why. */
    @Volatile
    private var isLeftAlone = false

    fun pageStarted(url: String) {
        val page = url.toHttpUrlOrNull()
        pageHost = page?.host.orEmpty()
        isLeftAlone = page == null || isSubstack(page) || SIGN_IN.containsMatchIn(page.encodedPath)
    }

    fun blocks(url: String): Boolean {
        val request = url.toHttpUrlOrNull() ?: return false
        // Substack's own servers give away the posts it shows at other addresses.
        if (isSubstack(request)) isLeftAlone = true
        return !isLeftAlone && request.host != pageHost && request.host in hosts
    }

    private fun isSubstack(url: HttpUrl) = SUBSTACK.any { url.host == it || url.host.endsWith(".$it") }

    private companion object {
        val SUBSTACK = listOf("substack.com", "substackcdn.com")
        val SIGN_IN = Regex("""/(sign|log)[-_]?in\b""", RegexOption.IGNORE_CASE)
    }
}
