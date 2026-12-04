package dev.moku.mobile.library

import android.content.Context
import android.util.Log
import dev.moku.mobile.core.AppRestart
import dev.moku.mobile.core.Core
import dev.moku.mobile.core.StartupNotice
import dev.moku.mobile.remote.str
import dev.moku.mobile.remote.strOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.io.File

/**
 * Android backup leaves the core's own folder out: copying it would give a second phone the first one's sync
 * identity. So a snapshot of the core's database is kept in `filesDir/core-backup`, which the backup rules
 * include, and a new phone that arrives with one and an empty library restores it into its core.
 */
object CoreBackup {
    private const val TAG = "CoreBackup"
    private const val DAY_MS = 24L * 60 * 60 * 1000

    // Cloud backup gives up entirely past 25 MB, so a library bigger than this isn't carried rather than sinking
    // the settings backup with it. Cable and Wi-Fi transfers move everything regardless.
    private const val MAX_BYTES = 16L shl 20

    private fun file(context: Context) = File(context.filesDir, "core-backup/library.db")

    // In the no-backup folder, so a restored phone doesn't inherit it: present means this install wrote or
    // already dealt with the snapshot, and it is never applied over a library here.
    private fun marker(context: Context) = File(context.noBackupFilesDir, "core-backup-owned")
    private fun owned(context: Context) = marker(context).exists()
    private fun markOwned(context: Context) {
        runCatching { marker(context).apply { parentFile?.mkdirs() }.createNewFile() }
    }

    /**
     * On a phone restored from a backup: stages the snapshot it brought into the empty core and restarts the app.
     * Returns true when a restart is under way. An older core that can't take it is tried again next launch.
     */
    suspend fun restoreIfNeeded(context: Context): Boolean = withContext(Dispatchers.IO) {
        if (owned(context)) return@withContext false
        val snapshot = file(context)
        if (!snapshot.isFile) {
            markOwned(context)
            return@withContext false
        }
        // A library that can't be read isn't known to be empty; ask again next launch.
        val coreTitles = runCatching { CoreLibrary(context, strict = true).getLibrary().size }.getOrElse {
            Log.w(TAG, "couldn't read the core library", it)
            return@withContext false
        }
        if (coreTitles > 0) {
            markOwned(context)
            return@withContext false
        }
        when (val result = LocalBackupManager(context).restoreSnapshot(snapshot)) {
            is RestoreResult.Rejected -> {
                Log.w(TAG, "snapshot not restored: ${result.message}")
                if (!result.unsupported) markOwned(context)
                false
            }
            is RestoreResult.Restored -> {
                markOwned(context)
                StartupNotice.post(
                    context,
                    "Your library was restored from this phone's backup. Pair Sync with your other devices again to keep them in step.",
                )
                AppRestart.restart(context)
                true
            }
        }
    }

    /** Refreshes the snapshot at most once a day, while the library has something in it. */
    suspend fun snapshotIfDue(context: Context) = withContext(Dispatchers.IO) {
        if (!owned(context)) return@withContext
        val dest = file(context)
        if (dest.isFile && System.currentTimeMillis() - dest.lastModified() < DAY_MS) return@withContext
        if (CoreLibrary(context, strict = true).getLibrary().isEmpty()) return@withContext
        val made = Core.query(context, "mutation Snapshot { createDatabaseBackup { name path } }")["createDatabaseBackup"]!!.jsonObject
        val name = made.str("name")
        try {
            val src = made.strOrNull("path")?.let(::File)?.takeIf { it.isFile }
                ?: File(context.filesDir, "tsunagu/backups/$name").takeIf { it.isFile }
                ?: return@withContext
            if (src.length() > MAX_BYTES) {
                Log.i(TAG, "library snapshot is ${src.length()} bytes; too big for cloud backup")
                dest.delete()
                return@withContext
            }
            dest.parentFile?.mkdirs()
            val tmp = File(dest.path + ".tmp")
            src.copyTo(tmp, overwrite = true)
            if (!tmp.renameTo(dest)) {
                tmp.copyTo(dest, overwrite = true)
                tmp.delete()
            }
        } finally {
            runCatching {
                Core.query(context, "mutation Drop(\$n: String!) { deleteDatabaseBackup(name: \$n) }", buildJsonObject { put("n", name) })
            }
        }
    }
}
