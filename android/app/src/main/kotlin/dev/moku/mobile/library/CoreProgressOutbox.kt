package dev.moku.mobile.library

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal data class PendingProgress(
    val originId: String,
    val mediaId: String,
    val unitId: String,
    val progress: Float,
    val completed: Boolean,
    val positionSeconds: Double?,
    val durationSeconds: Double?,
    val page: Int?,
    val at: Long,
    val attempts: Int = 0,
) {
    val key: String get() = "$originId\u001f$mediaId\u001f$unitId"

    fun toJson(): String = JSONObject()
        .put("o", originId).put("m", mediaId).put("u", unitId).put("p", progress.toDouble()).put("c", completed)
        .put("s", positionSeconds).put("d", durationSeconds).put("page", page).put("at", at).put("n", attempts)
        .toString()

    companion object {
        fun fromJson(s: String): PendingProgress? = runCatching {
            val j = JSONObject(s)
            PendingProgress(
                j.getString("o"), j.getString("m"), j.getString("u"), j.getDouble("p").toFloat(), j.getBoolean("c"),
                j.optDouble("s").takeIf { !it.isNaN() }, j.optDouble("d").takeIf { !it.isNaN() },
                if (j.has("page") && !j.isNull("page")) j.getInt("page") else null,
                j.getLong("at"), j.optInt("n"),
            )
        }.getOrNull()
    }
}

/**
 * Progress the phone's Tsunagu hasn't taken yet, newest per chapter. Kept on disk so a chapter read offline, or one
 * the core doesn't list yet, is saved once the core can place it.
 */
internal class CoreProgressOutbox(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    suspend fun put(p: PendingProgress) = withContext(Dispatchers.IO) {
        synchronized(lock) { prefs.edit().putString(p.key, p.toJson()).commit() }
        Unit
    }

    /** Takes [p] off the queue unless a newer save for the same chapter replaced it meanwhile. */
    suspend fun remove(p: PendingProgress) = withContext(Dispatchers.IO) {
        synchronized(lock) {
            val stored = prefs.getString(p.key, null)?.let(PendingProgress::fromJson)
            if (stored == null || stored.at <= p.at) prefs.edit().remove(p.key).commit()
        }
        Unit
    }

    /** Counts a failed send; one that keeps failing for [MAX_ATTEMPTS] tries is dropped. */
    suspend fun failed(p: PendingProgress) = withContext(Dispatchers.IO) {
        synchronized(lock) {
            val stored = prefs.getString(p.key, null)?.let(PendingProgress::fromJson) ?: return@synchronized
            if (stored.at != p.at) return@synchronized
            if (stored.attempts + 1 >= MAX_ATTEMPTS) prefs.edit().remove(p.key).commit()
            else prefs.edit().putString(p.key, stored.copy(attempts = stored.attempts + 1).toJson()).commit()
        }
        Unit
    }

    suspend fun all(): List<PendingProgress> = withContext(Dispatchers.IO) {
        prefs.all.values.mapNotNull { (it as? String)?.let(PendingProgress::fromJson) }
    }

    private companion object {
        const val FILE = "core_progress_outbox"
        // Flushed on each launch and title open, so this is weeks of trying.
        const val MAX_ATTEMPTS = 50
        val lock = Any()
    }
}
