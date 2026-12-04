package eu.kanade.tachiyomi.network

import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Test

class MemoryCookieJarTest {
    private val jar = MemoryCookieJar()
    private val site = "https://www.example.org/".toHttpUrl()

    private fun cookies(url: okhttp3.HttpUrl, vararg headers: String) = headers.map { Cookie.parse(url, it)!! }

    @Test
    fun aResponseReplacesOnlyCookiesWithTheSameName() {
        jar.saveFromResponse(site, cookies(site, "a=1", "b=2"))
        jar.saveFromResponse(site, cookies(site, "a=3"))
        assertEquals(mapOf("a" to "3", "b" to "2"), jar.loadForRequest(site).associate { it.name to it.value })
    }

    @Test
    fun domainCookiesReachSubdomains() {
        // Built rather than parsed: parsing Domain= needs OkHttp's public suffix list, an Android asset.
        val clearance = Cookie.Builder().name("cf_clearance").value("x").domain("example.org").build()
        jar.saveFromResponse(site, listOf(clearance) + cookies(site, "host=y"))
        val api = "https://api.example.org/v1".toHttpUrl()
        assertEquals(listOf("cf_clearance"), jar.loadForRequest(api).map { it.name })
    }

    @Test
    fun pathsAndExpiryAreHonoured() {
        jar.saveFromResponse(site, cookies(site, "p=1; Path=/reader", "gone=1; Max-Age=0"))
        assertEquals(emptyList<String>(), jar.loadForRequest(site).map { it.name })
        assertEquals(listOf("p"), jar.loadForRequest("https://www.example.org/reader/5".toHttpUrl()).map { it.name })
    }
}
