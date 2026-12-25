// SPDX-License-Identifier: GPL-3.0-or-later

package nl.mattix.alpaca.ui.prefs

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.FilledTonalIconToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import nl.mattix.alpaca.R
import nl.mattix.alpaca.ui.AnAmpTheme
import nl.mattix.alpaca.mobile.AlpacaPrefsTopBar
import nl.mattix.alpaca.mobile.AlpacaTokens
import nl.mattix.alpaca.mobile.LocalAlpacaPalette
import nl.mattix.alpaca.state.PresetNotice
import nl.mattix.alpaca.state.presets.PresetDetails
import nl.mattix.alpaca.state.presets.PresetSearch
import nl.mattix.alpaca.state.presets.PresetTitle
import nl.mattix.alpaca.ui.menu.idleLabelRes
import nl.mattix.alpaca.ui.pulledAside
import nl.mattix.alpaca.ui.rememberBackPull
import nl.mattix.alpaca.ui.rememberWords
import nl.mattix.alpaca.visualizer.core.PresetGaps
import java.io.File

/**
 * The plug-in's preset selector, opened from the visual's long press: the visual playing at the
 * top, with what can be done to the preset showing under it, then every preset of the source
 * playing, and on a second tab the plug-in's settings.
 *
 * A source is the engine's idle preset, one pack, or the favorites, which come from every pack
 * and play like one. The list is that source's, so a tap, Next and Shuffle all stay inside it.
 * Each preset says what the engine could not show of it, as far as that is known.
 *
 * The settings are the same composable the Visualizer preferences page shows
 * ([VisualizerSettings]). The list is lazy, because a pack can hold thousands of presets.
 */
@Composable
fun MilkdropScreen(
    prefs: VisualizerPrefs,
    selector: PresetSelector,
    onClose: () -> Unit,
    /** The visual itself; the screen gives it its place. Left out in tests, which have no engine. */
    preview: @Composable (Modifier) -> Unit = {},
) {
    var tab by rememberSaveable { mutableIntStateOf(TAB_PRESETS) }
    // the preset whose page is open over the list, by file
    var about by rememberSaveable { mutableStateOf<String?>(null) }
    // back from a preset's page pulls it aside onto the list under it
    val aboutPull = rememberBackPull(enabled = about != null) { about = null }
    // a completed gesture leaves the pull at its end; once the page is gone it goes back to rest,
    // or the next page would open pulled aside
    LaunchedEffect(about) { if (about == null) aboutPull.rest() }
    // a page over the preview hides it, until the gesture pulls the page aside
    val previewHidden = about != null && aboutPull.progress == 0f
    LaunchedEffect(previewHidden) { selector.onPreviewHidden(previewHidden) }
    DisposableEffect(Unit) { onDispose { selector.onPreviewHidden(false) } }
    AnAmpTheme(darkTheme = isSystemInDarkTheme()) {
        val palette = LocalAlpacaPalette.current
        val topPad = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
        val bottomPad = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        val toList = about != null
        Column(Modifier.fillMaxSize().background(palette.window).padding(bottom = bottomPad)) {
            AlpacaPrefsTopBar(
                title = if (toList) stringResource(R.string.preset_details_open) else prefs.plugin.menuLabel,
                deeper = true,
                backDescription = stringResource(if (toList) R.string.preset_details_back else R.string.prefs_back_to_player),
                topPadding = topPad,
                onBack = { if (toList) about = null else onClose() },
                onClose = onClose,
                backTag = if (toList) "preset.details.back" else "milkdrop.close",
            )
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                // the preview leaves most of a landscape phone to the list
                val previewH = min(PREVIEW_H.dp, maxHeight * PREVIEW_SHARE)
                Column(Modifier.fillMaxSize().then(if (about != null) Modifier.clearAndSetSemantics {} else Modifier)) {
                    preview(
                        Modifier
                            .fillMaxWidth()
                            .height(previewH)
                            .background(Color.Black)
                            .testTag("milkdrop.preview"),
                    )
                    NowShowing(prefs, selector, onAbout = { about = it })
                    MilkdropTabs(tab = tab, onTab = { tab = it })
                    when (tab) {
                        TAB_PRESETS -> PresetList(prefs, selector, onAbout = { about = it })
                        else -> Settings(prefs)
                    }
                }
                // a preset's page covers the list whole: the visual and the preset playing beside
                // it would read as the preset the page is about
                about?.let { path ->
                    Surface(Modifier.fillMaxSize().pulledAside(aboutPull), color = palette.window) {
                        AboutPreset(path, selector, onPlayed = { about = null })
                    }
                }
            }
        }
    }
}

@Composable
private fun MilkdropTabs(
    tab: Int,
    onTab: (Int) -> Unit,
) {
    val palette = LocalAlpacaPalette.current
    val shape = RoundedCornerShape(AlpacaTokens.Radius.row)
    val tabs =
        listOf(
            Triple(TAB_PRESETS, stringResource(R.string.prefs_milkdrop_presets_section), "milkdrop.tab.presets"),
            Triple(TAB_SETTINGS, stringResource(R.string.prefs_milkdrop_settings_tab), "milkdrop.tab.settings"),
        )
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp)
                .clip(shape)
                .background(palette.control)
                .border(1.dp, palette.edge.copy(alpha = 0.7f), shape)
                .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        tabs.forEach { (index, label, tag) ->
            val selected = tab == index
            val bg by animateColorAsState(
                targetValue = if (selected) palette.accent else Color.Transparent,
                animationSpec = AlpacaTokens.Motion.chipSpring(),
                label = "tabBg",
            )
            Box(
                modifier =
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(bg)
                        .selectable(
                            selected = selected,
                            role = Role.Tab,
                            onClick = { onTab(index) },
                        ).testTag(tag)
                        .padding(vertical = 8.dp, horizontal = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    color = if (selected) palette.onAccent else palette.text,
                    fontSize = AlpacaTokens.Type.chip,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** The preset playing, its problems, and the buttons that act on it. */
@Composable
private fun NowShowing(
    prefs: VisualizerPrefs,
    selector: PresetSelector,
    onAbout: (String) -> Unit,
) {
    val words = rememberWords()
    val current = selector.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 4.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                selector.currentName ?: stringResource(prefs.plugin.idleLabelRes),
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                // the name opens the preset's page; the idle preset has none
                modifier =
                    Modifier
                        .let { m ->
                            current?.let {
                                m.clickable(
                                    onClickLabel = stringResource(R.string.preset_details_open),
                                ) { onAbout(it) }
                            }
                                ?: m
                        }.testTag("milkdrop.current"),
            )
            current?.let(selector.placeOf)?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            PresetNotice.detailFor(selector.currentGaps, words)?.let { problem ->
                Problem(problem, selector.currentGaps, Modifier.testTag("milkdrop.current.problem"))
            }
        }
        IconButton(onClick = selector.onPrevious, modifier = Modifier.testTag("milkdrop.previous")) {
            Icon(Icons.Filled.SkipPrevious, contentDescription = stringResource(R.string.menu_previous_preset))
        }
        IconButton(onClick = selector.onNext, modifier = Modifier.testTag("milkdrop.next")) {
            Icon(Icons.Filled.SkipNext, contentDescription = stringResource(R.string.menu_next_preset))
        }
        // filled while on, so its state reads at a glance
        FilledTonalIconToggleButton(
            checked = prefs.shuffle,
            onCheckedChange = prefs.onShuffle,
            modifier = Modifier.testTag("milkdrop.shuffle"),
        ) {
            Icon(Icons.Filled.Shuffle, contentDescription = stringResource(R.string.menu_shuffle))
        }
        Star(
            favorite = current != null && selector.isFavorite(current),
            enabled = current != null,
            onToggle = { current?.let(selector.onToggleFavorite) },
            tag = "milkdrop.current.favorite",
        )
    }
}

@Composable
private fun PresetList(
    prefs: VisualizerPrefs,
    selector: PresetSelector,
    onAbout: (String) -> Unit,
) {
    val list = rememberLazyListState()
    val all = selector.paths
    // a new list is checked ahead, so its rows can say what they will miss before one is picked
    LaunchedEffect(all) { selector.onShown(all) }
    var query by rememberSaveable { mutableStateOf("") }
    // what each row shows and is searched by, worked out once per list and off the main thread:
    // a pack can hold thousands, and a row composed while scrolling should cost next to nothing
    val labels by produceState<Map<String, RowLabel>?>(null, all) {
        value =
            withContext(Dispatchers.Default) {
                all.associateWith { path ->
                    val title = PresetTitle.of(path)
                    val place = selector.placeOf(path)
                    RowLabel(title, place, PresetSearch.text(title, place))
                }
            }
    }
    val words = PresetSearch.words(query)
    val paths =
        remember(all, labels, words) {
            val known = labels
            if (words.isEmpty() || known == null) all else all.filter { PresetSearch.matches(known.getValue(it).searched, words) }
        }
    // the preview draws fewer frames while the list moves, so the list gets the GPU
    LaunchedEffect(list) { snapshotFlow { list.isScrollInProgress }.collect(selector.onScrolling) }
    DisposableEffect(Unit) { onDispose { selector.onScrolling(false) } }
    // the list follows the preset playing when Next or Shuffle takes it out of view
    LaunchedEffect(selector.current, paths) {
        val index = paths.indexOf(selector.current)
        if (index < 0) return@LaunchedEffect
        val item = index + HEADER_ITEMS
        val shown = list.layoutInfo.visibleItemsInfo
        if (shown.none { it.index == item }) list.scrollToItem(item)
    }
    Column(Modifier.fillMaxSize()) {
        // above the list, not in it: the list opens scrolled to the preset playing
        if (all.size > 1) SearchField(query, onQuery = { query = it })
        LazyColumn(state = list, modifier = Modifier.fillMaxSize().testTag("milkdrop.presets")) {
            item { Sources(prefs) }
            item { ListHeader(prefs, selector, found = paths.size.takeIf { words.isNotEmpty() }, query = query) }
            items(paths, key = { it }) { path ->
                PresetRow(
                    path = path,
                    playing = path == selector.current,
                    favorite = selector.isFavorite(path),
                    gaps = selector.gapsOf(path),
                    label = labels?.get(path) ?: RowLabel(PresetTitle.of(path), selector.placeOf(path), ""),
                    onPlay = { selector.onPlay(path) },
                    onToggleFavorite = { selector.onToggleFavorite(path) },
                    onAbout = { onAbout(path) },
                )
            }
            item { Spacer(Modifier.height(32.dp)) }
        }
    }
}

@Composable
private fun PresetRow(
    path: String,
    playing: Boolean,
    favorite: Boolean,
    gaps: PresetGaps?,
    /** Its title, and the folders it sits in under it. */
    label: RowLabel,
    onPlay: () -> Unit,
    onToggleFavorite: () -> Unit,
    onAbout: () -> Unit,
) {
    val name = File(path).nameWithoutExtension
    val title = label.title
    val place = label.place
    val words = rememberWords()
    val background = if (playing) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            Modifier
                .fillMaxWidth()
                .selectable(selected = playing, role = Role.Button, onClick = onPlay)
                .background(background)
                .testTag("milkdrop.preset.$name")
                .padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = if (playing) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface,
            )
            place?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("milkdrop.preset.$name.place"),
                )
            }
            gaps?.let { PresetNotice.detailFor(it, words) }?.let { problem ->
                Problem(problem, gaps, Modifier.testTag("milkdrop.preset.$name.problem"))
            }
        }
        IconButton(onClick = onAbout, modifier = Modifier.testTag("milkdrop.preset.$name.about")) {
            Icon(Icons.Outlined.Info, contentDescription = stringResource(R.string.preset_details_open))
        }
        Star(favorite = favorite, enabled = true, onToggle = onToggleFavorite, tag = "milkdrop.preset.$name.favorite")
    }
}

/** What the engine could not show: in the error color when nothing of the preset shows. */
@Composable
private fun Problem(
    text: String,
    gaps: PresetGaps,
    modifier: Modifier = Modifier,
) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color =
            if (gaps.unreadable ||
                gaps.blank
            ) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        maxLines = 3,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

@Composable
private fun Star(
    favorite: Boolean,
    enabled: Boolean,
    onToggle: () -> Unit,
    tag: String,
) {
    IconToggleButton(checked = favorite, onCheckedChange = { onToggle() }, enabled = enabled, modifier = Modifier.testTag(tag)) {
        Icon(
            if (favorite) Icons.Filled.Star else Icons.Outlined.StarOutline,
            contentDescription =
                stringResource(if (favorite) R.string.menu_remove_favorite else R.string.menu_add_favorite),
        )
    }
}

@Composable
private fun Settings(prefs: VisualizerPrefs) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .testTag("milkdrop.settings"),
    ) {
        VisualizerSettings(prefs)
        Spacer(Modifier.height(32.dp))
    }
}

private const val TAB_PRESETS = 0
private const val TAB_SETTINGS = 1

/** The page about the preset at [path], read off the main thread. */
@Composable
private fun AboutPreset(
    path: String,
    selector: PresetSelector,
    onPlayed: () -> Unit,
) {
    val details by produceState<PresetDetails?>(null, path) { value = withContext(Dispatchers.IO) { selector.describe(path) } }
    PresetDetailsPage(
        details = details,
        gaps = selector.gapsOf(path),
        favorite = selector.isFavorite(path),
        onPlay = {
            selector.onPlay(path)
            onPlayed()
        },
        onToggleFavorite = { selector.onToggleFavorite(path) },
        onForget = { selector.onForget(path) },
    )
}

/** The sources and the line about the list sit above the presets; the search field is outside the list. */
private const val HEADER_ITEMS = 2

/** The preview's height, at most this share of the room below the bar. */
private const val PREVIEW_H = 200
private const val PREVIEW_SHARE = 0.3f

/** What a row of the list shows, and what it is searched by. */
private data class RowLabel(
    val title: String,
    val place: String?,
    val searched: String,
)
