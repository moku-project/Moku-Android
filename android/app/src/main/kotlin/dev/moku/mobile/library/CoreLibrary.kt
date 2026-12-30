package dev.moku.mobile.library

import android.content.Context
import android.util.Log
import dev.moku.mobile.backend.BackendMedia
import dev.moku.mobile.backend.MediaContentType
import dev.moku.mobile.core.Core
import dev.moku.mobile.core.CoreExtensions
import dev.moku.mobile.remote.GraphQLException
import dev.moku.mobile.remote.str
import dev.moku.mobile.remote.strOrNull
import dev.moku.mobile.sync.ServerSync
import dev.moku.mobile.ui.components.MokuToast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException

// Titles keep their phone IDs (`local:<type>:<package>` and the source URL) so the core and the phone agree on them.
// [strict] rethrows failed writes instead of telling the user, for callers that retry on their own.
class CoreLibrary(context: Context, private val strict: Boolean = false) : LibraryStore {
    private val app = context.applicationContext

    private suspend fun q(query: String, variables: JsonObject? = null) = Core.query(app, query, variables)

    // A title in the core can have several sources. This phone reads a title through one of them, the
    // extension it has installed, so chapters and progress are asked for per source. Cores before title
    // sources reject those arguments; then the title's own chapters are the phone source's.
    private suspend fun <T> perSource(block: suspend (Boolean) -> T): T {
        if (sourcesKnown != false) {
            try {
                return block(true).also { sourcesKnown = true }
            } catch (e: GraphQLException) {
                if (e.code != "GRAPHQL_VALIDATION_FAILED") throw e
                sourcesKnown = false
            }
        }
        return block(false)
    }

    override suspend fun getLibrary(): List<LibraryMediaEntity> = read(emptyList()) { libraryItems().mapNotNull { toEntity(it) } }

    // Any of a title's sources counts: opening the title through a fallback source is still the title.
    override suspend fun isInLibrary(originId: String, mediaId: String): Boolean =
        read(false) { libraryItems().any { item -> sourceKeys(item).any { it == "$originId\u001f$mediaId" } } }

    override suspend fun addToLibrary(media: BackendMedia) = setInLibrary(media.originId, media.id, true)

    override suspend fun removeFromLibrary(originId: String, mediaId: String) = setInLibrary(originId, mediaId, false)

    private suspend fun setInLibrary(originId: String, mediaId: String, keep: Boolean) {
        write(if (keep) "add it to the library" else "remove it from the library") {
            val id = coreId(originId, mediaId, create = keep) ?: return@write
            q("mutation Keep(\$id: ID!, \$keep: Boolean!) { setInLibrary(mediaId: \$id, inLibrary: \$keep) { id } }",
                buildJsonObject { put("id", id); put("keep", keep) })
        }
    }

    // Asking the core for the title is what stamps it as viewed.
    override suspend fun touchLastViewed(originId: String, mediaId: String) {
        read(Unit) {
            val id = coreId(originId, mediaId, create = false) ?: return@read
            q("query Viewed(\$m: ID!) { media(id: \$m) { id } }", buildJsonObject { put("m", id) })
            recent = null
        }
    }


    override suspend fun getFolders(): List<FolderEntity> = read(emptyList()) { foldersNow() }

    private suspend fun foldersNow(): List<FolderEntity> =
        q("query Folders { folders { id name kind sortOrder } }")["folders"]!!.jsonArray.map { it.jsonObject }
            .filter { it.strOrNull("kind") == "custom" }
            .map { FolderEntity(id = it.str("id").toLong(), name = it.str("name"), sortOrder = it.str("sortOrder").toInt()) }
            .sortedBy { it.sortOrder }

    override suspend fun getFolderContents(folderId: Long): List<LibraryMediaEntity> =
        read(emptyList()) { libraryItems().filter { folderId in it.folderIds() }.mapNotNull { toEntity(it) } }

    override suspend fun foldersFor(originId: String, mediaId: String): Set<Long> =
        read(emptySet()) { libraryItems().firstOrNull { originOf(it) == originId && it.str("externalId") == mediaId }?.folderIds() ?: emptySet() }

    override suspend fun createFolder(name: String): Long? = write("create the folder") {
        q("mutation Make(\$name: String!) { createFolder(name: \$name) { id } }", buildJsonObject { put("name", name) })["createFolder"]!!
            .jsonObject.str("id").toLong()
    }

    override suspend fun renameFolder(id: Long, name: String) {
        write("rename the folder") {
            q("mutation Rename(\$f: ID!, \$name: String!) { renameFolder(folderId: \$f, name: \$name) { id } }",
                buildJsonObject { put("f", id.toString()); put("name", name) })
        }
    }

    override suspend fun deleteFolder(id: Long) {
        write("delete the folder") { q("mutation Drop(\$f: ID!) { deleteFolder(folderId: \$f) }", buildJsonObject { put("f", id.toString()) }) }
    }

    override suspend fun moveFolder(id: Long, delta: Int) {
        write("move the folder") {
            // Read inside the write: a core that can't list folders reports it like any failed change.
            val folders = foldersNow().toMutableList()
            val from = folders.indexOfFirst { it.id == id }
            val to = from + delta
            if (from < 0 || to !in folders.indices) return@write
            folders.add(to, folders.removeAt(from))
            folders.forEachIndexed { index, f ->
                if (f.sortOrder != index) {
                    q("mutation Order(\$f: ID!, \$o: Int!) { reorderFolder(folderId: \$f, sortOrder: \$o) { id } }",
                        buildJsonObject { put("f", f.id.toString()); put("o", index) })
                }
            }
        }
    }

    override suspend fun addToFolder(originId: String, mediaId: String, folderId: Long) = folderMembership(originId, mediaId, folderId, add = true)

    override suspend fun removeFromFolder(originId: String, mediaId: String, folderId: Long) = folderMembership(originId, mediaId, folderId, add = false)

    private suspend fun folderMembership(originId: String, mediaId: String, folderId: Long, add: Boolean) {
        write(if (add) "add it to the folder" else "take it out of the folder") {
            val id = coreId(originId, mediaId, create = add) ?: return@write
            q(if (add) "mutation Put(\$m: ID!, \$f: ID!) { addMediaToFolder(mediaId: \$m, folderId: \$f) }"
              else "mutation Take(\$m: ID!, \$f: ID!) { removeMediaFromFolder(mediaId: \$m, folderId: \$f) }",
                buildJsonObject { put("m", id); put("f", folderId.toString()) })
        }
    }


    override suspend fun updateProgress(
        originId: String,
        mediaId: String,
        unitId: String,
        progress: Float,
        completed: Boolean,
        positionSeconds: Double?,
        durationSeconds: Double?,
        page: Int?,
    ) {
        val pending = PendingProgress(originId, mediaId, unitId, progress, completed, positionSeconds, durationSeconds, page, System.currentTimeMillis())
        // Queued first, so progress made while the core can't take it (offline, or a chapter it doesn't know yet)
        // survives the app closing; sent ones are taken off the queue.
        val queue = parseOrigin(originId)?.let { CoreProgressOutbox(app) }
        queue?.put(pending)
        val sent = write("save your progress", quiet = true) { send(pending) } ?: false
        if (sent) queue?.remove(pending)
    }

    /** Sends progress saved while the core couldn't take it, oldest first; [mediaId] limits it to one title. */
    suspend fun flushPendingProgress(originId: String? = null, mediaId: String? = null) {
        val queue = CoreProgressOutbox(app)
        val due = queue.all().filter { (originId == null || it.originId == originId) && (mediaId == null || it.mediaId == mediaId) }
        for (p in due.sortedBy { it.at }) {
            val sent = try {
                withContext(Dispatchers.IO) { send(p) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "queued progress still can't be saved", e)
                false
            }
            if (sent) queue.remove(p) else queue.failed(p)
        }
        if (due.isNotEmpty()) recent = null
    }

    /** False when the core can't place it yet: the title or chapter isn't resolvable right now. */
    private suspend fun send(p: PendingProgress): Boolean {
        val id = coreId(p.originId, p.mediaId, create = true) ?: return false
        val chapter = chapterId(id, p.originId, p.mediaId, p.unitId) ?: return false
        // Saving progress never clears "read" on the core, so marking unread has its own call.
        if (!p.completed && p.progress <= 0f) {
            q("mutation Unread(\$m: ID!, \$c: [ID!]!) { markChaptersRead(mediaId: \$m, chapterIds: \$c, read: false) { id } }",
                buildJsonObject { put("m", id); put("c", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive(chapter)) }) })
            return true
        }
        val page = p.page
        q("""mutation Save(${'$'}m: ID!, ${'$'}c: ID!, ${'$'}p: Float!, ${'$'}done: Boolean, ${'$'}s: Float, ${'$'}d: Float${if (page != null) ", ${'$'}page: Int" else ""}) {
                updateReadingProgress(mediaId: ${'$'}m, chapterId: ${'$'}c, progress: ${'$'}p, completed: ${'$'}done, positionSeconds: ${'$'}s, durationSeconds: ${'$'}d${if (page != null) ", page: ${'$'}page" else ""}) { id }
            }""",
            buildJsonObject {
                put("m", id); put("c", chapter); put("p", p.progress.toDouble()); put("done", p.completed)
                p.positionSeconds?.let { put("s", it) }
                p.durationSeconds?.let { put("d", it) }
                page?.let { put("page", it) }
            })
        return true
    }

    /** One call for the whole selection, instead of a request per chapter. */
    override suspend fun markRead(originId: String, mediaId: String, unitIds: List<String>, read: Boolean) {
        if (unitIds.isEmpty()) return
        write(if (read) "mark them read" else "mark them unread") {
            val id = coreId(originId, mediaId, create = true) ?: return@write
            // Chapters the source added since the core last looked: one refresh brings them all in.
            unitIds.firstOrNull { it !in chapters(id, originId, mediaId) }?.let { chapterId(id, originId, mediaId, it) }
            val known = chapters(id, originId, mediaId)
            val ids = unitIds.mapNotNull { known[it] }
            if (ids.size < unitIds.size) Log.w(TAG, "${unitIds.size - ids.size} chapters aren't on the core; not marked")
            if (ids.isEmpty()) return@write
            q("mutation Mark(\$m: ID!, \$c: [ID!]!, \$r: Boolean!) { markChaptersRead(mediaId: \$m, chapterIds: \$c, read: \$r) { id } }",
                buildJsonObject { put("m", id); put("c", buildJsonArray { ids.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } }); put("r", read) })
        }
    }

    override suspend fun getProgress(originId: String, mediaId: String, unitId: String): ReadingProgressEntity? =
        getProgressForMedia(originId, mediaId).firstOrNull { it.unitId == unitId }

    override suspend fun getProgressForMedia(originId: String, mediaId: String): List<ReadingProgressEntity> = read(emptyList()) {
        val id = coreId(originId, mediaId, create = false) ?: return@read emptyList()
        val rows = perSource { per ->
            if (per) {
                val (type, packageName) = parseOrigin(originId) ?: return@perSource JsonArray(emptyList())
                q("query Progress(\$m: ID!, \$e: ID, \$x: String) { readingProgress(mediaId: \$m, extensionId: \$e, externalId: \$x) { $PROGRESS } }",
                    buildJsonObject { put("m", id); put("e", CoreExtensions.id(app, packageName, type)); put("x", mediaId) })["readingProgress"]!!.jsonArray
            } else {
                q("query Progress(\$m: ID!) { readingProgress(mediaId: \$m) { $PROGRESS } }", buildJsonObject { put("m", id) })["readingProgress"]!!.jsonArray
            }
        }.map { it.jsonObject }
        toProgress(originId, mediaId, id, rows)
    }

    override suspend fun nextUnread(originId: String, mediaId: String): ReadingProgressEntity? =
        getProgressForMedia(originId, mediaId).filter { !it.completed }.maxByOrNull { it.updatedAt }

    override suspend fun getProgressSince(since: Long): List<ReadingProgressEntity> = read(emptyList()) {
        val started = libraryItems().mapNotNull { item ->
            val origin = originOf(item) ?: return@mapNotNull null
            val rows = item["readingProgress"]!!.jsonArray.map { it.jsonObject }.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            Title(item.str("id"), origin, item.str("externalId")) to rows
        }
        prefetchChapters(started.map { it.first })
        started.flatMap { (t, rows) -> toProgress(t.originId, t.mediaId, t.coreId, rows) }.filter { it.updatedAt >= since }
    }

    private data class Title(val coreId: String, val originId: String, val mediaId: String) {
        val key get() = "$coreId\u001f$originId\u001f$mediaId"
    }

    // Many titles' chapter lists in one request each batch; one request per title made the first library load slow.
    private suspend fun prefetchChapters(titles: List<Title>) {
        for (batch in titles.filter { !chapterIds.containsKey(it.key) }.chunked(40)) {
            val data = try {
                perSource { per ->
                    val vars = buildJsonObject {
                        batch.forEachIndexed { i, t ->
                            put("m$i", t.coreId)
                            val extension = if (per) parseOrigin(t.originId)?.let { (type, pkg) -> runCatching { CoreExtensions.id(app, pkg, type) }.getOrNull() } else null
                            extension?.let { put("e$i", it); put("x$i", t.mediaId) }
                        }
                    }
                    val params = batch.indices.joinToString(", ") { i -> if (per) "\$m$i: ID!, \$e$i: ID, \$x$i: String" else "\$m$i: ID!" }
                    val fields = batch.indices.joinToString(" ") { i ->
                        if (per) "c$i: chapters(mediaId: \$m$i, extensionId: \$e$i, externalId: \$x$i) { id externalId }" else "c$i: chapters(mediaId: \$m$i) { id externalId }"
                    }
                    q("query Chapters($params) { $fields }", vars)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Each title then asks on its own, so one bad title doesn't hide the others' progress.
                Log.w(TAG, "batched chapter lists failed", e)
                continue
            }
            batch.forEachIndexed { i, t -> (data["c$i"] as? JsonArray)?.let { chapterIds[t.key] = it.chapterMap() } }
        }
    }


    /** Saves a finished reading session; the core turns these into history and stats and syncs them. */
    suspend fun recordSession(s: ReadingSession) {
        write("save the reading session", quiet = true) {
            val id = coreId(s.originId, s.mediaId, create = true) ?: return@write
            val start = chapterId(id, s.originId, s.mediaId, s.startUnitId)
            val end = chapterId(id, s.originId, s.mediaId, s.endUnitId)
            q("mutation Session(\$in: ReadingSessionInput!) { recordReadingSession(input: \$in) { id } }", buildJsonObject {
                put("in", buildJsonObject {
                    put("id", s.id); put("mediaId", id)
                    start?.let { put("startChapterId", it) }
                    end?.let { put("endChapterId", it) }
                    put("startPage", s.startPage); put("endPage", s.endPage)
                    put("startedAt", java.time.Instant.ofEpochMilli(s.startedAt).toString())
                    put("endedAt", java.time.Instant.ofEpochMilli(s.endedAt).toString())
                    put("durationMs", (s.endedAt - s.startedAt).coerceAtMost(ReadingSessions.GAP_MS).toInt())
                    put("chapters", s.units.coerceAtLeast(1))
                })
            })
        }
    }


    private suspend fun toProgress(originId: String, mediaId: String, coreId: String, rows: List<JsonObject>): List<ReadingProgressEntity> {
        if (rows.isEmpty()) return emptyList()
        val units = chapters(coreId, originId, mediaId).entries.associate { (unit, chapter) -> chapter to unit }
        return rows.mapNotNull { row ->
            val unit = units[row.str("chapterId")] ?: return@mapNotNull null
            ReadingProgressEntity(
                originId = originId,
                mediaId = mediaId,
                unitId = unit,
                progress = row.str("progress").toFloat(),
                completed = row.str("completed") == "true",
                positionSeconds = row.strOrNull("positionSeconds")?.toDouble(),
                durationSeconds = row.strOrNull("durationSeconds")?.toDouble(),
                updatedAt = ServerSync.millis(row.strOrNull("updatedAt")) ?: 0L,
            )
        }
    }

    /** The core's ID for a phone title. With [create], a title the core doesn't have yet is fetched into it. */
    private suspend fun coreId(originId: String, mediaId: String, create: Boolean): String? {
        val key = "$originId\u001f$mediaId"
        mediaIds[key]?.let { return it }
        libraryItems()
        mediaIds[key]?.let { return it }
        if (!create) return null
        val (type, packageName) = parseOrigin(originId) ?: return null
        val extension = CoreExtensions.id(app, packageName, type)
        // The phone's entry may be any of the title's sources; the core finds the title either way.
        val media = q("query Resolve(\$e: ID!, \$x: String!) { resolveMedia(extensionId: \$e, externalId: \$x) { id } }",
            buildJsonObject { put("e", extension); put("x", mediaId) })["resolveMedia"]!!.jsonObject
        val id = media.str("id")
        mediaIds[key] = id
        return id
    }

    /**
     * Phone unit ID (the chapter's source URL) to the core's chapter ID, for the source this phone reads
     * the title through. Read from what the core stored; media(id) would also mark the title as viewed.
     */
    private suspend fun chapters(coreId: String, originId: String, mediaId: String): Map<String, String> {
        val key = "$coreId\u001f$originId\u001f$mediaId"
        chapterIds[key]?.let { return it }
        val list = perSource { per ->
            val parsed = parseOrigin(originId)
            if (per && parsed != null) {
                q("query Chapters(\$m: ID!, \$e: ID, \$x: String) { chapters(mediaId: \$m, extensionId: \$e, externalId: \$x) { id externalId } }",
                    buildJsonObject { put("m", coreId); put("e", CoreExtensions.id(app, parsed.second, parsed.first)); put("x", mediaId) })
            } else {
                q("query Chapters(\$m: ID!) { chapters(mediaId: \$m) { id externalId } }", buildJsonObject { put("m", coreId) })
            }
        }
        return (list["chapters"] as? JsonArray).orEmpty().chapterMap().also { chapterIds[key] = it }
    }

    // A chapter the source added since the core last looked needs the core to fetch the list again.
    private suspend fun chapterId(coreId: String, originId: String, mediaId: String, unitId: String): String? {
        chapters(coreId, originId, mediaId)[unitId]?.let { return it }
        val (type, packageName) = parseOrigin(originId) ?: return null
        q("query Resolve(\$e: ID!, \$x: String!) { resolveMedia(extensionId: \$e, externalId: \$x, syncChapters: true) { id } }",
            buildJsonObject { put("e", CoreExtensions.id(app, packageName, type)); put("x", mediaId) })
        chapterIds.remove("$coreId\u001f$originId\u001f$mediaId")
        return chapters(coreId, originId, mediaId)[unitId]
    }

    private fun List<kotlinx.serialization.json.JsonElement>.chapterMap(): Map<String, String> =
        map { it.jsonObject }.associate { it.str("externalId") to it.str("id") }

    private suspend fun libraryItems(): List<JsonObject> {
        recent?.takeIf { System.currentTimeMillis() - it.at < MEMO_MS }?.let { return it.items }
        val all = mutableListOf<JsonObject>()
        var offset = 0
        while (true) {
            val page = perSource { per ->
                q(
                    """query Library(${'$'}offset: Int!) {
                        library(filter: { inLibrary: true, contentFilter: false }, limit: 100, offset: ${'$'}offset) {
                            hasMore
                            items {
                                id externalId contentType title thumbnailUrl description status author artist genres addedAt lastViewedAt
                                source { packageName }
                                ${if (per) "sources { packageName externalId }" else ""}
                                folders { id }
                                readingProgress { $PROGRESS }
                            }
                        }
                    }""",
                    buildJsonObject { put("offset", offset) },
                )["library"]!!.jsonObject
            }
            val batch = page["items"]!!.jsonArray.map { it.jsonObject }
            all += batch
            if (page["hasMore"]?.jsonPrimitive?.content != "true" || batch.isEmpty()) break
            offset += batch.size
        }
        for (item in all) sourceKeys(item).forEach { mediaIds[it] = item.str("id") }
        recent = Memo(System.currentTimeMillis(), all)
        return all
    }

    /** `origin\u001fentry` for every source of a library title this phone could open it through, active first. */
    private fun sourceKeys(item: JsonObject): List<String> {
        val type = MediaContentType.entries.firstOrNull { it.name == item.str("contentType").uppercase() } ?: return emptyList()
        val keys = mutableListOf<String>()
        originOf(item)?.let { keys += "$it\u001f${item.str("externalId")}" }
        for (s in (item["sources"] as? JsonArray).orEmpty().map { it.jsonObject }) {
            val packageName = s.strOrNull("packageName")?.takeIf { it.isNotEmpty() } ?: continue
            keys += "local:${type.name.lowercase()}:$packageName\u001f${s.str("externalId")}"
        }
        return keys.distinct()
    }

    private fun parseOrigin(originId: String): Pair<MediaContentType, String>? {
        val parts = originId.split(":", limit = 3)
        if (parts.size != 3 || parts[0] != "local") return null
        val type = MediaContentType.entries.firstOrNull { it.name.lowercase() == parts[1] } ?: return null
        return type to parts[2]
    }

    private fun toEntity(item: JsonObject): LibraryMediaEntity? {
        val origin = originOf(item) ?: return null
        return LibraryMediaEntity(
            originId = origin,
            mediaId = item.str("externalId"),
            contentType = parseOrigin(origin)!!.first,
            title = item.str("title"),
            thumbnailUrl = Core.absolute(item.strOrNull("thumbnailUrl")),
            description = item.strOrNull("description"),
            status = item.strOrNull("status"),
            authorsCsv = item.strOrNull("author").orEmpty(),
            artistsCsv = item.strOrNull("artist").orEmpty(),
            genresCsv = (item["genres"] as? JsonArray)?.joinToString(",") { it.jsonPrimitive.content }.orEmpty(),
            addedAt = ServerSync.millis(item.strOrNull("addedAt")) ?: 0L,
            lastViewedAt = ServerSync.millis(item.strOrNull("lastViewedAt")),
        )
    }

    private fun JsonObject.folderIds(): Set<Long> =
        (this["folders"] as? JsonArray).orEmpty().mapNotNull { it.jsonObject.strOrNull("id")?.toLongOrNull() }.toSet()

    /** A failed read gives [fallback] and only logs; with [strict], callers that must tell "empty" from "failed" get the error. */
    private suspend fun <T> read(fallback: T, block: suspend () -> T): T = try {
        withContext(Dispatchers.IO) { block() }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        if (strict) throw e
        Log.w(TAG, "core read failed", e)
        fallback
    }

    /** A failed write tells the user; [quiet] ones (progress, saved every few pages) only log. */
    private suspend fun <T> write(what: String, quiet: Boolean = false, block: suspend () -> T): T? = try {
        withContext(Dispatchers.IO) { block() }.also { if (!quiet) Libraries.changed() }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        if (strict) throw e
        Log.w(TAG, "core write failed: $what", e)
        if (!quiet) withContext(Dispatchers.Main) { MokuToast.show("Couldn't $what: ${e.message}", long = true) }
        null
    } finally {
        // Cleared after the write too: finding the title's id inside it reloads the library from before the change.
        recent = null
    }

    private class Memo(val at: Long, val items: List<JsonObject>)

    companion object {
        // Titles with no source, like the core's local files, have nothing this phone can open them through.
        internal fun originOf(item: JsonObject): String? {
            val packageName = (item["source"] as? JsonObject)?.strOrNull("packageName") ?: return null
            val type = MediaContentType.entries.firstOrNull { it.name == item.str("contentType").uppercase() } ?: return null
            return "local:${type.name.lowercase()}:$packageName"
        }

        private const val TAG = "CoreLibrary"
        private const val MEMO_MS = 3_000L
        private const val PROGRESS = "chapterId progress completed positionSeconds durationSeconds updatedAt"
        @Volatile private var recent: Memo? = null
        private val mediaIds = ConcurrentHashMap<String, String>()
        private val chapterIds = ConcurrentHashMap<String, Map<String, String>>()
        // Whether the core takes per-source arguments; null until the first query finds out.
        @Volatile private var sourcesKnown: Boolean? = null
    }
}
