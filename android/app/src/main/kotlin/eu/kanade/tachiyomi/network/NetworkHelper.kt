package eu.kanade.tachiyomi.network

import android.content.Context
import android.util.Log
import android.webkit.CookieManager
import eu.kanade.tachiyomi.network.interceptor.CloudflareInterceptor
import eu.kanade.tachiyomi.network.interceptor.UncaughtExceptionInterceptor
import eu.kanade.tachiyomi.network.interceptor.UserAgentInterceptor
import okhttp3.Cache
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Minimal stand-in for Mihon's NetworkHelper (which pulls in DoH provider settings,
 * Cloudflare bypass, and Metro DI wiring). Just enough OkHttpClient/UA plumbing for
 * HttpSource (`network: NetworkHelper by injectLazy()`) to resolve and make real calls.
 *
 * [client] is what extensions get, so it never carries the paired server's token; Moku's own calls that can reach
 * the server use [appClient] or [downloadClient].
 */
class NetworkHelper(context: Context) {

    private val cookieJar: CookieJar = AndroidCookieJar.createOrNull() ?: MemoryCookieJar()

    /** Cookies, timeouts and User-Agent, without the Cloudflare check or the server token. */
    val plainClient: OkHttpClient = OkHttpClient.Builder()
        .cookieJar(cookieJar)
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .callTimeout(2, TimeUnit.MINUTES)
        .cache(Cache(File(context.cacheDir, "network_cache"), 5L * 1024 * 1024))
        .addInterceptor(UncaughtExceptionInterceptor())
        .addInterceptor(UserAgentInterceptor(::defaultUserAgentProvider))
        .build()

    val client: OkHttpClient = plainClient.newBuilder()
        .addInterceptor(CloudflareInterceptor())
        .build()

    // Extensions still reference this; the default client already has the Cloudflare interceptor.
    val cloudflareClient: OkHttpClient get() = client

    /** For Moku's own calls: adds the server token to requests for the paired server, and only those. */
    val appClient: OkHttpClient = client.newBuilder()
        .addInterceptor(dev.moku.mobile.remote.ServerAuthInterceptor)
        .build()

    /** Videos, APKs and other large files: no overall deadline, only a stall timeout, and no tiny HTTP cache. */
    val downloadClient: OkHttpClient = appClient.newBuilder()
        .cache(null)
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    fun defaultUserAgentProvider(): String =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/122.0.0.0 Safari/537.36"
}

/** Shares cookies with WebView, as Mihon's does, so a Cloudflare clearance solved in a WebView applies to requests. */
private class AndroidCookieJar(private val manager: CookieManager) : CookieJar {
    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        val target = url.toString()
        cookies.forEach { manager.setCookie(target, it.toString()) }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> =
        manager.getCookie(url.toString())?.takeIf { it.isNotBlank() }
            ?.split(";")?.mapNotNull { Cookie.parse(url, it.trim()) }
            .orEmpty()

    companion object {
        // Throws when the phone has no usable WebView package.
        fun createOrNull(): AndroidCookieJar? = runCatching { AndroidCookieJar(CookieManager.getInstance()) }
            .onFailure { Log.w("NetworkHelper", "no WebView cookie store, keeping cookies in memory", it) }
            .getOrNull()
    }
}

/** Keeps cookies for this process, replacing only a cookie with the same name, domain and path. */
internal class MemoryCookieJar(private val now: () -> Long = System::currentTimeMillis) : CookieJar {
    private val store = mutableListOf<Cookie>()

    @Synchronized
    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        cookies.forEach { c ->
            store.removeAll { it.name == c.name && it.domain == c.domain && it.path == c.path }
            if (c.expiresAt > now()) store += c
        }
    }

    @Synchronized
    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val t = now()
        store.removeAll { it.expiresAt <= t }
        return store.filter { it.matches(url) }
    }
}
