package dev.moku.mobile.ui.recent

import android.content.Context
import dev.moku.mobile.backend.BackendMedia
import dev.moku.mobile.backend.BackendUnit
import dev.moku.mobile.backend.MediaContentType
import dev.moku.mobile.library.Libraries
import dev.moku.mobile.remote.str
import dev.moku.mobile.remote.strOrNull
import dev.moku.mobile.sync.ServerSync
import dev.moku.mobile.ui.reader.label
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/** Reading on one title, at [at]; sessions come from Tsunagu, so they include other paired devices. */
data class HistoryEntry(val media: BackendMedia, val unit: String?, val durationMs: Long, val at: Long)

/** A chapter or episode Tsunagu found on a library title, at [at]. */
data class UpdateEntry(val media: BackendMedia, val unit: String, val at: Long, val read: Boolean)

data class UpdateRun(val running: Boolean, val total: Int, val done: Int, val current: String?, val found: Int)

/** History and new chapters, asked of the active library's Tsunagu: the phone's own, or the server in server mode. */
object RecentData {
    private const val UNIT = "externalId title number"

    suspend fun history(context: Context, limit: Int = 300): List<HistoryEntry> {
        val data = Libraries.query(
            context,
            "query History(\$limit: Int) { readingSessions(limit: \$limit) { endedAt durationMs media { ${Libraries.MEDIA_FIELDS} } endChapter { $UNIT } } }",
            buildJsonObject { put("limit", limit) },
        )
        return data["readingSessions"]!!.jsonArray.mapNotNull { row ->
            val o = row.jsonObject
            val media = Libraries.media(o["media"]!!.jsonObject) ?: return@mapNotNull null
            HistoryEntry(media, (o["endChapter"] as? JsonObject)?.unitLabel(media), o.str("durationMs").toLong(), ServerSync.millis(o.str("endedAt")) ?: 0L)
        }
    }

    suspend fun updates(context: Context, limit: Int = 200): List<UpdateEntry> {
        val data = Libraries.query(
            context,
            "query Updates(\$limit: Int) { chapterUpdates(limit: \$limit) { foundAt chapter { $UNIT uploadedAt completed } media { ${Libraries.MEDIA_FIELDS} } } }",
            buildJsonObject { put("limit", limit) },
        )
        return data["chapterUpdates"]!!.jsonArray.mapNotNull { row ->
            val o = row.jsonObject
            val media = Libraries.media(o["media"]!!.jsonObject) ?: return@mapNotNull null
            val chapter = o["chapter"]!!.jsonObject
            val at = ServerSync.millis(o.strOrNull("foundAt")) ?: ServerSync.millis(chapter.strOrNull("uploadedAt")) ?: 0L
            UpdateEntry(media, chapter.unitLabel(media), at, chapter.strOrNull("completed") == "true")
        }
    }

    /** False when Tsunagu didn't start one, such as while another is running. */
    suspend fun startUpdate(context: Context): Boolean =
        Libraries.query(context, "mutation { startLibraryUpdate(trigger: MANUAL) }").strOrNull("startLibraryUpdate") == "true"

    suspend fun updateRun(context: Context): UpdateRun {
        val o = Libraries.query(context, "query { libraryUpdateStatus { running total done currentTitle newChapterCount } }")["libraryUpdateStatus"]!!.jsonObject
        return UpdateRun(o.str("running") == "true", o.str("total").toInt(), o.str("done").toInt(), o.strOrNull("currentTitle"), o.str("newChapterCount").toInt())
    }

    private fun JsonObject.unitLabel(media: BackendMedia): String =
        BackendUnit(str("externalId"), media.id, media.contentType, strOrNull("title"), strOrNull("number")?.toFloatOrNull())
            .label(if (media.contentType == MediaContentType.ANIME) "Episode" else "Chapter")
}
