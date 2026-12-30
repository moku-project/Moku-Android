package dev.moku.mobile.ui.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.moku.mobile.backend.MediaContentType
import dev.moku.mobile.ui.components.ChipRow
import dev.moku.mobile.ui.components.MokuChip
import dev.moku.mobile.ui.components.MokuSectionLabel
import dev.moku.mobile.ui.theme.MokuSpacing

/** Every installed source as chips, grouped by what it serves and narrowed by the search field, the way genres are picked. */
@Composable
internal fun SourcePicker(targets: List<Target>, query: String, chosen: String?, onPick: (String) -> Unit) {
    val shown = targets.filter { query.isEmpty() || it.option.name.contains(query, ignoreCase = true) }
    if (shown.isEmpty()) {
        FeedMessage("No source matches.")
        return
    }
    val groups = shown.groupBy { it.type }.toList().sortedBy { it.first.ordinal }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = MokuSpacing.Sp4, end = MokuSpacing.Sp4, bottom = MokuSpacing.Sp6),
        verticalArrangement = Arrangement.spacedBy(MokuSpacing.Sp5),
    ) {
        items(groups, key = { it.first.name }) { (type, list) ->
            Column(verticalArrangement = Arrangement.spacedBy(MokuSpacing.Sp2)) {
                if (groups.size > 1) MokuSectionLabel(typeLabel(type))
                ChipRow {
                    list.sortedBy { it.option.name.lowercase() }.forEach { t ->
                        MokuChip(t.option.name, selected = t.option.key == chosen) { onPick(t.option.key) }
                    }
                }
            }
        }
    }
}

private fun typeLabel(type: MediaContentType) = when (type) {
    MediaContentType.MANGA -> "Manga"
    MediaContentType.NOVEL -> "Novels"
    MediaContentType.ANIME -> "Anime"
}
