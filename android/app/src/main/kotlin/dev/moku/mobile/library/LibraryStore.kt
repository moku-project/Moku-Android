package dev.moku.mobile.library

import android.content.Context
import dev.moku.mobile.backend.BackendMedia
import dev.moku.mobile.backend.MediaContentType
import dev.moku.mobile.core.Core
import dev.moku.mobile.remote.ServerSession
import dev.moku.mobile.remote.str
import dev.moku.mobile.remote.strOrNull
import dev.moku.mobile.sync.ServerLibrary
import dev.moku.mobile.sync.ServerOrigin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The phone's library or the signed-in server's; never merged. Writes that need the server report their own
 * failure, so a screen never has to guess whether a change went through.
 */
interface LibraryStore {
    suspend fun addToLibrary(media: BackendMedia)
    suspend fun removeFromLibrary(originId: String, mediaId: String)
    suspend fun isInLibrary(originId: String, mediaId: String): Boolean
    suspend fun getLibrary(): List<LibraryMediaEntity>
    suspend fun getLibrary(contentType: MediaContentType): List<LibraryMediaEntity> = getLibrary().filter { it.contentType == contentType }
    suspend fun touchLastViewed(originId: String, mediaId: String)

    /** The new folder's id, or null when it couldn't be created. */
    suspend fun createFolder(name: String): Long?
    suspend fun renameFolder(id: Long, name: String)
    suspend fun deleteFolder(id: Long)

    /** Moves a folder [delta] places along the tab order. */
    suspend fun moveFolder(id: Long, delta: Int)
    suspend fun getFolders(): List<FolderEntity>
    suspend fun getFolderContents(folderId: Long): List<LibraryMediaEntity>
    suspend fun foldersFor(originId: String, mediaId: String): Set<Long>
    suspend fun addToFolder(originId: String, mediaId: String, folderId: Long)
    suspend fun removeFromFolder(originId: String, mediaId: String, folderId: Long)

    suspend fun updateProgress(
        originId: String,
        mediaId: String,
        unitId: String,
        progress: Float,
        completed: Boolean,
        positionSeconds: Double? = null,
        durationSeconds: Double? = null,
        /** The page reached, for stores that let other devices resume on it. */
        page: Int? = null,
    )

    /** Marks several chapters read or unread at once; stores with a batch call override this. */
    suspend fun markRead(originId: String, mediaId: String, unitIds: List<String>, read: Boolean) {
        unitIds.forEach { updateProgress(originId, mediaId, it, progress = if (read) 1f else 0f, completed = read) }
    }

    suspend fun getProgress(originId: String, mediaId: String, unitId: String): ReadingProgressEntity?
    suspend fun getProgressForMedia(originId: String, mediaId: String): List<ReadingProgressEntity>
    suspend fun nextUnread(originId: String, mediaId: String): ReadingProgressEntity?

    /** Every progress update at or after [since] (epoch millis) across this library, for Home's stats. */
    suspend fun getProgressSince(since: Long): List<ReadingProgressEntity>
}

object Libraries {
    private val _changes = MutableStateFlow(0)

    /** Bumps after a library, folder or reading change, so screens left open under the series page reload. */
    val changes: StateFlow<Int> = _changes.asStateFlow()

    internal fun changed() = _changes.update { it + 1 }

    /** The library the app is showing: the server's in server mode, otherwise the phone's, kept in its own Tsunagu. */
    fun active(context: Context): LibraryStore =
        if (ServerSession.active) ServerLibrary(context) else CoreLibrary(context)

    /** Asks the active library's Tsunagu directly: the signed-in server in server mode, otherwise the phone's own. */
    suspend fun query(context: Context, query: String, variables: JsonObject? = null): JsonObject =
        if (ServerSession.active) ServerSession.client.query(query, variables) else Core.query(context, query, variables)

    /** A server title's downloads and progress outlive server mode, so per-title work goes by origin, not [active]. */
    fun forOrigin(context: Context, originId: String): LibraryStore =
        if (ServerOrigin.isServer(originId)) ServerLibrary(context) else CoreLibrary(context)

    /** The fields [media] reads, for a query that asks for titles. */
    const val MEDIA_FIELDS = "extensionId externalId contentType title thumbnailUrl status genres inLibrary source { packageName }"

    /** A title in a [query] answer as the phone opens it; null for one with no source here, like the server's local files. */
    fun media(item: JsonObject): BackendMedia? {
        val server = ServerSession.active
        val origin = (if (server) ServerLibrary.originOf(item) else CoreLibrary.originOf(item)) ?: return null
        val thumbnail = item.strOrNull("thumbnailUrl")
        return BackendMedia(
            id = item.str("externalId"),
            originId = origin,
            contentType = MediaContentType.valueOf(item.str("contentType").uppercase()),
            title = item.str("title"),
            thumbnailUrl = if (server) ServerSession.absolute(thumbnail) else Core.absolute(thumbnail),
            status = item.strOrNull("status"),
            genres = (item["genres"] as? JsonArray).orEmpty().map { it.jsonPrimitive.content },
            inLibrary = item.strOrNull("inLibrary") == "true",
        )
    }
}
