package dev.moku.mobile.novel

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentHashMap

data class CloudflareSession(val cookie: String, val userAgent: String, val at: Long = System.currentTimeMillis()) {
    val cleared: Boolean get() = cookie.contains("cf_clearance=")
}

/**
 * Clears a Cloudflare challenge by loading the page in a headless WebView and keeping its cf_clearance cookie and
 * User-Agent. Challenges that need a tap can't be solved this way.
 */
class CloudflareBypassWebView private constructor(private val context: Context) {
    companion object {
        // Clearance cookies usually last 30 min to a few hours; past this a new solve is cheaper than a failed request.
        private const val TTL_MS = 30 * 60_000L

        // Domain -> session, so repeated requests to the same site don't re-run a challenge solve. Only sessions that
        // actually got past the challenge are kept; a failed solve is tried again next time.
        private val cache = ConcurrentHashMap<String, CloudflareSession>()

        suspend fun solve(context: Context, url: String, timeoutMs: Long = 20_000): CloudflareSession {
            val domain = java.net.URI(url).host.orEmpty()
            cached(url)?.let { return it }
            val session = CloudflareBypassWebView(context.applicationContext).runSolve(url, timeoutMs)
            if (session.cleared) cache[domain] = session else cache.remove(domain)
            return session
        }

        fun cached(url: String): CloudflareSession? {
            val domain = java.net.URI(url).host.orEmpty()
            val s = cache[domain] ?: return null
            if (System.currentTimeMillis() - s.at > TTL_MS) {
                cache.remove(domain, s)
                return null
            }
            return s
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun runSolve(url: String, timeoutMs: Long): CloudflareSession {
        val cleared = CompletableDeferred<Unit>()
        var webView: WebView? = null
        try {
            withContext(Dispatchers.Main.immediate) {
                webView = WebView(context).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView, loadedUrl: String) {
                            // Cloudflare's interstitial reloads the page once the JS challenge
                            // computation finishes; a clean cf_clearance cookie means we're past it.
                            val cookies = CookieManager.getInstance().getCookie(loadedUrl).orEmpty()
                            if (cookies.contains("cf_clearance=") && !cleared.isCompleted) cleared.complete(Unit)
                        }
                    }
                    loadUrl(url)
                }
            }

            try {
                withTimeout(timeoutMs) { cleared.await() }
            } catch (e: TimeoutCancellationException) {
                // Go on with whatever cookies exist; some sites name the clearance cookie differently.
            }

            return withContext(Dispatchers.Main.immediate) {
                CloudflareSession(CookieManager.getInstance().getCookie(url).orEmpty(), webView?.settings?.userAgentString.orEmpty())
            }
        } finally {
            // Also on cancellation or a failed solve, so no WebView outlives the request.
            webView?.let { view -> withContext(NonCancellable + Dispatchers.Main.immediate) { view.stopLoading(); view.destroy() } }
        }
    }
}
