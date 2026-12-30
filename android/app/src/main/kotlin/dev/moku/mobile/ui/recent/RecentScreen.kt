package dev.moku.mobile.ui.recent

import android.content.Context
import android.text.format.DateFormat
import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import dev.moku.mobile.R
import dev.moku.mobile.backend.BackendMedia
import dev.moku.mobile.ui.components.MokuChip
import dev.moku.mobile.ui.components.MokuToast
import dev.moku.mobile.ui.components.RowCover
import dev.moku.mobile.ui.components.attempt
import dev.moku.mobile.ui.components.SkeletonRows
import dev.moku.mobile.ui.settings.GroupDivider
import dev.moku.mobile.ui.settings.SettingsGroup
import dev.moku.mobile.ui.settings.SettingsPage
import dev.moku.mobile.ui.settings.SettingsRow
import dev.moku.mobile.ui.theme.MokuSpacing
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

private const val TAG = "Recent"

private enum class Tab(val label: String) { HISTORY("History"), UPDATES("Updates") }

/** A day's rows, newest day first. */
private data class Day<T>(val label: String, val rows: List<T>)

/** What was read lately and what's new on library titles, the way Moku desktop's Recent page shows them. */
@Composable
fun RecentScreen(onBack: () -> Unit, onOpenMedia: (String, String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var tab by remember { mutableStateOf(Tab.HISTORY) }
    var history by remember { mutableStateOf<Result<List<HistoryEntry>>?>(null) }
    var updates by remember { mutableStateOf<Result<List<UpdateEntry>>?>(null) }
    var run by remember { mutableStateOf<UpdateRun?>(null) }

    LaunchedEffect(Unit) { history = attempt(TAG) { RecentData.history(context) } }
    LaunchedEffect(Unit) { updates = attempt(TAG) { RecentData.updates(context) } }
    // Follows a running update until it ends, then shows what it found.
    LaunchedEffect(run?.running) {
        if (run?.running != true) {
            run = attempt(TAG) { RecentData.updateRun(context) }.getOrNull()
            if (run?.running != true) return@LaunchedEffect
        }
        while (true) {
            delay(1_000)
            val now = attempt(TAG) { RecentData.updateRun(context) }.getOrNull() ?: continue
            run = now
            if (!now.running) {
                updates = attempt(TAG) { RecentData.updates(context) }
                if (now.found > 0) MokuToast.show(if (now.found == 1) "1 new chapter" else "${now.found} new chapters")
                break
            }
        }
    }

    fun check() = scope.launch {
        val started = attempt(TAG) { RecentData.startUpdate(context) }
        when {
            started.isFailure -> MokuToast.show("Couldn't check for updates: ${started.exceptionOrNull()?.message}")
            started.getOrNull() != true -> MokuToast.show("An update is already running")
        }
        run = attempt(TAG) { RecentData.updateRun(context) }.getOrNull()
    }

    SettingsPage("Recent", onBack = onBack) {
        item("tabs") {
            Row(horizontalArrangement = Arrangement.spacedBy(MokuSpacing.Sp2)) {
                Tab.entries.forEach { t -> MokuChip(t.label, selected = tab == t) { tab = t } }
            }
        }
        when (tab) {
            Tab.HISTORY -> days(context, history, "Nothing read yet. Titles you read or watch on any paired device show up here.", { it.at }) { e ->
                SettingsRow(
                    e.media.title,
                    subtitle = listOfNotNull(e.unit, duration(e.durationMs)).joinToString(" · "),
                    value = DateFormat.getTimeFormat(context).format(e.at),
                    leading = { RowCover(e.media.thumbnailUrl) },
                    onClick = { open(e.media, onOpenMedia) },
                )
            }
            Tab.UPDATES -> {
                item("check") {
                    val r = run
                    SettingsGroup {
                        SettingsRow(
                            if (r?.running == true) "Checking ${r.done} of ${r.total}" else "Check for new chapters",
                            icon = R.drawable.ph_arrows_clockwise_light,
                            subtitle = if (r?.running == true) r.current else "Asks each library title's source for new chapters and episodes",
                            onClick = if (r?.running == true) null else ({ check() }),
                        )
                    }
                }
                days(context, updates, "No new chapters yet.", { it.at }) { e ->
                    SettingsRow(
                        e.media.title,
                        subtitle = e.unit,
                        value = if (e.read) "Read" else null,
                        leading = { RowCover(e.media.thumbnailUrl) },
                        onClick = { open(e.media, onOpenMedia) },
                    )
                }
            }
        }
    }
}

/** Rows grouped by the day they happened, one card per day. */
private fun <T> androidx.compose.foundation.lazy.LazyListScope.days(
    context: Context,
    entries: Result<List<T>>?,
    empty: String,
    at: (T) -> Long,
    row: @Composable (T) -> Unit,
) {
    when {
        entries == null -> item("loading") { SkeletonRows(4) }
        entries.isFailure -> item("failed") {
            SettingsGroup { SettingsRow("Couldn't load this", icon = R.drawable.ph_warning_circle_light, subtitle = entries.exceptionOrNull()?.message, danger = true) }
        }
        entries.getOrThrow().isEmpty() -> item("empty") { SettingsGroup { SettingsRow(empty) } }
        else -> byDay(context, entries.getOrThrow(), at).forEach { day ->
            item(day.label) {
                SettingsGroup(day.label) {
                    day.rows.forEachIndexed { i, e ->
                        if (i > 0) GroupDivider()
                        row(e)
                    }
                }
            }
        }
    }
}

private fun <T> byDay(context: Context, entries: List<T>, at: (T) -> Long): List<Day<T>> {
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    return entries.sortedByDescending(at).groupBy { Instant.ofEpochMilli(at(it)).atZone(zone).toLocalDate() }.map { (date, rows) ->
        val label = when (date) {
            today -> "Today"
            today.minusDays(1) -> "Yesterday"
            else -> DateUtils.formatDateTime(context, at(rows.first()), DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_ALL)
        }
        Day(label, rows)
    }
}

private fun open(media: BackendMedia, onOpenMedia: (String, String) -> Unit) = onOpenMedia(media.originId, media.id)

private fun duration(ms: Long): String? {
    val minutes = ms / 60_000
    return when {
        minutes < 1 -> null
        minutes < 60 -> "$minutes min"
        else -> "${minutes / 60} h ${minutes % 60} min"
    }
}
