package dev.moku.mobile.ui.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import dev.moku.mobile.R
import dev.moku.mobile.backend.ContentBackend
import dev.moku.mobile.backend.FilteredContentBackend
import dev.moku.mobile.backend.MediaContentType
import dev.moku.mobile.library.ContentFilterDao
import dev.moku.mobile.library.ContentFilterRule
import dev.moku.mobile.library.LocalLibraryDatabase
import dev.moku.mobile.remote.ServerSession
import dev.moku.mobile.ui.components.ContentTypeFilter
import dev.moku.mobile.ui.components.ContentTypeFilterController
import dev.moku.mobile.ui.components.MokuChip
import dev.moku.mobile.ui.components.MokuHeaderAction
import dev.moku.mobile.ui.components.MokuSearchField
import dev.moku.mobile.ui.components.MokuTopBar
import dev.moku.mobile.ui.components.SkeletonPosterGrid
import dev.moku.mobile.ui.theme.MokuSpacing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

internal data class Target(val option: SourceOption, val type: MediaContentType)

/** Where Discover is looking: every source at once, picking a source, one source on its own, or stored titles by genre. */
private sealed interface Mode {
    data object All : Mode
    data object Genres : Mode
    data class Sources(val current: String?) : Mode
    data class One(val key: String) : Mode
}

/** Popular titles or search results from every source with duplicates merged, one source, or titles by genre. */
@Composable
fun SearchScreen(
    onOpenMedia: (String, String) -> Unit = { _, _ -> },
    onOpenExtensions: () -> Unit = {},
) {
    val context = LocalContext.current
    val filterDao = remember { ContentFilterDao(LocalLibraryDatabase.get(context)) }
    var query by remember { mutableStateOf("") }
    var settled by remember { mutableStateOf("") }
    var refresh by remember { mutableIntStateOf(0) }
    var mode by remember { mutableStateOf<Mode>(Mode.All) }
    var targets by remember { mutableStateOf<List<Target>?>(null) }
    var rules by remember { mutableStateOf<List<ContentFilterRule>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }

    val activeType = ContentTypeFilterController.current
    val serverMode by ServerSession.serverMode.collectAsState()
    val level = ContentFilterController.level

    LaunchedEffect(query) {
        if (query.isNotBlank()) delay(500)
        settled = query.trim()
    }
    LaunchedEffect(activeType, refresh, serverMode) {
        // Discover still works without the filter when the library database won't open.
        rules = try {
            filterDao.getAll()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("SearchScreen", "reading filter rules", e)
            emptyList()
        }
        val types = activeType.mediaType?.let(::listOf) ?: listOf(MediaContentType.MANGA, MediaContentType.NOVEL, MediaContentType.ANIME)
        targets = types.flatMap { type -> SearchBackends.options(context, type).map { Target(it, type) } }
    }

    val list = targets
    val one = (mode as? Mode.One)?.let { m -> list?.firstOrNull { it.option.key == m.key } }
    val sourceKey = (mode as? Mode.One)?.key ?: (mode as? Mode.Sources)?.current
    val sourceName = list?.firstOrNull { it.option.key == sourceKey }?.option?.name

    Column(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
        MokuTopBar(
            title = "Discover",
            trailing = {
                MokuHeaderAction(R.drawable.ph_arrows_clockwise, "Refresh", active = loading) { refresh++ }
                MokuHeaderAction(R.drawable.ph_puzzle_piece, "Extensions", onClick = onOpenExtensions)
            },
        )

        MokuSearchField(
            value = query,
            onValueChange = { query = it },
            placeholder = when {
                mode == Mode.Genres -> "Find a genre or tag"
                mode is Mode.Sources -> "Find a source"
                one != null -> "Search ${one.option.name}"
                activeType == ContentTypeFilter.ALL -> "Search everything"
                else -> "Search ${activeType.label.lowercase()}"
            },
            modifier = Modifier.padding(start = MokuSpacing.Sp4, end = MokuSpacing.Sp4, bottom = MokuSpacing.Sp2),
        )

        LazyRow(
            contentPadding = PaddingValues(horizontal = MokuSpacing.Sp4),
            horizontalArrangement = Arrangement.spacedBy(MokuSpacing.Sp2),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(bottom = MokuSpacing.Sp2),
        ) {
            item("all") { MokuChip("All sources", selected = mode == Mode.All) { mode = Mode.All } }
            item("genres") { MokuChip("Genres", selected = mode == Mode.Genres) { mode = Mode.Genres } }
            item("sources") { MokuChip(sourceName ?: "Sources", selected = mode is Mode.Sources || one != null) { mode = Mode.Sources(sourceKey) } }
        }

        when {
            mode == Mode.Genres -> GenreBrowse(settled, activeType.mediaType, refresh, onClearQuery = { query = "" }, onOpenMedia, onLoading = { loading = it })
            list == null -> SkeletonPosterGrid(modifier = Modifier.padding(MokuSpacing.Sp4))
            list.isEmpty() -> FeedMessage(
                if (ServerSession.active) "${ServerSession.current?.name ?: "The server"} has no sources for this yet." else "No sources installed. Add some from Extensions.",
            )
            mode is Mode.Sources -> SourcePicker(list, query.trim(), sourceKey) { key ->
                query = ""
                mode = Mode.One(key)
            }
            one != null -> {
                val backend by produceState<Result<ContentBackend>?>(null, one, rules, level) {
                    value = null
                    value = try {
                        Result.success(FilteredContentBackend(SearchBackends.backend(context, one.option, one.type), rules, level))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (t: Throwable) {
                        android.util.Log.w("SearchScreen", "${one.option.name} failed to load", t)
                        Result.failure(t)
                    }
                }
                val b = backend
                when {
                    b == null -> SkeletonPosterGrid(modifier = Modifier.padding(MokuSpacing.Sp4))
                    b.isFailure -> FeedMessage("Couldn't load ${one.option.name}: ${b.exceptionOrNull()?.message}")
                    else -> SourceBrowse(b.getOrThrow(), settled, refresh, onOpenMedia, onLoading = { loading = it })
                }
            }
            else -> {
                val feeds = remember(list, settled, rules, level, refresh) {
                    list.map { t ->
                        Feed(t.option.key) { page ->
                            val backend = FilteredContentBackend(SearchBackends.backend(context, t.option, t.type), rules, level)
                            if (settled.isEmpty()) backend.popularMedia(page) else backend.search(settled, page)
                        }
                    }
                }
                FeedGrid(feeds, "No results.", onOpenMedia, onLoading = { loading = it })
            }
        }
    }
}
