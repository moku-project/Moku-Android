package dev.moku.mobile.ui.search

import android.util.Log
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridLayoutInfo
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.moku.mobile.backend.BackendMedia
import dev.moku.mobile.backend.BackendPage
import dev.moku.mobile.ui.components.MediaPosterCard
import dev.moku.mobile.ui.components.SkeletonPosterGrid
import dev.moku.mobile.ui.components.rememberReselectGridState
import dev.moku.mobile.ui.theme.MokuSpacing
import dev.moku.mobile.ui.theme.MokuTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/** Titles a page at a time from one place: a source, or the titles Tsunagu has stored. */
internal class Feed(val key: String, val fetch: suspend (page: Int) -> BackendPage<BackendMedia>)

/** One feed's pages so far; items stays null until its first page answers. */
private data class FeedPages(val key: String, val items: List<BackendMedia>?, val page: Int = 0, val hasMore: Boolean = true)

// Each on-device source runs its extension's code; more than a few at once makes a phone crawl.
private const val PARALLEL_FEEDS = 4

// How many titles from the end of the grid the next page starts loading.
private const val PREFETCH = 12

/** Every feed's titles, one from each in turn with duplicates folded, loading further pages as the grid nears its end. */
@Composable
internal fun FeedGrid(
    feeds: List<Feed>,
    empty: String,
    onOpenMedia: (String, String) -> Unit,
    onLoading: (Boolean) -> Unit = {},
) {
    val pages = remember(feeds) { mutableStateListOf<FeedPages>() }
    var more by remember(feeds) { mutableStateOf(false) }
    val grid = rememberReselectGridState()

    LaunchedEffect(feeds) {
        grid.requestScrollToItem(0)
        pages.clear()
        pages.addAll(feeds.map { FeedPages(it.key, null) })
        fetchNext(feeds, pages)
        snapshotFlow { grid.layoutInfo.let { nearEnd(it) to it.totalItemsCount } }
            .distinctUntilChanged()
            .collect { (near, shown) ->
                // Nothing laid out yet reads as "near the end"; wait for the grid so a first page doesn't pull a second.
                if (near && shown > 0 && pages.any { it.hasMore }) {
                    more = true
                    fetchNext(feeds, pages)
                    more = false
                }
            }
    }

    val results by remember(pages) { derivedStateOf { dedupeMedia(interleave(pages.mapNotNull { it.items })) } }
    val loading = pages.any { it.items == null }
    LaunchedEffect(loading || more) { onLoading(loading || more) }

    when {
        results.isEmpty() && loading -> SkeletonPosterGrid(modifier = Modifier.padding(MokuSpacing.Sp4))
        results.isEmpty() -> FeedMessage(empty)
        else -> LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 110.dp),
            state = grid,
            contentPadding = PaddingValues(MokuSpacing.Sp4),
            horizontalArrangement = Arrangement.spacedBy(MokuSpacing.Sp3),
            verticalArrangement = Arrangement.spacedBy(MokuSpacing.Sp4),
        ) {
            items(results, key = { it.originId + "\u0000" + it.id }) { media ->
                MediaPosterCard(
                    title = media.title,
                    thumbnailUrl = media.thumbnailUrl,
                    subtitle = media.genres.firstOrNull(),
                    onClick = { onOpenMedia(media.originId, media.id) },
                )
            }
            if (more || loading) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Box(Modifier.fillMaxWidth().padding(MokuSpacing.Sp3), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(Modifier.size(20.dp), color = MokuTheme.colors.textFaint, strokeWidth = 2.dp)
                    }
                }
            }
        }
    }
}

@Composable
internal fun FeedMessage(text: String) {
    Box(Modifier.fillMaxSize().padding(MokuSpacing.Sp6), contentAlignment = Alignment.Center) {
        Text(text, color = MokuTheme.colors.textMuted, style = MaterialTheme.typography.bodyMedium)
    }
}

private fun nearEnd(info: LazyGridLayoutInfo): Boolean = (info.visibleItemsInfo.lastOrNull()?.index ?: -1) >= info.totalItemsCount - PREFETCH

/** The next page of every feed that has one; a feed that fails or comes back empty stops there. */
private suspend fun fetchNext(feeds: List<Feed>, pages: SnapshotStateList<FeedPages>) {
    val gate = Semaphore(PARALLEL_FEEDS)
    coroutineScope {
        feeds.forEachIndexed { i, feed ->
            val before = pages.getOrNull(i)?.takeIf { it.key == feed.key && it.hasMore } ?: return@forEachIndexed
            launch {
                val page = before.page + 1
                val got = gate.withPermit {
                    try {
                        withContext(Dispatchers.IO) { feed.fetch(page) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (t: Throwable) {
                        Log.w("Discover", "${feed.key} page $page failed", t)
                        null
                    }
                }
                val now = pages[i]
                pages[i] = FeedPages(feed.key, now.items.orEmpty() + got?.items.orEmpty(), page, got != null && got.hasNextPage && got.items.isNotEmpty())
            }
        }
    }
}
