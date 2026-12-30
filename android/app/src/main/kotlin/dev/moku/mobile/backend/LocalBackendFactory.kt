package dev.moku.mobile.backend

import android.content.Context
import dev.moku.mobile.extension.ExtensionInstaller
import dev.moku.mobile.extension.ExtensionLoader
import dev.moku.mobile.extension.RuntimeBootstrap
import dev.moku.mobile.extension.extensionPackage
import dev.moku.mobile.novel.NovelPluginCache
import dev.moku.mobile.novel.NovelPluginLoader
import dev.moku.mobile.remote.RemoteTsunaguBackend
import dev.moku.mobile.remote.ServerSession
import dev.moku.mobile.sync.ServerOrigin
import dev.moku.mobile.sync.ServerSources

/** Rebuilds a backend from its originId, `local:<type>:<extensionId>`, e.g. for a download resumed after a restart. */
object LocalBackendFactory {
    class UnresolvableOriginException(originId: String, message: String = "Cannot reconstruct local backend for originId=$originId") : Exception(message)

    suspend fun reconstruct(context: Context, originId: String): ContentBackend {
        ServerOrigin.parse(originId)?.let { ref ->
            ServerSession.init(context)
            val server = ServerSession.current
            if (server?.instanceId != ref.instanceId) {
                val name = ServerSession.nameOf(ref.instanceId) ?: "a server"
                throw UnresolvableOriginException(originId, "This title is from $name, which this phone isn't signed in to")
            }
            return RemoteTsunaguBackend(ServerSession.client, ref.instanceId, ref.extensionId, ServerSources.name(context, ref.extensionId) ?: server.name ?: "Server", ref.type)
        }
        val parts = originId.split(":", limit = 3)
        require(parts.size == 3 && parts[0] == "local") { "Not a local originId: $originId" }
        val type = MediaContentType.entries.firstOrNull { it.name.lowercase() == parts[1] } ?: throw UnresolvableOriginException(originId)
        return local(context, type, parts[2])
    }

    /** A source on the phone: [extensionId] is its extension's package, or `package#sourceId` for another language. */
    suspend fun local(context: Context, type: MediaContentType, extensionId: String): ContentBackend {
        val originId = "local:${type.name.lowercase()}:$extensionId"
        val packageName = extensionPackage(extensionId)
        RuntimeBootstrap.ensure(context)
        val installer = ExtensionInstaller(context)
        if (type != MediaContentType.NOVEL && !installer.isInstalled(packageName)) throw UnresolvableOriginException(originId)
        return when (type) {
            MediaContentType.MANGA -> {
                val source = ExtensionLoader.loadManga(context, installer.installedFile(packageName)).languages[extensionId]
                LocalMangaBackend(source ?: throw UnresolvableOriginException(originId), extensionId)
            }
            MediaContentType.ANIME -> {
                val source = ExtensionLoader.loadAnime(context, installer.installedFile(packageName)).languages[extensionId]
                LocalAnimeBackend(source ?: throw UnresolvableOriginException(originId), extensionId)
            }
            MediaContentType.NOVEL -> {
                val jsCode = NovelPluginCache.load(context, packageName) ?: throw UnresolvableOriginException(originId)
                LocalNovelBackend(NovelPluginLoader.load(context, packageName, jsCode), packageName)
            }
        }
    }
}
