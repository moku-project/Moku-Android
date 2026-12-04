package eu.kanade.tachiyomi.network.interceptor

import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException

/** A Cloudflare challenge page answered instead of the content; retrying the same request won't get past it. */
class CloudflareChallengeException(val host: String) :
    IOException("Cloudflare challenge on $host; solving challenges isn't supported yet")

/**
 * Current Mihon/Tachiyomi-format extensions refuse to run unless the default client has an interceptor by
 * this name. It only recognizes a Cloudflare challenge for now and fails the request
 * with a clear error; solving challenges in a WebView, as Mihon does, comes later.
 */
class CloudflareInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val response = chain.proceed(chain.request())
        if (isChallenge(response.code, response.header("Server"))) {
            response.close()
            throw CloudflareChallengeException(chain.request().url.host)
        }
        return response
    }

    companion object {
        private val CHALLENGE_CODES = setOf(403, 503)
        private val CLOUDFLARE_SERVERS = setOf("cloudflare-nginx", "cloudflare")

        fun isChallenge(code: Int, server: String?): Boolean = code in CHALLENGE_CODES && server in CLOUDFLARE_SERVERS
    }
}
