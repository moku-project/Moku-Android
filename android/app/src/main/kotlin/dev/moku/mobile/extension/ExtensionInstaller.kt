package dev.moku.mobile.extension

import android.content.Context
import eu.kanade.tachiyomi.network.NetworkHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import uy.kohesive.injekt.injectLazy
import java.io.File
import java.io.IOException

/** The new APK is signed by someone other than the one first installed; only the user can say that's fine. */
class ExtensionSignerChangedException(val packageName: String, val pinned: String, val found: String) :
    SecurityException("This version of $packageName is signed by a different developer key than the one you installed")

// Installed APKs are read-only: Android won't load code from a file the app can still write.
class ExtensionInstaller(private val context: Context) {
    private val network: NetworkHelper by injectLazy()

    private val extensionsDir: File
        get() = File(context.filesDir, "exts").apply { mkdirs() }

    private val signers get() = context.getSharedPreferences(SIGNERS, Context.MODE_PRIVATE)

    fun installedFile(packageName: String): File = File(extensionsDir, "$packageName.apk")

    // An interrupted copy leaves a file that exists but isn't a zip; one that isn't a whole APK doesn't parse.
    fun isInstalled(packageName: String): Boolean {
        val file = installedFile(packageName)
        if (!file.exists() || file.length() < 4) return false
        val zip = file.inputStream().use { input ->
            val header = ByteArray(4)
            input.read(header) == 4 && header[0] == 0x50.toByte() && header[1] == 0x4B.toByte()
        }
        if (!zip) return false
        // Parsing an APK takes a moment and this is asked per title, so a file is parsed once per version of it.
        val key = "${file.length()}:${file.lastModified()}"
        if (parsed[file.path] == key) return true
        val ok = context.packageManager.getPackageArchiveInfo(file.absolutePath, 0) != null
        if (ok) parsed[file.path] = key
        return ok
    }

    /**
     * Downloads [apkUrl] and installs it for [packageName]. Over plain http only an update signed by the key already
     * pinned is accepted, since anyone on the network could swap the file.
     */
    suspend fun installFromUrl(packageName: String, apkUrl: String, allowSignerChange: Boolean = false): File = withContext(Dispatchers.IO) {
        val insecure = apkUrl.toHttpUrlOrNull()?.isHttps == false
        if (insecure && pinnedSigner(packageName) == null) {
            throw IOException("$packageName is offered over plain http; Moku only installs extensions from https repositories")
        }
        val request = Request.Builder().url(apkUrl).build()
        network.downloadClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("Failed to download $packageName: HTTP ${response.code}")
            replace(packageName, allowSignerChange && !insecure) { out -> response.body.byteStream().copyTo(out) }
        }
    }

    fun installFromFile(packageName: String, source: File, allowSignerChange: Boolean = false): File =
        replace(packageName, allowSignerChange) { out -> source.inputStream().use { it.copyTo(out) } }

    fun uninstall(packageName: String) {
        val file = installedFile(packageName)
        if (file.exists()) {
            file.setWritable(true, false)
            file.delete()
        }
        ExtensionLoader.forget(file)
    }

    fun installedPackageNames(): List<String> =
        extensionsDir.listFiles { f -> f.extension == "apk" }
            ?.map { it.nameWithoutExtension }
            .orEmpty()

    /** The signer first installed for [packageName], taken from the installed file for extensions installed before pinning. */
    fun pinnedSigner(packageName: String): String? {
        signers.getString(packageName, null)?.let { return it }
        val current = installedFile(packageName).takeIf { isInstalled(packageName) } ?: return null
        val (_, fingerprint) = ExtensionLoader.inspect(context, current) ?: return null
        signers.edit().putString(packageName, fingerprint).apply()
        return fingerprint
    }

    /**
     * Writes the new APK beside the installed one, checks it parses as [packageName] with the pinned signer, then
     * renames it into place. Until that rename the working version stays untouched.
     */
    private fun replace(packageName: String, allowSignerChange: Boolean, write: (java.io.OutputStream) -> Unit): File {
        val outFile = installedFile(packageName)
        val tmp = File(extensionsDir, "$packageName.apk.tmp")
        try {
            tmp.setWritable(true, false)
            tmp.delete()
            tmp.outputStream().use { write(it) }
            val (parsedName, fingerprint) = ExtensionLoader.inspect(context, tmp)
                ?: throw IOException("The download for $packageName isn't a complete APK")
            if (parsedName != packageName) throw SecurityException("The file offered for $packageName is actually $parsedName")
            val pinned = pinnedSigner(packageName)
            if (pinned != null && pinned != fingerprint && !allowSignerChange) {
                throw ExtensionSignerChangedException(packageName, pinned, fingerprint)
            }
            tmp.setWritable(false, false)
            if (!tmp.renameTo(outFile)) throw IOException("Couldn't install $packageName")
            signers.edit().putString(packageName, fingerprint).apply()
            return outFile
        } finally {
            if (tmp.exists()) {
                tmp.setWritable(true, false)
                tmp.delete()
            }
        }
    }

    private companion object {
        const val SIGNERS = "extension_signers"
        val parsed = java.util.concurrent.ConcurrentHashMap<String, String>()
    }
}
