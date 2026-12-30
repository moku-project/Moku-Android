package dev.moku.mobile.core

import android.content.Context
import androidx.core.content.edit
import dev.moku.mobile.backend.MediaContentType
import dev.moku.mobile.extension.ExtensionInstaller
import dev.moku.mobile.extension.extensionPackage
import dev.moku.mobile.novel.NovelPluginCache
import dev.moku.mobile.remote.str
import eu.kanade.tachiyomi.network.NetworkHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import uy.kohesive.injekt.injectLazy
import java.io.File
import java.io.IOException

// The core needs each extension to create, refresh and sync its titles; the phone still browses and reads through its own copy.
/** The extension a title comes from isn't on this phone, so the core can't be given a copy. */
class ExtensionMissingException(val packageName: String) : IOException("$packageName isn't installed on this phone")

/** One of the core's sources: an extension, or one more language of it with [extensionId] `package#sourceId`. */
data class CoreSource(val id: String, val extensionId: String, val name: String, val lang: String, val enabled: Boolean)

object CoreExtensions {
    private val network: NetworkHelper by injectLazy()
    private val lock = Mutex()
    @Volatile private var ids: Map<String, String>? = null
    @Volatile private var browsable: List<CoreSource>? = null

    /** The core's ID for [extensionId], uploading the phone's copy first when the core lacks it or it changed. */
    suspend fun id(context: Context, extensionId: String, type: MediaContentType): String = lock.withLock {
        val packageName = extensionPackage(extensionId)
        val file = fileOf(context, packageName, type) ?: throw ExtensionMissingException(packageName)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val stamp = "${file.length()}:${file.lastModified()}"
        if (prefs.getString(packageName, null) == stamp) lookup(context, extensionId)?.let { return it }
        upload(context, file)
        prefs.edit { putString(packageName, stamp) }
        invalidate()
        lookup(context, extensionId) ?: throw IOException("The core didn't take $extensionId")
    }

    /** Each language the core knows of [packageName], its own source first, handing it the phone's copy again if it knows fewer than [languages]. */
    suspend fun sources(context: Context, packageName: String, type: MediaContentType, languages: Int): List<CoreSource> {
        id(context, packageName, type)
        sourcesOf(context, packageName).takeIf { it.size >= languages }?.let { return it }
        // A core given the extension before the phone listed its languages only knows the first.
        lock.withLock { upload(context, fileOf(context, packageName, type) ?: throw ExtensionMissingException(packageName)) }
        invalidate()
        return sourcesOf(context, packageName)
    }

    /** Shows or hides a further language in Discover; its titles keep working either way. */
    suspend fun setEnabled(context: Context, extensionId: String, enabled: Boolean) {
        Core.query(
            context,
            "mutation Enable(\$p: String!, \$on: Boolean!) { setExtensionEnabled(packageName: \$p, enabled: \$on) { id } }",
            buildJsonObject { put("p", extensionId); put("on", enabled) },
        )
        browsable = null
    }

    /** The further languages switched on for Discover. */
    suspend fun shownLanguages(context: Context): List<CoreSource> =
        (browsable ?: installed(context)).filter { it.extensionId != extensionPackage(it.extensionId) }

    private suspend fun sourcesOf(context: Context, packageName: String): List<CoreSource> =
        Core.query(context, "query Sources(\$p: String!) { extensionSources(packageName: \$p) { $SOURCE } }", buildJsonObject { put("p", packageName) })
            .sourceList("extensionSources")

    private suspend fun lookup(context: Context, extensionId: String): String? {
        if (ids == null) installed(context)
        ids?.get(extensionId)?.let { return it }
        val packageName = extensionPackage(extensionId)
        if (extensionId == packageName) return null
        // installedExtensions leaves out switched-off languages, whose titles still read through them.
        val found = sourcesOf(context, packageName).associate { it.extensionId to it.id }
        ids = ids.orEmpty() + found
        return found[extensionId]
    }

    /** Forgets what the core has, after the phone installs, updates or removes an extension. */
    fun invalidate() {
        ids = null
        browsable = null
    }

    private fun fileOf(context: Context, packageName: String, type: MediaContentType): File? = when (type) {
        MediaContentType.NOVEL -> NovelPluginCache.file(context, packageName).takeIf { it.exists() }
        else -> ExtensionInstaller(context).takeIf { it.isInstalled(packageName) }?.installedFile(packageName)
    }

    private suspend fun installed(context: Context): List<CoreSource> =
        Core.query(context, "query CoreExtensions { installedExtensions { $SOURCE } }").sourceList("installedExtensions").also { list ->
            browsable = list
            ids = ids.orEmpty() + list.associate { it.extensionId to it.id }
        }

    private fun JsonObject.sourceList(field: String) = this[field]!!.jsonArray.map { it.jsonObject }.map {
        CoreSource(it.str("id"), it.str("packageName"), it.str("displayName"), it.str("lang"), it.str("enabled") == "true")
    }

    private suspend fun upload(context: Context, file: File) = withContext(Dispatchers.IO) {
        val core = Core.ready(context)
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("file", file.name, file.asRequestBody("application/octet-stream".toMediaType()))
            .build()
        val request = Request.Builder().url("${core.baseUrl}/api/extensions/install-file")
            .header("Authorization", "Bearer ${core.token}")
            .post(body)
            .build()
        network.appClient.newCall(request).execute().use {
            if (!it.isSuccessful) throw IOException("The core couldn't install ${file.name}: ${it.body.string().trim()}")
        }
    }

    private const val PREFS = "core_extensions"
    private const val SOURCE = "id packageName displayName lang enabled"
}
