package dev.moku.mobile.ui.extensions

import android.content.Context
import android.util.Log
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.preference.DialogPreference
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.MultiSelectListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceManager
import androidx.preference.PreferenceScreen
import androidx.preference.TwoStatePreference
import dev.moku.mobile.R
import dev.moku.mobile.ui.components.MokuToast
import dev.moku.mobile.ui.library.SheetBody
import dev.moku.mobile.ui.library.SheetRow
import dev.moku.mobile.ui.settings.ActionChip
import dev.moku.mobile.ui.settings.GroupDivider
import dev.moku.mobile.ui.settings.SettingsGroup
import dev.moku.mobile.ui.settings.SettingsPage
import dev.moku.mobile.ui.settings.SettingsRow
import dev.moku.mobile.ui.settings.SettingsToggleRow
import dev.moku.mobile.ui.settings.TextInput
import dev.moku.mobile.ui.theme.MokuSpacing
import dev.moku.mobile.ui.theme.MokuTheme
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.ConfigurableAnimeSource
import eu.kanade.tachiyomi.source.ConfigurableSource
import eu.kanade.tachiyomi.source.Source

/** The preference screen a source builds for itself, saved where the source reads it, or null if it has none. */
private fun sourceScreen(context: Context, source: Any): PreferenceScreen? {
    val id = when (source) {
        is Source -> source.id
        is AnimeSource -> source.id
        else -> return null
    }
    val screen = PreferenceManager(context).apply { sharedPreferencesName = "source_$id" }.createPreferenceScreen(context)
    when (source) {
        is ConfigurableSource -> source.setupPreferenceScreen(screen)
        is ConfigurableAnimeSource -> source.setupPreferenceScreen(screen)
        else -> return null
    }
    return screen
}

private fun PreferenceGroup.children(): List<Preference> = (0 until preferenceCount).map { getPreference(it) }.filter { it.isVisible }

// Rows outside a category form unnamed sections, in the order the source declared them.
private fun PreferenceScreen.sections(): List<Pair<String?, List<Preference>>> {
    val out = mutableListOf<Pair<String?, List<Preference>>>()
    var loose = mutableListOf<Preference>()
    for (pref in children()) {
        if (pref !is PreferenceGroup) {
            loose += pref
            continue
        }
        if (loose.isNotEmpty()) out += null to loose.also { loose = mutableListOf() }
        pref.children().takeIf { it.isNotEmpty() }?.let { out += pref.title?.toString() to it }
    }
    if (loose.isNotEmpty()) out += null to loose
    return out
}

private fun Preference.label(): String = title?.toString().orEmpty().ifBlank { key.orEmpty() }

private fun Preference.dialogLabel(): String = (this as? DialogPreference)?.dialogTitle?.toString()?.takeIf { it.isNotBlank() } ?: label()

/** One source's own settings, the rows its extension declares, drawn as Moku rows. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SourceSettingsPage(title: String, source: Any?, website: String?, onBack: () -> Unit, onChanged: () -> Unit) {
    val context = LocalContext.current
    val screen = remember(source) {
        source?.let { runCatching { sourceScreen(context, it) }.onFailure { Log.w("SourceSettings", "building settings", it) }.getOrNull() }
    }
    // Preferences keep their own values; this only tells the rows to read them again.
    var version by remember { mutableIntStateOf(0) }
    var open by remember { mutableStateOf<Preference?>(null) }

    fun <T> change(pref: Preference, value: T, set: (T) -> Unit) {
        val accepted = runCatching { pref.callChangeListener(value) }.onFailure { Log.w("SourceSettings", "change listener", it) }.getOrDefault(false)
        if (!accepted) {
            MokuToast.show("${pref.label()} wasn't changed")
            return
        }
        set(value)
        version++
        onChanged()
    }

    SettingsPage(title, onBack = onBack) {
        val groups = screen?.sections().orEmpty()
        if (groups.isEmpty()) {
            item { SettingsGroup { SettingsRow("This source has no settings", icon = R.drawable.ph_sliders_horizontal_light) } }
        }
        groups.forEachIndexed { g, (label, prefs) ->
            item(key = "$g:$version") {
                SettingsGroup(label) {
                    prefs.forEachIndexed { i, pref ->
                        if (i > 0) GroupDivider()
                        PreferenceRow(pref, onToggle = { on -> change(pref, on) { (pref as TwoStatePreference).isChecked = it } }, onOpen = { open = pref })
                    }
                }
            }
        }
        if (website != null) {
            item {
                SettingsGroup {
                    SettingsRow("Open website", icon = R.drawable.ph_arrow_square_out_light, subtitle = website.removePrefix("https://").removePrefix("http://")) {
                        openUrl(context, website)
                    }
                }
            }
        }
    }

    val pref = open ?: return
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = { open = null }, sheetState = sheetState, containerColor = MokuTheme.colors.bgSurface) {
        when (pref) {
            is MultiSelectListPreference -> {
                var chosen by remember(pref) { mutableStateOf(pref.values.toSet()) }
                SheetBody(pref.dialogLabel(), trailing = {
                    ActionChip("Save", accent = true) { change(pref, chosen) { pref.values = it }; open = null }
                }) {
                    Choices(pref.entries.orEmpty(), pref.entryValues.orEmpty(), { it in chosen }) { value ->
                        chosen = if (value in chosen) chosen - value else chosen + value
                    }
                }
            }
            is ListPreference -> SheetBody(pref.dialogLabel()) {
                Choices(pref.entries.orEmpty(), pref.entryValues.orEmpty(), { it == pref.value }) { value ->
                    change(pref, value) { pref.value = it }
                    open = null
                }
            }
            is EditTextPreference -> {
                var text by remember(pref) { mutableStateOf(pref.text.orEmpty()) }
                SheetBody(pref.dialogLabel()) {
                    TextInput(text, { text = it }, pref.label(), Modifier.fillMaxWidth())
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MokuSpacing.Sp2, Alignment.End)) {
                        ActionChip("Cancel") { open = null }
                        ActionChip("Save", accent = true) { change(pref, text) { pref.text = it }; open = null }
                    }
                }
            }
            else -> Unit
        }
    }
}

@Composable
private fun PreferenceRow(pref: Preference, onToggle: (Boolean) -> Unit, onOpen: () -> Unit) {
    val summary = pref.summary?.toString()?.takeIf { it.isNotBlank() }
    when (pref) {
        is TwoStatePreference -> SettingsToggleRow(pref.label(), checked = pref.isChecked, onCheckedChange = onToggle, subtitle = summary)
        is ListPreference -> SettingsRow(pref.label(), subtitle = summary ?: pref.entry?.toString(), chevron = true, onClick = onOpen)
        is MultiSelectListPreference -> {
            val picked = pref.entryValues.orEmpty().indices.filter { pref.entryValues[it].toString() in pref.values }.map { pref.entries[it].toString() }
            SettingsRow(pref.label(), subtitle = summary ?: picked.joinToString().ifEmpty { "None" }, chevron = true, onClick = onOpen)
        }
        is EditTextPreference -> SettingsRow(pref.label(), subtitle = summary ?: pref.text?.takeIf { it.isNotBlank() }, chevron = true, onClick = onOpen)
        else -> SettingsRow(pref.label(), subtitle = summary, onClick = pref.onPreferenceClickListener?.let { listener -> { listener.onPreferenceClick(pref) } })
    }
}

@Composable
private fun Choices(entries: Array<out CharSequence>, values: Array<out CharSequence>, selected: (String) -> Boolean, onPick: (String) -> Unit) {
    Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
        entries.zip(values).forEach { (entry, value) ->
            SheetRow(entry.toString(), selected = selected(value.toString())) { onPick(value.toString()) }
        }
    }
}
