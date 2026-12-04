package dev.moku.mobile.library

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import dev.moku.mobile.backend.BackendMedia
import dev.moku.mobile.core.CoreUnavailableException
import dev.moku.mobile.core.ExtensionMissingException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException

// One-time move of the phone database's library into its Tsunagu. Titles are marked done only once the core has them.
// The core takes a title only by resolving it through its extension and source, so a title whose extension is gone or
// whose source is down waits; until then Library shows it from the phone database as "moving".
object CoreMigration {
    private const val PREFS = "core_migration"
    private const val DONE = "done"
    private const val BLOCKED = "blocked"
    private const val WHY = "why:"

    /** A phone title the core doesn't have yet, and why the last try didn't move it. */
    data class Waiting(val title: LibraryMediaEntity, val reason: String)

    private val _changes = MutableStateFlow(0)

    /** Bumps after each run, so Library reloads once titles have moved. */
    val changes: StateFlow<Int> = _changes.asStateFlow()

    private val running = Mutex()

    /**
     * A phone restored from an older backup can arrive saying the move is done while its core is empty and its
     * phone database still holds the titles. Starts the move again; true when it did.
     */
    suspend fun recoverIfLost(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(DONE, false)) return false
        if (LocalLibraryRepository(context).getLibrary().none { it.originId.startsWith("local:") }) return false
        // strict: a core that can't answer isn't known to be empty.
        if (CoreLibrary(context, strict = true).getLibrary().isNotEmpty()) return false
        reset(context)
        return true
    }

    /** The titles still to move, with reasons; empty once the move is done. */
    suspend fun waiting(context: Context): List<Waiting> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean(DONE, false)) return emptyList()
        val blocked = prefs.getString(BLOCKED, null)
        return LocalLibraryRepository(context).getLibrary()
            .filter { it.originId.startsWith("local:") && !prefs.getBoolean(keyOf(it.originId, it.mediaId), false) }
            .map { Waiting(it, prefs.getString(WHY + keyOf(it.originId, it.mediaId), null) ?: blocked ?: "Not moved yet") }
    }

    /** For a launch without a connection: titles can only move once their sources can be reached. */
    fun noteOffline(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(DONE, false)) prefs.edit { putString(BLOCKED, "Waiting for a connection to reach its source") }
    }

    /**
     * The user removed a title that hadn't moved yet: it leaves the phone database and won't be moved later, so it
     * doesn't come back.
     */
    suspend fun drop(context: Context, originId: String, mediaId: String) {
        LocalLibraryRepository(context).removeFromLibrary(originId, mediaId)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit {
            putBoolean(keyOf(originId, mediaId), true)
            remove(WHY + keyOf(originId, mediaId))
        }
        _changes.value++
    }

    suspend fun run(context: Context) = running.withLock {
        try {
            move(context)
        } finally {
            _changes.value++
        }
    }

    private suspend fun move(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean(DONE, false)) return
        prefs.edit { remove(BLOCKED) }
        val device = LocalLibraryRepository(context)
        val core = CoreLibrary(context, strict = true)
        val titles = device.getLibrary().filter { it.originId.startsWith("local:") }
        val folders = device.getFolders()
        val coreFolders = runCatching { core.getFolders().associateBy { it.name.trim().lowercase() } }
            .getOrElse { block(prefs, it); return }
        val folderIds = mutableMapOf<Long, Long>()
        for (folder in folders) {
            val id = coreFolders[folder.name.trim().lowercase()]?.id
                ?: runCatching { core.createFolder(folder.name) }.getOrElse { block(prefs, it); return }
                ?: return
            folderIds[folder.id] = id
        }

        var left = 0
        for (title in titles) {
            val key = keyOf(title.originId, title.mediaId)
            if (prefs.getBoolean(key, false)) continue
            val moved = runCatching {
                core.addToLibrary(
                    BackendMedia(
                        id = title.mediaId,
                        originId = title.originId,
                        contentType = title.contentType,
                        title = title.title,
                        thumbnailUrl = title.thumbnailUrl,
                    ),
                )
                for (folder in device.foldersFor(title.originId, title.mediaId)) {
                    folderIds[folder]?.let { core.addToFolder(title.originId, title.mediaId, it) }
                }
                // Progress on a chapter the core can't place yet stays queued in CoreProgressOutbox, not dropped.
                for (p in device.getProgressForMedia(title.originId, title.mediaId)) {
                    if (!p.completed && p.progress <= 0f) continue
                    core.updateProgress(p.originId, p.mediaId, p.unitId, p.progress, p.completed, p.positionSeconds, p.durationSeconds)
                }
            }
            if (moved.isSuccess) {
                prefs.edit { putBoolean(key, true); remove(WHY + key) }
            } else {
                left++
                val e = moved.exceptionOrNull()!!
                prefs.edit { putString(WHY + key, reasonFor(e)) }
                Log.w(TAG, "couldn't move ${title.title} yet", e)
            }
        }
        if (left == 0) prefs.edit { putBoolean(DONE, true) }
    }

    private fun block(prefs: android.content.SharedPreferences, e: Throwable) {
        Log.w(TAG, "can't move the library yet", e)
        prefs.edit { putString(BLOCKED, reasonFor(e)) }
    }

    internal fun reasonFor(e: Throwable): String {
        val chain = generateSequence(e) { it.cause.takeIf { c -> c !== it } }.take(8).toList()
        return when {
            chain.any { it is ExtensionMissingException } -> "Its extension isn't installed on this phone"
            chain.any { it is CoreUnavailableException } -> "Moku's library service isn't running"
            chain.any { it is IOException } -> "Its source couldn't be reached"
            else -> "The library service didn't accept it" + (e.message?.let { ": ${it.take(80)}" } ?: "")
        }
    }

    /** Moves the phone database's titles again on the next launch, after a phone backup replaced it. */
    fun reset(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit { clear() }
        _changes.value++
    }

    private fun keyOf(originId: String, mediaId: String) = "$originId\u001f$mediaId"

    private const val TAG = "CoreMigration"
}
