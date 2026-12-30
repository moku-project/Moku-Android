package dev.moku.mobile.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import dev.moku.mobile.ui.theme.accentContrast
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import dev.moku.mobile.R
import dev.moku.mobile.ui.theme.MokuRadius
import dev.moku.mobile.ui.theme.MokuSpacing
import dev.moku.mobile.ui.theme.MokuText
import dev.moku.mobile.ui.theme.MokuTheme

enum class MokuDestination(val label: String) {
    Home("Home"),
    Search("Discover"),
    Library("Library"),
    Downloads("Downloads"),
    Settings("Settings"),
}

@Composable
fun MokuIconBadge(
    modifier: Modifier = Modifier,
    background: Color = MokuTheme.colors.bgRaised,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val base = Modifier
        .size(42.dp)
        .let { if (onClick != null) it.pressable(CircleShape, pressedScale = 0.9f, onClick = onClick) else it.clip(CircleShape) }
        .background(background)
    Box(modifier = base.then(modifier), contentAlignment = Alignment.Center) { content() }
}

@Composable
fun MokuHeaderAction(@DrawableRes icon: Int, label: String, active: Boolean = false, onClick: () -> Unit) {
    val colors = MokuTheme.colors
    val bg by animateColorAsState(if (active) colors.textPrimary else colors.bgRaised, MokuMotion.move(), label = "action-bg")
    val tint by animateColorAsState(if (active) colors.bgBase else colors.textSecondary, MokuMotion.move(), label = "action-tint")
    MokuIconBadge(onClick = onClick, background = bg) {
        Icon(painterResource(icon), contentDescription = label, tint = tint, modifier = Modifier.size(20.dp))
    }
}

@Composable
fun MokuChip(text: String, selected: Boolean, modifier: Modifier = Modifier, count: Int? = null, onClick: () -> Unit) {
    val colors = MokuTheme.colors
    val bg by animateColorAsState(if (selected) colors.textPrimary else colors.bgRaised, MokuMotion.move(), label = "chip-bg")
    val fg by animateColorAsState(if (selected) colors.bgBase else colors.textSecondary, MokuMotion.move(), label = "chip-fg")
    Row(
        modifier = modifier
            .height(34.dp)
            .pressable(CircleShape, pressedScale = 0.94f, onClick = onClick)
            .background(bg)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(text, style = MokuText.chip, color = fg, maxLines = 1)
        if (count != null) Text("$count", style = MokuText.chip, color = fg.copy(alpha = 0.55f))
    }
}

@Composable
fun MokuSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
    onSearch: (() -> Unit)? = null,
) {
    val colors = MokuTheme.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(46.dp)
            .clip(CircleShape)
            .background(colors.bgRaised)
            .padding(horizontal = MokuSpacing.Sp4),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(painterResource(R.drawable.ph_magnifying_glass), contentDescription = null, tint = colors.textMuted, modifier = Modifier.size(18.dp))
        Box(Modifier.weight(1f)) {
            if (value.isEmpty()) Text(placeholder, style = MokuText.input, color = colors.textMuted, maxLines = 1)
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = MokuText.input.copy(color = colors.textPrimary),
                cursorBrush = SolidColor(colors.accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSearch?.invoke() }),
                modifier = Modifier.fillMaxWidth().let { if (focusRequester != null) it.focusRequester(focusRequester) else it },
            )
        }
        if (value.isNotEmpty()) {
            Icon(
                painterResource(R.drawable.ph_x),
                contentDescription = "Clear",
                tint = colors.textMuted,
                modifier = Modifier.size(28.dp).pressable(CircleShape, pressedScale = 0.85f) { onValueChange("") }.padding(6.dp),
            )
        }
    }
}

@Composable
fun MokuSectionLabel(text: String, modifier: Modifier = Modifier, @DrawableRes icon: Int? = null) {
    val colors = MokuTheme.colors
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MokuSpacing.Sp2)) {
        if (icon != null) Icon(painterResource(icon), contentDescription = null, tint = colors.textMuted, modifier = Modifier.size(14.dp))
        Text(text, style = MokuText.label, color = colors.textMuted)
    }
}

private val MokuDestination.icons: Pair<Int, Int>
    get() = when (this) {
        MokuDestination.Home -> R.drawable.ph_house to R.drawable.ph_house_fill
        MokuDestination.Search -> R.drawable.ph_magnifying_glass to R.drawable.ph_magnifying_glass_fill
        MokuDestination.Library -> R.drawable.ph_books to R.drawable.ph_books_fill
        MokuDestination.Downloads -> R.drawable.ph_download_simple to R.drawable.ph_download_simple_fill
        MokuDestination.Settings -> R.drawable.ph_gear_six to R.drawable.ph_gear_six_fill
    }

@Composable
fun MokuBottomNav(
    current: MokuDestination,
    onSelect: (MokuDestination) -> Unit,
    onReselect: (MokuDestination) -> Unit = {},
) {
    val colors = MokuTheme.colors
    val haptics = rememberHaptics()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(start = MokuSpacing.Sp4, end = MokuSpacing.Sp4, top = MokuSpacing.Sp2, bottom = MokuSpacing.Sp3),
        horizontalArrangement = Arrangement.spacedBy(MokuSpacing.Sp2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .height(60.dp)
                .clip(CircleShape)
                .background(colors.bgRaised)
                .padding(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MokuDestination.entries.forEach { dest ->
                NavItem(dest, selected = current == dest) {
                    haptics.tick()
                    if (current == dest) onReselect(dest) else onSelect(dest)
                }
            }
        }
        ContentModeButton(size = 60.dp, iconSize = 22.dp)
    }
}

@Composable
private fun RowScope.NavItem(dest: MokuDestination, selected: Boolean, onClick: () -> Unit) {
    val colors = MokuTheme.colors
    val pad by animateDpAsState(if (selected) 18.dp else 0.dp, MokuMotion.move(), label = "nav-pad")
    val bg by animateColorAsState(if (selected) colors.textPrimary else colors.textPrimary.copy(alpha = 0f), MokuMotion.move(), label = "nav-bg")
    val tint by animateColorAsState(if (selected) colors.bgBase else colors.textMuted, MokuMotion.move(), label = "nav-tint")
    Row(
        // The open tab hugs its label so the longest one keeps its padding; the rest share what's left.
        modifier = (if (selected) Modifier else Modifier.weight(1f))
            .fillMaxHeight()
            .pressable(CircleShape, pressedScale = 0.92f, onClick = onClick)
            .background(bg)
            .padding(horizontal = pad),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(painterResource(if (selected) dest.icons.second else dest.icons.first), contentDescription = dest.label, tint = tint, modifier = Modifier.size(22.dp))
        AnimatedVisibility(selected, enter = fadeIn(MokuMotion.enter(160, delay = 60)) + expandHorizontally(MokuMotion.move()), exit = fadeOut(MokuMotion.exit(80)) + shrinkHorizontally(MokuMotion.move())) {
            Text(dest.label, style = MokuText.navLabel, color = tint, maxLines = 1, softWrap = false, overflow = TextOverflow.Clip, modifier = Modifier.padding(start = 8.dp))
        }
    }
}



@Composable
fun MokuTopBar(
    title: String,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    trailing: @Composable (() -> Unit)? = null,
) {
    val colors = MokuTheme.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(if (onBack == null) 68.dp else 60.dp)
            .padding(horizontal = MokuSpacing.Sp4),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            modifier = Modifier.weight(1f, fill = false),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MokuSpacing.Sp3),
        ) {
            if (onBack != null) MokuHeaderAction(R.drawable.ph_arrow_left, "Back", onClick = onBack)
            Text(title, style = if (onBack == null) MokuText.display else MokuText.title, color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (trailing != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(MokuSpacing.Sp2), verticalAlignment = Alignment.CenterVertically) { trailing() }
        }
    }
}

@Composable
fun MediaPosterCard(
    title: String,
    thumbnailUrl: String?,
    subtitle: String?,
    modifier: Modifier = Modifier,
    progress: Float? = null,
    onClick: () -> Unit = {},
) {
    val colors = MokuTheme.colors
    Column(modifier = modifier.width(124.dp).pressable(RoundedCornerShape(MokuRadius.Cover), onClick = onClick)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                .clip(RoundedCornerShape(MokuRadius.Cover))
                .background(colors.bgRaised),
        ) {
            if (thumbnailUrl != null) {
                AsyncImage(
                    model = thumbnailUrl,
                    contentDescription = title,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
            } else {
                Text(
                    title.take(1).uppercase(),
                    modifier = Modifier.align(Alignment.Center),
                    style = MaterialTheme.typography.headlineMedium,
                    color = colors.accentFg,
                )
            }
            if (progress != null) {
                Box(
                    Modifier.align(Alignment.BottomCenter).padding(8.dp).fillMaxWidth().height(4.dp)
                        .clip(CircleShape).background(Color.Black.copy(alpha = 0.55f)),
                ) {
                    Box(Modifier.fillMaxWidth(progress.coerceIn(0f, 1f)).fillMaxHeight().background(colors.accent))
                }
            }
        }
        Text(
            title,
            modifier = Modifier.padding(top = MokuSpacing.Sp2),
            style = MokuText.cardTitle,
            color = colors.textPrimary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (subtitle != null) {
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = colors.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Chips that wrap onto more lines, as filter sheets lay them out. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChipRow(content: @Composable () -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(MokuSpacing.Sp2), verticalArrangement = Arrangement.spacedBy(MokuSpacing.Sp2)) { content() }
}

/** A small cover at the start of a list row. */
@Composable
fun RowCover(url: String?) {
    Box(Modifier.size(width = 30.dp, height = 42.dp).clip(RoundedCornerShape(MokuRadius.Sm)).background(MokuTheme.colors.bgOverlay)) {
        if (url != null) {
            AsyncImage(model = url, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
    }
}

@Composable
fun MokuButton(
    text: String,
    modifier: Modifier = Modifier,
    @DrawableRes icon: Int? = null,
    primary: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = MokuTheme.colors
    val bg = if (primary) colors.accent else colors.bgSubtle
    val fg = if (primary) colors.accentContrast else colors.textPrimary
    Row(
        modifier = modifier
            .height(44.dp)
            .pressable(CircleShape, pressedScale = 0.96f, onClick = onClick)
            .background(bg)
            .padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        if (icon != null) Icon(painterResource(icon), contentDescription = null, tint = fg, modifier = Modifier.size(18.dp))
        Text(text, style = MokuText.button, color = fg, maxLines = 1)
    }
}

@Composable
fun MokuCard(
    modifier: Modifier = Modifier,
    padding: PaddingValues = PaddingValues(MokuSpacing.Sp4),
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(MokuRadius.Group))
            .background(MokuTheme.colors.bgRaised)
            .padding(padding),
        content = content,
    )
}

@Composable
fun MokuSectionHeader(title: String, modifier: Modifier = Modifier, trailing: (@Composable () -> Unit)? = null) {
    Row(modifier.fillMaxWidth().padding(horizontal = MokuSpacing.Sp1), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MokuText.section, color = MokuTheme.colors.textPrimary, modifier = Modifier.weight(1f))
        trailing?.invoke()
    }
}

@Composable
fun MokuEmptyState(
    @DrawableRes icon: Int,
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    action: String? = null,
    onAction: () -> Unit = {},
) {
    val colors = MokuTheme.colors
    Column(
        modifier.padding(horizontal = MokuSpacing.Sp8),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(MokuSpacing.Sp2, Alignment.CenterVertically),
    ) {
        Icon(painterResource(icon), contentDescription = null, tint = colors.textMuted, modifier = Modifier.size(36.dp).padding(bottom = 4.dp))
        Text(title, style = MokuText.heading, color = colors.textPrimary, textAlign = TextAlign.Center)
        Text(body, style = MokuText.sub, color = colors.textMuted, textAlign = TextAlign.Center)
        if (action != null) MokuButton(action, Modifier.padding(top = MokuSpacing.Sp3), onClick = onAction)
    }
}
