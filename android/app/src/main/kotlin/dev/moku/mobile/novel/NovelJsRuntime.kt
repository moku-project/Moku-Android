package dev.moku.mobile.novel

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebView
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.interceptor.CloudflareInterceptor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.SupervisorJob
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import uy.kohesive.injekt.injectLazy
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

class NovelJsException(message: String) : Exception(message)

/**
 * Runs a novel plugin in a headless WebView. WebView is main-thread only, and plugin methods return Promises, so
 * results come back through [AndroidBridge] callbacks.
 */
class NovelJsRuntime private constructor(private val context: Context) {
    private val network: NetworkHelper by injectLazy()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pending = ConcurrentHashMap<String, CompletableDeferred<String>>()
    private lateinit var webView: WebView
    @Volatile private var destroyed = false

    private suspend fun <T> onMain(block: () -> T): T = withContext(Dispatchers.Main.immediate) { block() }

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    private suspend fun init() = onMain {
        webView = WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            addJavascriptInterface(AndroidBridge(), "AndroidBridge")
        }
        // A real https origin (not about:blank) so localStorage behaves like a normal page's.
        webView.loadDataWithBaseURL("https://localhost/", "<html><body></body></html>", "text/html", "utf-8", null)
    }

    private suspend fun awaitPageLoad() = suspendCancellableCoroutine<Unit> { cont ->
        // loadDataWithBaseURL's content is synchronous enough in practice for a blank
        // document + our own script injection, but give the WebView a tick to settle.
        Handler(Looper.getMainLooper()).postDelayed({ if (cont.isActive) cont.resume(Unit) }, 50)
    }

    private suspend fun evalRaw(script: String): String = onMain {
        val result = CompletableDeferred<String>()
        webView.evaluateJavascript(script) { value -> result.complete(value ?: "null") }
        result
    }.await()

    suspend fun loadPlugin(rawCode: String, storageNamespace: String): NovelPluginHandle {
        init()
        awaitPageLoad()
        evalRaw(NovelBootstrapJs.SCRIPT.replace("__NOVEL_NAMESPACE__", storageNamespace))

        val wrapped = """
            (function() {
                var module = { exports: {} };
                var exports = module.exports;
                (function(require, module, exports) {
                $rawCode
                })(require, module, exports);
                window.__plugin = module.exports.default || module.exports;
                return JSON.stringify({
                    id: window.__plugin.id, name: window.__plugin.name,
                    site: window.__plugin.site, lang: window.__plugin.lang,
                    version: window.__plugin.version,
                });
            })()
        """.trimIndent()

        val rawResult = evalRaw(wrapped)
        if (rawResult == "null") throw NovelJsException("plugin did not export a default plugin object")
        // The script returns JSON.stringify(...), which evaluateJavascript quotes again; unwrap one level.
        val metaJson = org.json.JSONTokener(rawResult).nextValue() as String
        val meta = JSONObject(metaJson)
        return NovelPluginHandle(
            id = meta.optString("id", "unknown"),
            name = meta.optString("name", meta.optString("id", "unknown")),
            site = meta.optString("site", ""),
            lang = meta.optString("lang", ""),
            version = meta.optString("version", "0.0.0"),
            runtime = this,
        )
    }

    /** Fails calls still waiting and frees the WebView; the runtime can't be used again. */
    suspend fun destroy() = withContext(NonCancellable) {
        if (destroyed) return@withContext
        destroyed = true
        scope.cancel()
        pending.values.forEach { it.completeExceptionally(NovelJsException("The plugin was unloaded")) }
        pending.clear()
        if (::webView.isInitialized) onMain { webView.destroy() }
    }

    suspend fun call(methodName: String, args: List<Any?>): String {
        if (destroyed) throw NovelJsException("The plugin was unloaded")
        val callId = "k" + System.nanoTime()
        val deferred = CompletableDeferred<String>()
        pending[callId] = deferred
        val argsJson = org.json.JSONArray(args).toString()
        onMain {
            webView.evaluateJavascript(
                "__callPlugin(${JSONObject.quote(callId)}, ${JSONObject.quote(methodName)}, ${JSONObject.quote(argsJson)})",
                null,
            )
        }
        return try {
            withTimeout(30_000) { deferred.await() }
        } finally {
            pending.remove(callId)
        }
    }

    private inner class AndroidBridge {
        @JavascriptInterface
        fun onCallResult(callId: String, resultJson: String) {
            pending[callId]?.complete(resultJson)
        }

        @JavascriptInterface
        fun onCallError(callId: String, message: String) {
            pending[callId]?.completeExceptionally(NovelJsException(message))
        }

        @JavascriptInterface
        fun aes(transform: String, key: String, iv: String, aad: String, data: String, encrypt: Boolean): String? = runCatching {
            val b64 = java.util.Base64.getDecoder()
            val keySpec = javax.crypto.spec.SecretKeySpec(b64.decode(key), "AES")
            val cipher = javax.crypto.Cipher.getInstance(transform)
            val mode = if (encrypt) javax.crypto.Cipher.ENCRYPT_MODE else javax.crypto.Cipher.DECRYPT_MODE
            when {
                iv.isEmpty() -> cipher.init(mode, keySpec)
                transform.contains("GCM") -> cipher.init(mode, keySpec, javax.crypto.spec.GCMParameterSpec(128, b64.decode(iv)))
                else -> cipher.init(mode, keySpec, javax.crypto.spec.IvParameterSpec(b64.decode(iv)))
            }
            if (aad.isNotEmpty()) cipher.updateAAD(b64.decode(aad))
            java.util.Base64.getEncoder().encodeToString(cipher.doFinal(b64.decode(data)))
        }.getOrNull()

        @JavascriptInterface
        fun nativeFetch(callId: String, url: String, initJson: String) {
            scope.launch {
                val result = try {
                    val init = JSONObject(initJson)
                    val method = if (init.has("method")) init.getString("method") else "GET"
                    val headers = mutableMapOf<String, String>()
                    if (init.has("headers")) {
                        val h = init.getJSONObject("headers")
                        h.keys().forEach { key -> headers[key] = h.getString(key) }
                    }
                    val bodyStr = if (init.has("body")) init.getString("body") else null
                    var attempt = performFetch(url, method, headers, bodyStr)
                    // A Cloudflare challenge: solve it once in a WebView, then retry with its cookie. This client has no
                    // Cloudflare interceptor, so the challenge arrives here as a status instead of an exception.
                    if (attempt.challenge) {
                        val session = runCatching { CloudflareBypassWebView.solve(context, url) }.getOrNull()
                        if (session != null) {
                            headers["Cookie"] = session.cookie
                            headers["User-Agent"] = session.userAgent
                            attempt = performFetch(url, method, headers, bodyStr)
                        }
                    }
                    attempt
                } catch (t: Throwable) {
                    FetchResult(false, 0, "", t.message ?: t.javaClass.simpleName)
                }

                onMain {
                    val script = "__resolveFetch(${JSONObject.quote(callId)}, ${result.ok}, ${result.status}, ${JSONObject.quote(url)}, " +
                        "${JSONObject.quote(result.body)}, ${if (result.error != null) JSONObject.quote(result.error) else "null"})"
                    webView.evaluateJavascript(script, null)
                }
            }
        }

        private fun performFetch(url: String, method: String, headers: Map<String, String>, bodyStr: String?): FetchResult = try {
            val builder = Request.Builder().url(url)
            headers.forEach { (key, value) -> builder.addHeader(key, value) }
            if (bodyStr != null && method != "GET" && method != "HEAD") {
                builder.method(method, bodyStr.toRequestBody(null))
            } else {
                builder.method(method, null)
            }
            network.plainClient.newCall(builder.build()).execute().use { resp ->
                FetchResult(resp.isSuccessful, resp.code, resp.body.string(), null, CloudflareInterceptor.isChallenge(resp.code, resp.header("Server")))
            }
        } catch (t: Throwable) {
            FetchResult(false, 0, "", t.message ?: t.javaClass.simpleName)
        }
    }

    private data class FetchResult(val ok: Boolean, val status: Int, val body: String, val error: String?, val challenge: Boolean = false)

    companion object {
        suspend fun create(context: Context): NovelJsRuntime = NovelJsRuntime(context.applicationContext)
    }
}

data class NovelPluginHandle(
    val id: String,
    val name: String,
    val site: String,
    val lang: String,
    val version: String,
    val runtime: NovelJsRuntime,
)
