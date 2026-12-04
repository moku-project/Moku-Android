package dev.moku.mobile.library

import android.content.Context
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.util.Log
import dev.moku.mobile.core.Core
import dev.moku.mobile.remote.str
import dev.moku.mobile.remote.strOrNull
import eu.kanade.tachiyomi.network.NetworkHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import uy.kohesive.injekt.injectLazy
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/** What restoring a picked file did. Restoring never throws; every outcome is one of these. */
sealed interface RestoreResult {
    val message: String

    /**
     * It worked. [restartRequired]: the app must restart for it to take effect, and [afterRestart] is what to tell
     * the user once it has, since the restart cuts [message] short.
     */
    data class Restored(
        override val message: String,
        val restartRequired: Boolean,
        val afterRestart: String? = null,
    ) : RestoreResult

    /** Nothing changed. [unsupported]: this core is too old to take it, so trying again after an update may work. */
    data class Rejected(override val message: String, val unsupported: Boolean = false) : RestoreResult
}

/**
 * Backs up the phone library database, and restores whatever kind of backup the user picks: a phone backup, a
 * Tsunagu snapshot from another device (the desktop app's `tsunagu-*.db`), or a Mihon/Tachiyomi `.tachibk`.
 * Downloaded files aren't included.
 */
class LocalBackupManager(private val context: Context) {
    private val network: NetworkHelper by injectLazy()

    /**
     * Saves a snapshot of the phone's Tsunagu, where the library lives, to [destUri] (from an
     * `ACTION_CREATE_DOCUMENT` result). It restores through [restore] on this phone or any other Moku or Tsunagu.
     * Throws when the core can't make one; there's no falling back to the old phone database, which no longer
     * holds the library.
     */
    suspend fun exportTo(destUri: Uri): Long = withContext(Dispatchers.IO) {
        val made = Core.query(context, "mutation Backup { createDatabaseBackup { name path } }")["createDatabaseBackup"]!!.jsonObject
        val name = made.str("name")
        // Tsunagu writes it to <data dir>/backups, and the data dir is filesDir/tsunagu (TsunaguCore).
        val file = made.strOrNull("path")?.let(::File)?.takeIf { it.isFile }
            ?: File(context.filesDir, "tsunagu/backups/$name").takeIf { it.isFile }
            ?: throw IOException("Tsunagu made the backup $name but it isn't where expected")
        try {
            val output = context.contentResolver.openOutputStream(destUri) ?: throw IOException("Cannot open $destUri for writing")
            output.use { out -> file.inputStream().use { it.copyTo(out) } }
            file.length()
        } finally {
            // The user has their copy; another one on the phone only takes space.
            runCatching {
                Core.query(context, "mutation Drop(\$n: String!) { deleteDatabaseBackup(name: \$n) }", buildJsonObject { put("n", name) })
            }.onFailure { Log.w(TAG, "removing the core's copy of $name", it) }
        }
    }

    /** The file name suggested for a new backup. */
    fun suggestedName(): String = "moku-backup-${SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())}.db"

    /** [srcUri] from an `ACTION_OPEN_DOCUMENT` intent result. Goes by what the file holds, not its name. */
    suspend fun restore(srcUri: Uri): RestoreResult = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "restore").apply { mkdirs() }
        val picked = File(dir, "picked-${System.currentTimeMillis()}")
        try {
            val input = context.contentResolver.openInputStream(srcUri)
                ?: return@withContext RestoreResult.Rejected("Couldn't open that file")
            input.use { inp -> picked.outputStream().use { inp.copyTo(it) } }
            when (kindOf(picked)) {
                BackupKind.MIHON -> importMihon(picked)
                BackupKind.DESKTOP_SETTINGS -> RestoreResult.Rejected("That's a Moku desktop settings backup; it can't be restored on a phone")
                BackupKind.TSUNAGU -> restoreSnapshot(picked)
                BackupKind.PHONE -> restorePhone(picked)
                BackupKind.PHONE_NEWER -> RestoreResult.Rejected("That backup comes from a newer Moku. Update Moku to restore it")
                BackupKind.OTHER -> RestoreResult.Rejected("Not a Moku backup")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "restore failed", e)
            RestoreResult.Rejected("Restore failed: ${e.message ?: e.javaClass.simpleName}")
        } finally {
            picked.delete()
            LocalLibraryDatabase.deleteSidecars(picked)
        }
    }

    private fun kindOf(file: File): BackupKind {
        val head = ByteArray(16)
        val read = file.inputStream().use { it.read(head) }
        return BackupKind.sniff(head.copyOf(maxOf(read, 0))) ?: sqliteKind(file)
    }

    private fun sqliteKind(file: File): BackupKind {
        // Read-write on our own copy: a database left in WAL mode can't always be opened read-only without its -shm.
        val db = runCatching {
            SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS)
        }.getOrElse { return BackupKind.OTHER }
        return db.use {
            runCatching {
                val tables = LocalLibraryDatabase.userTables(it).toSet()
                BackupKind.ofSqlite(tables, DatabaseUtils.longForQuery(it, "PRAGMA application_id", null), it.version)
            }.getOrDefault(BackupKind.OTHER)
        }
    }

    /** Hands a Tsunagu snapshot to the phone's own Tsunagu, which swaps it in the next time it starts. */
    internal suspend fun restoreSnapshot(file: File): RestoreResult {
        val core = Core.ready(context)
        val request = Request.Builder()
            .url("${core.baseUrl}/api/backups/restore-file")
            .header("Authorization", "Bearer ${core.token}")
            .post(upload(file, "tsunagu-restore.db"))
            .build()
        return slowClient().newCall(request).execute().use {
            when {
                it.isSuccessful -> RestoreResult.Restored(
                    "Server backup restored. Your previous library is kept as a pre-restore snapshot. Moku will restart; " +
                        "pair Sync with your other devices again afterwards",
                    restartRequired = true,
                    afterRestart = "Server backup restored. Your previous library is kept on this phone's Tsunagu as a " +
                        "pre-restore snapshot. Pair Sync with your other devices again to keep them in step.",
                )
                it.code == 404 -> RestoreResult.Rejected("Update Moku to restore server backups", unsupported = true)
                it.code == 400 -> RestoreResult.Rejected(it.body.string().trim().ifEmpty { "Not a Tsunagu backup" }.capitalized())
                else -> RestoreResult.Rejected("Restore failed (HTTP ${it.code}): ${it.body.string().trim()}")
            }
        }
    }

    /** Merges a Mihon/Tachiyomi backup into the phone's library, which lives in its own Tsunagu. */
    private suspend fun importMihon(file: File): RestoreResult {
        val core = Core.ready(context)
        val request = Request.Builder()
            .url("${core.baseUrl}/api/backups/import-file")
            .header("Authorization", "Bearer ${core.token}")
            // Tsunagu goes by the extension for this one.
            .post(upload(file, "mihon.tachibk"))
            .build()
        return slowClient().newCall(request).execute().use {
            val body = it.body.string()
            when {
                it.isSuccessful -> {
                    val counts = runCatching { Json.parseToJsonElement(body).jsonObject }.getOrNull()
                    val manga = counts?.get("mangaImported")?.jsonPrimitive?.contentOrNull
                    RestoreResult.Restored(
                        if (manga != null) "Mihon backup imported: $manga titles added to your library" else "Mihon backup imported",
                        restartRequired = false,
                    )
                }
                it.code == 404 -> RestoreResult.Rejected("Update Moku to import Mihon backups")
                it.code == 400 -> RestoreResult.Rejected(body.trim().ifEmpty { "Not a Mihon backup" }.capitalized())
                else -> RestoreResult.Rejected("Import failed (HTTP ${it.code}): ${body.trim()}")
            }
        }
    }

    /** Puts a phone backup in place of the library database, keeping the current one as an undo point. */
    private fun restorePhone(file: File): RestoreResult {
        val dbFile = context.getDatabasePath(LocalLibraryDatabase.NAME)
        val undo = File(dbFile.path + ".pre-restore")

        // Closing checkpoints the WAL into the file, so the undo copy is whole.
        LocalLibraryDatabase.resetInstance()
        if (dbFile.exists()) dbFile.copyTo(undo, overwrite = true) else undo.delete()
        LocalLibraryDatabase.deleteSidecars(dbFile)
        dbFile.parentFile?.mkdirs()
        // Same filesystem as the cache, so this is an atomic swap; the copy is only for odd storage setups.
        if (!file.renameTo(dbFile)) file.copyTo(dbFile, overwrite = true)

        // Upgrades an older backup to this version. If it won't open, the library goes back as it was.
        val opened = runCatching { LocalLibraryDatabase.get(context).openStrict() }
        if (opened.isFailure) {
            Log.e(TAG, "restored backup won't open; putting the library back", opened.exceptionOrNull())
            LocalLibraryDatabase.resetInstance()
            LocalLibraryDatabase.deleteSidecars(dbFile)
            if (undo.exists()) undo.copyTo(dbFile, overwrite = true) else dbFile.delete()
            return RestoreResult.Rejected("That backup couldn't be opened; your library wasn't changed")
        }
        // The library shown is the phone's Tsunagu now; moving the restored titles into it again brings them back.
        CoreMigration.reset(context)
        return RestoreResult.Restored(
            "Library restored. Moku will restart to load it",
            restartRequired = true,
            afterRestart = "Library restored from the backup. The library it replaced is kept on the phone as ${undo.name}.",
        )
    }

    private fun upload(file: File, name: String) = MultipartBody.Builder().setType(MultipartBody.FORM)
        .addFormDataPart("file", name, file.asRequestBody("application/octet-stream".toMediaType()))
        .build()

    // Tsunagu checks the whole database before answering, which takes a while for a big library.
    private fun slowClient() = network.appClient.newBuilder()
        .writeTimeout(5, TimeUnit.MINUTES)
        .readTimeout(5, TimeUnit.MINUTES)
        .callTimeout(10, TimeUnit.MINUTES)
        .build()

    private fun String.capitalized() = replaceFirstChar { it.uppercaseChar() }

    private companion object {
        const val TAG = "LocalBackupManager"
    }
}

/** What a picked backup file is, from its first bytes and, for SQLite, its tables and header fields. */
internal enum class BackupKind {
    /** gzip: a Mihon/Tachiyomi `.tachibk`. */
    MIHON,

    /** zip: a Moku desktop settings backup. */
    DESKTOP_SETTINGS,

    /** A Tsunagu database snapshot, from any device. */
    TSUNAGU,

    /** A Moku phone library backup this version can open. */
    PHONE,

    /** A Moku phone library backup from a newer version. */
    PHONE_NEWER,
    OTHER,
    ;

    companion object {
        private val SQLITE_HEADER = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)

        /** The kind from the file's first 16 bytes, or null for SQLite, which [ofSqlite] has to tell apart. */
        fun sniff(head: ByteArray): BackupKind? = when {
            head.size >= 2 && head[0] == 0x1f.toByte() && head[1] == 0x8b.toByte() -> MIHON
            head.size >= 2 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte() -> DESKTOP_SETTINGS
            head.size >= 16 && head.copyOf(16).contentEquals(SQLITE_HEADER) -> null
            else -> OTHER
        }

        fun ofSqlite(tables: Set<String>, applicationId: Long, userVersion: Int): BackupKind {
            val phone = applicationId == LocalLibraryDatabase.APPLICATION_ID.toLong() || "library_media" in tables
            return when {
                // Tsunagu never sets user_version or application_id; its migrations table is what marks it.
                "schema_migrations" in tables -> TSUNAGU
                // A user_version on its own could be any app's database; it only counts next to a phone library.
                phone && userVersion > LocalLibraryDatabase.VERSION -> PHONE_NEWER
                phone && userVersion >= 1 -> PHONE
                else -> OTHER
            }
        }
    }
}
