package dev.moku.mobile.ui.search

import android.util.Log
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.moku.mobile.backend.BackendFilter
import dev.moku.mobile.backend.ContentBackend
import dev.moku.mobile.ui.components.ChipRow
import dev.moku.mobile.ui.components.MokuChip
import dev.moku.mobile.ui.components.MokuSectionLabel
import dev.moku.mobile.ui.library.SheetBody
import dev.moku.mobile.ui.settings.ActionChip
import dev.moku.mobile.ui.settings.TextInput
import dev.moku.mobile.ui.theme.MokuSpacing
import dev.moku.mobile.ui.theme.MokuTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private enum class Listing(val label: String) { POPULAR("Popular"), LATEST("Latest") }

/** One source on its own: its popular or latest list, or a search through its own filters. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SourceBrowse(
    backend: ContentBackend,
    query: String,
    refresh: Int,
    onOpenMedia: (String, String) -> Unit,
    onLoading: (Boolean) -> Unit,
) {
    val can = backend.capabilities
    var listing by remember(backend) { mutableStateOf(Listing.POPULAR) }
    // Null while the source's own defaults apply.
    var applied by remember(backend) { mutableStateOf<List<BackendFilter>?>(null) }
    var editing by remember(backend) { mutableStateOf(false) }
    val defaults by produceState<List<BackendFilter>?>(null, backend) {
        if (!can.supportsFilters) return@produceState
        value = try {
            withContext(Dispatchers.IO) { backend.filterOptions() }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.w("Discover", "${backend.displayName} filters failed", t)
            null
        }
    }

    val feeds = remember(backend, listing, applied, query, refresh) {
        listOf(
            Feed(backend.originId) { page ->
                val filters = applied
                when {
                    query.isNotEmpty() || filters != null -> backend.search(query, page, filters.orEmpty())
                    listing == Listing.LATEST -> backend.latestUpdates(page)
                    else -> backend.popularMedia(page)
                }
            },
        )
    }

    Column {
        LazyRow(
            contentPadding = PaddingValues(horizontal = MokuSpacing.Sp4),
            horizontalArrangement = Arrangement.spacedBy(MokuSpacing.Sp2),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(bottom = MokuSpacing.Sp2),
        ) {
            Listing.entries.filter { it != Listing.LATEST || can.supportsLatest }.forEach { l ->
                item(l.name) {
                    MokuChip(l.label, selected = query.isEmpty() && applied == null && listing == l) {
                        listing = l
                        applied = null
                    }
                }
            }
            if (!defaults.isNullOrEmpty()) {
                item("filters") { MokuChip("Filters", selected = applied != null) { editing = true } }
            }
        }
        FeedGrid(feeds, if (query.isEmpty()) "Nothing here." else "No results.", onOpenMedia, onLoading)
    }

    val start = defaults
    if (editing && start != null) {
        ModalBottomSheet(
            onDismissRequest = { editing = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = MokuTheme.colors.bgSurface,
        ) {
            var draft by remember { mutableStateOf(applied ?: start) }
            SheetBody("Filters", trailing = {
                Row(horizontalArrangement = Arrangement.spacedBy(MokuSpacing.Sp2)) {
                    ActionChip("Reset") { draft = start }
                    ActionChip("Apply", accent = true) {
                        applied = draft.takeIf { it != start }
                        editing = false
                    }
                }
            }) {
                Column(
                    Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(MokuSpacing.Sp3),
                ) {
                    FilterList(draft) { draft = it }
                }
            }
        }
    }
}

private val BackendFilter.isChip get() = this is BackendFilter.CheckBox || this is BackendFilter.TriState

/** A source's filters; check boxes and tri-states that sit next to each other wrap together as chips. */
@Composable
private fun FilterList(filters: List<BackendFilter>, onChange: (List<BackendFilter>) -> Unit) {
    fun set(i: Int, f: BackendFilter) = onChange(filters.toMutableList().also { it[i] = f })
    var i = 0
    while (i < filters.size) {
        if (filters[i].isChip) {
            var end = i
            while (end < filters.size && filters[end].isChip) end++
            val run = i until end
            ChipRow { run.forEach { j -> FilterChip(filters[j]) { set(j, it) } } }
            i = end
        } else {
            val j = i
            FilterBlock(filters[j]) { set(j, it) }
            i++
        }
    }
}

@Composable
private fun FilterChip(f: BackendFilter, onChange: (BackendFilter) -> Unit) {
    when (f) {
        is BackendFilter.CheckBox -> MokuChip(f.name, selected = f.state) { onChange(f.copy(state = !f.state)) }
        // Tachiyomi's tri-state: 0 ignores, 1 includes, 2 excludes.
        is BackendFilter.TriState -> MokuChip(if (f.state == 2) "Not ${f.name}" else f.name, selected = f.state != 0) {
            onChange(f.copy(state = (f.state + 1) % 3))
        }
        else -> Unit
    }
}

@Composable
private fun FilterBlock(f: BackendFilter, onChange: (BackendFilter) -> Unit) {
    when (f) {
        is BackendFilter.Header -> if (f.name.isNotBlank()) MokuSectionLabel(f.name)
        is BackendFilter.Separator -> Spacer(Modifier.height(MokuSpacing.Sp2))
        is BackendFilter.Text -> TextInput(f.state, { onChange(f.copy(state = it)) }, f.name, Modifier.fillMaxWidth())
        is BackendFilter.Select -> Labeled(f.name) {
            ChipRow { f.values.forEachIndexed { k, v -> MokuChip(v, selected = f.state == k) { onChange(f.copy(state = k)) } } }
        }
        is BackendFilter.Sort -> Labeled(f.name) {
            ChipRow {
                f.values.forEachIndexed { k, v ->
                    val on = f.index == k
                    MokuChip(if (on) "$v ${if (f.ascending == true) "↑" else "↓"}" else v, selected = on) {
                        onChange(if (on) f.copy(ascending = f.ascending != true) else f.copy(index = k, ascending = f.ascending ?: false))
                    }
                }
            }
        }
        is BackendFilter.Group -> Labeled(f.name) { FilterList(f.children) { onChange(f.copy(children = it)) } }
        is BackendFilter.CheckBox, is BackendFilter.TriState -> ChipRow { FilterChip(f, onChange) }
    }
}

@Composable
private fun Labeled(label: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(MokuSpacing.Sp2)) {
        if (label.isNotBlank()) MokuSectionLabel(label)
        content()
    }
}
