package dev.moku.mobile.ui.home

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.unit.sp
import dev.moku.mobile.ui.components.MokuButton
import dev.moku.mobile.ui.components.MokuCard
import dev.moku.mobile.ui.components.MokuSectionHeader
import dev.moku.mobile.ui.components.MediaPosterCard
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import dev.moku.mobile.backend.MediaContentType
import dev.moku.mobile.ui.components.rememberReselectListState
import dev.moku.mobile.ui.components.pressable
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import dev.moku.mobile.library.Libraries
import dev.moku.mobile.remote.ServerSession
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import dev.moku.mobile.R
import dev.moku.mobile.ui.components.MokuHeaderAction
import dev.moku.mobile.ui.components.MokuSectionLabel
import dev.moku.mobile.ui.components.MokuTopBar
import dev.moku.mobile.ui.theme.MokuRadius
import dev.moku.mobile.ui.theme.MokuSpacing
import dev.moku.mobile.ui.theme.MokuText
import dev.moku.mobile.ui.theme.MokuTheme

private val Streak = Color(0xFFFB923C)

@Composable
fun HomeScreen(
    onSearchClick: () -> Unit = {},
    onExtensionsClick: () -> Unit = {},
    onOpenRecent: () -> Unit = {},
    onOpenMedia: (String, String) -> Unit = { _, _ -> },
) {
    val context = LocalContext.current
    var state by remember { mutableStateOf(HomeState()) }
    var reloadToken by remember { mutableIntStateOf(0) }
    val colors = MokuTheme.colors

    val serverMode by ServerSession.serverMode.collectAsState()
    val libraryChanges by Libraries.changes.collectAsState()
    LaunchedEffect(reloadToken, serverMode, libraryChanges) {
        state = HomeDataLoader.load(context)
    }

    Column(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
        MokuTopBar(
            title = "Home",
            trailing = {
                MokuHeaderAction(R.drawable.ph_clock, "Recent", onClick = onOpenRecent)
                MokuHeaderAction(R.drawable.ph_magnifying_glass, "Search", onClick = onSearchClick)
                MokuHeaderAction(R.drawable.ph_puzzle_piece, "Extensions", onClick = onExtensionsClick)
            },
        )

        if (state.error != null) {
            Column(
                Modifier.fillMaxSize().padding(MokuSpacing.Sp6),
                verticalArrangement = Arrangement.spacedBy(MokuSpacing.Sp3, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(state.error!!, style = MokuText.sub, color = colors.textMuted)
                MokuButton("Retry") { reloadToken++ }
            }
            return@Column
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            state = rememberReselectListState(),
            contentPadding = PaddingValues(top = MokuSpacing.Sp1, bottom = MokuSpacing.Sp6),
            verticalArrangement = Arrangement.spacedBy(28.dp),
        ) {
            val featured = state.continueReading.firstOrNull()
            if (featured == null && state.totalChapters == 0 && state.recentlyAdded.isEmpty()) {
                item { WelcomeCard(onSearchClick, onExtensionsClick, Modifier.padding(horizontal = MokuSpacing.Sp4)) }
                return@LazyColumn
            }
            item {
                Column(Modifier.padding(horizontal = MokuSpacing.Sp4), verticalArrangement = Arrangement.spacedBy(MokuSpacing.Sp3)) {
                    if (featured != null) ContinueCard(featured, onOpenMedia)
                    StatsStrip(state)
                }
            }
            val more = state.continueReading.drop(1)
            if (more.isNotEmpty()) {
                item {
                    Shelf("Jump back in", more, key = { "${it.media.originId}/${it.media.mediaId}" }, trailing = "See all", onTrailing = onOpenRecent) { item ->
                        MediaPosterCard(item.media.title, item.media.thumbnailUrl, null, Modifier.width(112.dp), progress = item.progress.takeIf { it > 0f }) {
                            onOpenMedia(item.media.originId, item.media.mediaId)
                        }
                    }
                }
            }
            if (state.recentlyAdded.isNotEmpty()) {
                item {
                    Shelf("Added recently", state.recentlyAdded, key = { "${it.originId}/${it.mediaId}" }) { media ->
                        MediaPosterCard(media.title, media.thumbnailUrl, null, Modifier.width(112.dp)) { onOpenMedia(media.originId, media.mediaId) }
                    }
                }
            }
            val chapters = state.heatmap.sumOf { it.coerceAtLeast(0) }
            if (chapters > 0) {
                item {
                    Column(Modifier.padding(horizontal = MokuSpacing.Sp4), verticalArrangement = Arrangement.spacedBy(MokuSpacing.Sp3)) {
                        MokuSectionHeader("Activity", trailing = {
                            Text("$chapters ${if (chapters == 1) "chapter" else "chapters"} in $HEATMAP_WEEKS weeks", style = MokuText.sub, color = MokuTheme.colors.textMuted)
                        })
                        Heatmap(state.heatmap)
                    }
                }
            }
        }
    }
}

@Composable
private fun <T> Shelf(
    title: String,
    items: List<T>,
    key: (T) -> Any,
    trailing: String? = null,
    onTrailing: () -> Unit = {},
    card: @Composable (T) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(MokuSpacing.Sp3)) {
        MokuSectionHeader(
            title,
            Modifier.padding(horizontal = MokuSpacing.Sp4),
            trailing = trailing?.let {
                {
                    Text(
                        it,
                        style = MokuText.sub,
                        color = MokuTheme.colors.textMuted,
                        modifier = Modifier.clip(CircleShape).clickable(onClick = onTrailing).padding(horizontal = MokuSpacing.Sp2, vertical = MokuSpacing.Sp1),
                    )
                }
            },
        )
        LazyRow(
            contentPadding = PaddingValues(horizontal = MokuSpacing.Sp4),
            horizontalArrangement = Arrangement.spacedBy(MokuSpacing.Sp3),
        ) {
            items(items, key = key) { card(it) }
        }
    }
}

@Composable
private fun ContinueCard(item: ContinueReadingItem, onOpenMedia: (String, String) -> Unit, modifier: Modifier = Modifier) {
    val colors = MokuTheme.colors
    val shape = RoundedCornerShape(MokuRadius.Card)
    val open = { onOpenMedia(item.media.originId, item.media.mediaId) }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(200.dp)
            .pressable(shape, onClick = open)
            .background(colors.bgRaised),
    ) {
        if (item.media.thumbnailUrl != null) {
            AsyncImage(
                model = item.media.thumbnailUrl,
                contentDescription = null,
                modifier = Modifier.fillMaxSize().blur(40.dp).alpha(0.8f),
                contentScale = ContentScale.Crop,
            )
        }
        Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(listOf(colors.bgVoid.copy(alpha = 0.1f), colors.bgVoid.copy(alpha = 0.7f)))))
        Row(Modifier.fillMaxSize().padding(14.dp), horizontalArrangement = Arrangement.spacedBy(MokuSpacing.Sp4)) {
            Box(
                Modifier.fillMaxHeight().aspectRatio(2f / 3f).clip(RoundedCornerShape(MokuRadius.Cover)).background(colors.bgOverlay),
            ) {
                if (item.media.thumbnailUrl != null) {
                    AsyncImage(
                        model = item.media.thumbnailUrl,
                        contentDescription = item.media.title,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                    )
                }
            }
            Column(Modifier.weight(1f).fillMaxHeight().padding(vertical = MokuSpacing.Sp1), verticalArrangement = Arrangement.spacedBy(MokuSpacing.Sp1)) {
                MokuSectionLabel(if (item.media.contentType == MediaContentType.ANIME) "Continue watching" else "Continue reading")
                Text(item.media.title, style = MokuText.heading, color = colors.textPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(item.unitLabel, style = MokuText.sub, color = colors.textSecondary)
                Spacer(Modifier.weight(1f))
                ProgressBar(item.progress)
                Spacer(Modifier.height(MokuSpacing.Sp2))
                MokuButton(if (item.progress > 0f) "Resume" else "Start", icon = R.drawable.ph_play_fill, primary = true, onClick = open)
            }
        }
    }
}

@Composable
private fun WelcomeCard(onSearchClick: () -> Unit, onExtensionsClick: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MokuTheme.colors
    MokuCard(modifier, padding = PaddingValues(MokuSpacing.Sp5)) {
        Icon(painterResource(R.drawable.ph_books), contentDescription = null, tint = colors.accent, modifier = Modifier.size(32.dp))
        Spacer(Modifier.height(MokuSpacing.Sp4))
        Text("Start your library", style = MokuText.display.copy(fontSize = 24.sp, lineHeight = 30.sp), color = colors.textPrimary)
        Spacer(Modifier.height(6.dp))
        Text("Add a source, then pick something to read or watch.", style = MokuText.input, color = colors.textMuted)
        Spacer(Modifier.height(MokuSpacing.Sp5))
        Row(horizontalArrangement = Arrangement.spacedBy(MokuSpacing.Sp2)) {
            MokuButton("Browse", Modifier.weight(1f), icon = R.drawable.ph_magnifying_glass, primary = true, onClick = onSearchClick)
            MokuButton("Extensions", Modifier.weight(1f), icon = R.drawable.ph_puzzle_piece, onClick = onExtensionsClick)
        }
    }
}

@Composable
private fun ProgressBar(progress: Float) {
    val colors = MokuTheme.colors
    Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(colors.textPrimary.copy(alpha = 0.12f))) {
        Box(Modifier.fillMaxWidth(progress.coerceIn(0f, 1f)).fillMaxHeight().background(colors.accent))
    }
}



@Composable
private fun StatsStrip(state: HomeState) {
    MokuCard(padding = PaddingValues(vertical = MokuSpacing.Sp4)) {
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), verticalAlignment = Alignment.CenterVertically) {
            Stat("${state.streakDays}", "Day streak", Modifier.weight(1f), icon = R.drawable.ph_fire_fill.takeIf { state.streakDays > 0 })
            StatDivider()
            Stat("${state.chaptersThisWeek}", "This week", Modifier.weight(1f))
            StatDivider()
            Stat(formatDuration(state.readTimeSeconds), "Read time", Modifier.weight(1f))
            StatDivider()
            Stat("${state.seriesStarted}", "Titles", Modifier.weight(1f))
        }
    }
}

@Composable
private fun StatDivider() {
    Box(Modifier.width(1.dp).fillMaxHeight(0.7f).background(MokuTheme.colors.textPrimary.copy(alpha = 0.08f)))
}

@Composable
private fun Heatmap(days: List<Int>) {
    MokuCard(padding = PaddingValues(MokuSpacing.Sp4)) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val weeks = days.chunked(7)
            val gap = 3.dp
            val density = LocalDensity.current
            val cell = with(density) { ((maxWidth - gap * (weeks.size - 1)) / weeks.size).roundToPx().toDp() }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                weeks.forEach { week ->
                    Column(verticalArrangement = Arrangement.spacedBy(gap)) {
                        week.forEach { count -> HeatCell(count, Modifier.size(cell)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun Stat(value: String, label: String, modifier: Modifier = Modifier, @DrawableRes icon: Int? = null) {
    val colors = MokuTheme.colors
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (icon != null) Icon(painterResource(icon), contentDescription = null, tint = Streak, modifier = Modifier.size(16.dp))
            Text(value, style = MokuText.section.copy(fontSize = 20.sp), color = colors.textPrimary, maxLines = 1)
        }
        Text(label, style = MokuText.meta, color = colors.textMuted, maxLines = 1)
    }
}

@Composable
private fun HeatCell(count: Int, modifier: Modifier) {
    val colors = MokuTheme.colors
    val fill = when {
        count < 0 -> Color.Transparent
        count == 0 -> colors.textPrimary.copy(alpha = 0.05f)
        count == 1 -> colors.accentDim
        count <= 3 -> colors.accent.copy(alpha = 0.6f)
        count <= 6 -> colors.accent
        else -> colors.accentBright
    }
    Box(modifier.clip(RoundedCornerShape(2.dp)).background(fill))
}

private fun formatDuration(seconds: Long): String = when {
    seconds >= 3600 -> "${seconds / 3600}h ${(seconds % 3600) / 60}m"
    seconds >= 60 -> "${seconds / 60}m"
    else -> "${seconds}s"
}
