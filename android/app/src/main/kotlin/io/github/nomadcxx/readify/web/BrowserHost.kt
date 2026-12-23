package io.github.nomadcxx.readify.web

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import io.github.nomadcxx.readify.ReadifyApp
import kotlin.coroutines.resume
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.suspendCancellableCoroutine

data class BrowserState(
    val url: String,
    /** 0 to 100. */
    val progress: Int = 0,
    val canGoBack: Boolean = false,
    /** Changes whenever there may be something new to read on the page. */
    val visit: Int = 0,
    val hasFailed: Boolean = false,
    /** Android has ended the page's process. This host is finished: make another. */
    val hasCrashed: Boolean = false,
)

/**
 * A live web page, with the user's sign-ins. It is given no way to call the app: the app only
 * runs a script in it and takes the answer, as anything a page says, with suspicion.
 */
@SuppressLint("SetJavaScriptEnabled")
class BrowserHost(context: Context, url: String, blockAds: Boolean, onPdf: (url: String, userAgent: String) -> Unit) {
    private val mutableState = MutableStateFlow(BrowserState(url))
    val state: StateFlow<BrowserState> = mutableState.asStateFlow()

    private val adFilter = if (blockAds) AdFilter { context.assets.open("adblock/hosts.txt").bufferedReader().lineSequence() } else null
    private val testPage = (context.applicationContext as ReadifyApp).testPage

    private val script by lazy { context.assets.open("capture.js").bufferedReader().use { it.readText() } }

    val view = WebView(context).apply {
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.builtInZoomControls = true
        settings.displayZoomControls = false
        settings.useWideViewPort = true
        webViewClient = Client()
        webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, progress: Int) = mutableState.update { it.copy(progress = progress) }
        }
        // The browser cannot show a PDF, so it offers it as a download.
        setDownloadListener { address, userAgent, _, mimeType, _ ->
            if (mimeType == "application/pdf" && address.startsWith("https://")) onPdf(address, userAgent)
        }
        loadUrl(url)
    }

    suspend fun capture(): PageCapture? = suspendCancellableCoroutine { next ->
        view.evaluateJavascript("(() => { $script; return ReadifyCapture.capture(); })()") {
            if (next.isActive) next.resume(PageCapture.parse(it))
        }
    }

    fun open(url: String) = view.loadUrl(url)

    fun reload() {
        mutableState.update { it.copy(hasFailed = false) }
        view.reload()
    }

    fun destroy() {
        // Otherwise a sign-in could be lost if Android ends the app soon after.
        CookieManager.getInstance().flush()
        view.destroy()
    }

    private inner class Client : WebViewClient() {
        /** Pages may not open other apps, and Readify only visits pages over HTTPS. */
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val url = request.url.toString()
            if (request.url.scheme == "https") return false
            if (request.isForMainFrame && request.url.scheme == "http") pageAddress(url)?.let(view::loadUrl)
            return true
        }

        /** Runs off the main thread. */
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            val url = request.url.toString()
            if (request.isForMainFrame) {
                adFilter?.pageStarted(url)
                return testPage?.invoke(url)?.let { WebResourceResponse("text/html", "utf-8", it.byteInputStream()) }
            }
            return if (adFilter?.blocks(url) == true) WebResourceResponse("text/plain", "utf-8", "".byteInputStream()) else null
        }

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) =
            mutableState.update { it.copy(url = url, hasFailed = false, canGoBack = view.canGoBack()) }

        /** Also called when a page changes its address without loading another. */
        override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
            // A redirect or a page that changes its address is not asked for again.
            adFilter?.pageStarted(url)
            mutableState.update { it.copy(url = url, canGoBack = view.canGoBack(), visit = it.visit + 1) }
        }

        override fun onPageFinished(view: WebView, url: String) = mutableState.update { it.copy(visit = it.visit + 1) }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (request.isForMainFrame) mutableState.update { it.copy(hasFailed = true) }
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            mutableState.update { it.copy(hasFailed = true, hasCrashed = true) }
            return true
        }
    }

    companion object {
        /** Signs out of every site and forgets what they stored. */
        fun forgetSites() {
            CookieManager.getInstance().removeAllCookies(null)
            CookieManager.getInstance().flush()
            WebStorage.getInstance().deleteAllData()
        }
    }
}
