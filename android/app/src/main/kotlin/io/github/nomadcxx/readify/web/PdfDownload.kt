package io.github.nomadcxx.readify.web

import android.webkit.CookieManager
import java.io.IOException
import java.io.InputStream
import okhttp3.OkHttpClient
import okhttp3.Request

/** Without redirects, because the browser has followed them, and cookies are only for this address. */
private val client by lazy { OkHttpClient.Builder().followRedirects(false).build() }

/** Fetches a PDF that the browser was sent to, with the user's sign-in to that site. */
fun <T> downloadPdf(url: String, userAgent: String, use: (InputStream) -> T): T {
    val request = Request.Builder().url(url).header("User-Agent", userAgent)
    CookieManager.getInstance().getCookie(url)?.let { request.header("Cookie", it) }
    return client.newCall(request.build()).execute().use {
        if (!it.isSuccessful) throw IOException("The site answered ${it.code}")
        use(it.body.byteStream())
    }
}
