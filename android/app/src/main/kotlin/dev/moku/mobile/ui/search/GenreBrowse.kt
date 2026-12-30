package dev.moku.mobile.ui.search

import android.content.Context
import android.util.Log
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import dev.moku.mobile.backend.BackendMedia
import dev.moku.mobile.backend.BackendPage
import dev.moku.mobile.backend.MediaContentType
import dev.moku.mobile.library.Libraries
import dev.moku.mobile.remote.str
import dev.moku.mobile.remote.strOrNull
import dev.moku.mobile.ui.components.ChipRow
import dev.moku.mobile.ui.components.MokuChip
import dev.moku.mobile.ui.components.MokuSectionLabel
import dev.moku.mobile.ui.components.SkeletonRows
import dev.moku.mobile.ui.settings.ActionChip
import dev.moku.mobile.ui.theme.MokuSpacing
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

private data class Tag(val name: String, val kind: String?, val count: Int)

// Tsunagu's spelling of a series' status, as titlesByGenre matches it.
private val STATUSES = listOf("ONGOING" to "Ongoing", "COMPLETED" to "Completed", "HIATUS" to "Hiatus", "CANCELLED" to "Cancelled", "UPCOMING" to "Upcoming")
private const val THEMES_SHOWN = 12
private const val PAGE = 60

/** Titles Tsunagu has stored, picked by genre, tag and status, the way Moku desktop's Genres tab does it. */
@Composable
internal fun GenreBrowse(
    query: String,
    type: MediaContentType?,
    refresh: Int,
    onClearQuery: () -> Unit,
    onOpenMedia: (String, String) -> Unit,
    onLoading: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    var tags by remember { mutableStateOf<Result<List<Tag>>?>(null) }
    var found by remember { mutableStateOf<List<Tag>?>(null) }
    var chosen by remember { mutableStateOf(emptyList<String>()) }
    var statuses by remember { mutableStateOf(emptyList<String>()) }
    var picking by remember { mutableStateOf(true) }

    LaunchedEffect(type, refresh) {
        tags = null
        tags = runCatchingQuery { titleTags(context, type, "", 500) }
    }
    LaunchedEffect(type, query) {
        found = if (query.isEmpty()) null else runCatchingQuery { titleTags(context, type, query, 40) }.getOrNull()
    }

    fun toggleTag(name: String) {
        chosen = if (name in chosen) chosen - name else chosen + name
        if (query.isNotEmpty()) {
            onClearQuery()
            picking = false
        }
    }
    fun toggleStatus(value: String) {
        statuses = if (value in statuses) statuses - value else statuses + value
    }

    val anything = chosen.isNotEmpty() || statuses.isNotEmpty()
    if (anything && !picking && query.isEmpty()) {
        val feeds = remember(chosen, statuses, type, refresh) {
            listOf(Feed("genres") { page -> titlesByGenre(context, chosen, statuses, type, page) })
        }
        Column {
            LazyRow(
                contentPadding = PaddingValues(horizontal = MokuSpacing.Sp4),
                horizontalArrangement = Arrangement.spacedBy(MokuSpacing.Sp2),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(bottom = MokuSpacing.Sp2),
            ) {
                items(statuses, key = { "status:$it" }) { s -> MokuChip(statusLabel(s), selected = true) { toggleStatus(s) } }
                items(chosen, key = { "tag:$it" }) { t -> MokuChip(t, selected = true) { toggleTag(t) } }
                item("edit") { MokuChip("Edit", selected = false) { picking = true } }
            }
            FeedGrid(
                feeds,
                if (chosen.size > 1) "No stored title has all of these." else "No stored title has this yet.",
                onOpenMedia,
                onLoading,
            )
        }
        return
    }

    LaunchedEffect(Unit) { onLoading(false) }
    val all = tags
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = MokuSpacing.Sp4, end = MokuSpacing.Sp4, bottom = MokuSpacing.Sp6),
        verticalArrangement = Arrangement.spacedBy(MokuSpacing.Sp3),
    ) {
        if (anything) {
            item("show") { ActionChip("Show titles", accent = true) { picking = false } }
        }
        item("statuses") {
            Section("Status") {
                STATUSES.forEach { (value, label) -> MokuChip(label, selected = value in statuses) { toggleStatus(value) } }
            }
        }
        val shown = found
        when {
            shown != null -> item("found") { TagSection("Matches", shown, chosen, "No genre or tag matches.", ::toggleTag) }
            all == null -> item("loading") { SkeletonRows(3) }
            all.isFailure -> item("failed") { FeedMessage("Couldn't load genres: ${all.exceptionOrNull()?.message}") }
            else -> {
                val list = all.getOrThrow()
                // Ones already picked stay offered even when the list leaves them out.
                val extra = chosen.filter { name -> list.none { it.name == name } }.map { Tag(it, null, 0) }
                val genres = list.filter { it.kind == "GENRE" || it.kind == "DEMOGRAPHIC" } + extra
                val themes = list.filter { it.kind == "THEME" }.take(THEMES_SHOWN)
                item("genres") {
                    TagSection("Genres", genres, chosen, "No genres yet. Tsunagu learns them from titles in the library and ones it has seen.", ::toggleTag)
                }
                if (themes.isNotEmpty()) item("themes") { TagSection("Themes", themes, chosen, "", ::toggleTag) }
            }
        }
    }
}

@Composable
private fun Section(label: String, chips: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(MokuSpacing.Sp2)) {
        MokuSectionLabel(label)
        ChipRow(chips)
    }
}

@Composable
private fun TagSection(label: String, tags: List<Tag>, chosen: List<String>, empty: String, onToggle: (String) -> Unit) {
    if (tags.isEmpty()) {
        Column(verticalArrangement = Arrangement.spacedBy(MokuSpacing.Sp2)) {
            MokuSectionLabel(label)
            FeedMessage(empty)
        }
        return
    }
    Section(label) {
        tags.forEach { t -> MokuChip(t.name, selected = t.name in chosen, count = t.count.takeIf { it > 0 && t.name !in chosen }) { onToggle(t.name) } }
    }
}

private fun statusLabel(value: String) = STATUSES.firstOrNull { it.first == value }?.second ?: value

private suspend fun <T> runCatchingQuery(block: suspend () -> T): Result<T> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (t: Throwable) {
    Log.w("Discover", "genre query failed", t)
    Result.failure(t)
}

private suspend fun titleTags(context: Context, type: MediaContentType?, search: String, limit: Int): List<Tag> {
    val data = Libraries.query(
        context,
        "query TitleTags(\$contentType: ContentType, \$search: String, \$limit: Int) { titleTags(contentType: \$contentType, search: \$search, limit: \$limit) { name kind count } }",
        buildJsonObject {
            type?.let { put("contentType", it.name) }
            put("search", search)
            put("limit", limit)
        },
    )
    return data["titleTags"]!!.jsonArray.map { it.jsonObject.let { o -> Tag(o.str("name"), o.strOrNull("kind"), o.str("count").toInt()) } }
}

private suspend fun titlesByGenre(context: Context, genres: List<String>, statuses: List<String>, type: MediaContentType?, page: Int): BackendPage<BackendMedia> {
    val data = Libraries.query(
        context,
        """query TitlesByGenre(${'$'}genres: [String!]!, ${'$'}statuses: [String!], ${'$'}contentType: ContentType, ${'$'}limit: Int, ${'$'}offset: Int) {
            titlesByGenre(genres: ${'$'}genres, matchAll: true, statuses: ${'$'}statuses, contentType: ${'$'}contentType, limit: ${'$'}limit, offset: ${'$'}offset) {
                hasMore
                items { ${Libraries.MEDIA_FIELDS} }
            }
        }""",
        buildJsonObject {
            putJsonArray("genres") { genres.forEach { add(it) } }
            if (statuses.isNotEmpty()) putJsonArray("statuses") { statuses.forEach { add(it) } }
            type?.let { put("contentType", it.name) }
            put("limit", PAGE)
            put("offset", (page - 1) * PAGE)
        },
    )
    val result = data["titlesByGenre"]!!.jsonObject
    return BackendPage(result["items"]!!.jsonArray.mapNotNull { Libraries.media(it.jsonObject) }, result.strOrNull("hasMore") == "true")
}
