package dev.moku.mobile.novel

import android.content.Context
import dev.moku.mobile.core.AppScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.MessageDigest
import kotlin.coroutines.cancellation.CancellationException
import org.json.JSONArray
import org.json.JSONObject

data class NovelItem(val name: String, val path: String, val cover: String?)
data class NovelChapterItem(val name: String, val path: String, val chapterNumber: Double?, val releaseTime: String?)
data class SourceNovel(
    val name: String,
    val path: String,
    val cover: String?,
    val genres: String?,
    val summary: String?,
    val author: String?,
    val status: String?,
    val chapters: List<NovelChapterItem>,
)

/**
 * Loads a novel plugin (a CommonJS file) into a [NovelJsRuntime] and exposes its methods with Kotlin types.
 *
 * Each runtime is a WebView, so there is one per plugin and version for the whole process, shared by search, the
 * reader and the core's extension host. A new version replaces it, and [unload] frees it on uninstall.
 */
object NovelPluginLoader {
    private class Entry(val version: String, val ext: Deferred<LoadedNovelExtension>)

    private val runtimes = HashMap<String, Entry>()
    private val lock = Mutex()

    suspend fun load(context: Context, packageName: String, jsCode: String): LoadedNovelExtension {
        val version = sha256(jsCode)
        val app = context.applicationContext
        val (entry, replaced) = lock.withLock {
            val current = runtimes[packageName]
            if (current != null && current.version == version) return@withLock current to null
            // Started on the app scope, so a caller that gives up doesn't cancel the load others wait on.
            val fresh = Entry(version, AppScope.async(start = CoroutineStart.LAZY) {
                val runtime = NovelJsRuntime.create(app)
                try {
                    LoadedNovelExtension(runtime.loadPlugin(jsCode, storageNamespace = packageName))
                } catch (e: Throwable) {
                    runtime.destroy()
                    throw e
                }
            })
            runtimes[packageName] = fresh
            fresh to current
        }
        replaced?.let { old -> AppScope.launch { runCatching { old.ext.await().destroy() } } }
        return try {
            entry.ext.await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A plugin that failed to load is tried again next time.
            lock.withLock { if (runtimes[packageName] === entry) runtimes.remove(packageName) }
            throw e
        }
    }

    /** Frees the plugin's runtime, after it is uninstalled or replaced on disk. */
    suspend fun unload(packageName: String) {
        val entry = lock.withLock { runtimes.remove(packageName) } ?: return
        runCatching { entry.ext.await().destroy() }
    }

    private fun sha256(s: String): String =
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
}

class LoadedNovelExtension(private val handle: NovelPluginHandle) {
    internal suspend fun destroy() = handle.runtime.destroy()

    val id: String get() = handle.id
    val name: String get() = handle.name
    val site: String get() = handle.site
    val lang: String get() = handle.lang
    val version: String get() = handle.version

    suspend fun popularNovels(page: Int, showLatest: Boolean = false): List<NovelItem> {
        val json = handle.runtime.call("popularNovels", listOf(page, JSONObject().put("filters", JSONObject()).put("showLatestNovels", showLatest)))
        return JSONArray(json).toNovelItemList()
    }

    suspend fun searchNovels(query: String, page: Int): List<NovelItem> {
        val json = handle.runtime.call("searchNovels", listOf(query, page))
        return JSONArray(json).toNovelItemList()
    }

    // Plugins commonly return a cover path relative to their own site (or none at all);
    // resolve it against `site` so Coil gets an absolute URL instead of a dead request.
    private fun resolveCover(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        if (raw.startsWith("http://") || raw.startsWith("https://")) return raw
        return runCatching { java.net.URL(java.net.URL(site), raw).toString() }.getOrNull()
    }

    suspend fun parseNovel(novelPath: String): SourceNovel {
        val json = handle.runtime.call("parseNovel", listOf(novelPath))
        val obj = JSONObject(json)
        val chapters = obj.optJSONArray("chapters") ?: JSONArray()
        return SourceNovel(
            name = obj.optString("name", novelPath),
            path = obj.optString("path", novelPath),
            cover = resolveCover(obj.optString("cover").ifBlank { null }),
            genres = obj.optString("genres").ifBlank { null },
            summary = obj.optString("summary").ifBlank { null },
            author = obj.optString("author").ifBlank { null },
            status = obj.optString("status").ifBlank { null },
            chapters = (0 until chapters.length()).map { i ->
                val c = chapters.getJSONObject(i)
                NovelChapterItem(
                    name = c.optString("name", "Chapter"),
                    path = c.optString("path", ""),
                    chapterNumber = if (c.has("chapterNumber") && !c.isNull("chapterNumber")) c.optDouble("chapterNumber") else null,
                    releaseTime = c.optString("releaseTime").ifBlank { null },
                )
            },
        )
    }

    suspend fun parseChapter(chapterPath: String): String {
        val json = handle.runtime.call("parseChapter", listOf(chapterPath))
        // The chapter comes back as a JSON-encoded string.
        return org.json.JSONTokener(json).nextValue() as? String ?: json
    }

    private fun JSONArray.toNovelItemList(): List<NovelItem> = (0 until length()).map { i ->
        val o = getJSONObject(i)
        NovelItem(name = o.optString("name", ""), path = o.optString("path", ""), cover = resolveCover(o.optString("cover").ifBlank { null }))
    }
}
