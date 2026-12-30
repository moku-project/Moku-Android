package dev.moku.mobile.ui.search

import android.content.Context
import dev.moku.mobile.backend.ContentBackend
import dev.moku.mobile.backend.LocalBackendFactory
import dev.moku.mobile.backend.MediaContentType
import dev.moku.mobile.core.CoreExtensions
import dev.moku.mobile.extension.extensionPackage
import dev.moku.mobile.repository.LocalRepositoryManager
import dev.moku.mobile.remote.RemoteTsunaguBackend
import dev.moku.mobile.remote.ServerSession
import dev.moku.mobile.sync.ServerSources
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** One place Discover can browse: an extension on the phone, or one installed on the connected server. */
data class SourceOption(val key: String, val name: String, val onServer: Boolean, val extensionId: String? = null)

object SearchBackends {
    // Searches load sources in parallel, so the cache is shared between coroutines.
    private val backendCache = java.util.concurrent.ConcurrentHashMap<String, ContentBackend>()

    /** The phone's own sources, or in server mode the server's; the two are never offered side by side. */
    suspend fun options(context: Context, type: MediaContentType): List<SourceOption> = withContext(Dispatchers.IO) {
        val server = ServerSession.current
        if (ServerSession.active && server != null) {
            val sources = runCatching { ServerSources.refresh(context) }.getOrElse { ServerSources.cached(context) }
            return@withContext sources.filter { it.contentType == type }
                .map { SourceOption("server:${server.instanceId}:${it.id}", it.name, onServer = true) }
        }
        // Discover still works on the extensions' own languages when the core can't say which others are on.
        val languages = runCatching { CoreExtensions.shownLanguages(context) }.getOrDefault(emptyList())
        LocalRepositoryManager(context).getInstalledExtensions()
            .filter { it.contentType == type && it.enabled }
            .flatMap { ext ->
                listOf(SourceOption("local:${ext.packageName}", ext.name, onServer = false, extensionId = ext.packageName)) +
                    languages.filter { extensionPackage(it.extensionId) == ext.packageName }
                        .map { SourceOption("local:${it.extensionId}", it.name, onServer = false, extensionId = it.extensionId) }
            }
    }

    /** Forgets loaded backends for every language of [packageName], or all, after an extension is installed, updated or removed. */
    fun invalidate(packageName: String? = null) {
        if (packageName == null) backendCache.clear() else backendCache.keys.removeAll { it.startsWith("local:") && extensionPackage(it.removePrefix("local:")) == packageName }
    }

    /** The loaded backend for [option], kept so the next search doesn't load the extension again. */
    suspend fun backend(context: Context, option: SourceOption, type: MediaContentType): ContentBackend =
        backendCache[option.key] ?: withContext(Dispatchers.IO) { load(context, option, type) }.also { backendCache[option.key] = it }

    private suspend fun load(context: Context, pick: SourceOption, type: MediaContentType): ContentBackend {
        if (pick.onServer) {
            val (_, instanceId, extensionId) = pick.key.split(":", limit = 3)
            return RemoteTsunaguBackend(ServerSession.client, instanceId, extensionId, pick.name, type)
        }
        return LocalBackendFactory.local(context, type, pick.extensionId!!)
    }
}
