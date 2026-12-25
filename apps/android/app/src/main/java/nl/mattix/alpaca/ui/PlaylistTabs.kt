// SPDX-License-Identifier: GPL-3.0-or-later
package nl.mattix.alpaca.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.launch
import nl.mattix.alpaca.R
import nl.mattix.alpaca.skin.PleditStyle
import nl.mattix.alpaca.state.*
import nl.mattix.alpaca.ui.prefs.NameEditor

@Composable
internal fun PlaylistTabs(vm: WinampViewModel, style: PleditStyle, modifier: Modifier) {
    val tabs = vm.tabs ?: return
    val scope = rememberCoroutineScope()
    val scroll = rememberLazyListState()
    val downloads by YouTubeDownloads.status.collectAsState()
    var editor by remember { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf<String?>(null) }
    val choices = listOf(PlayerTabs.LOCAL, PlayerTabs.STREAM, PlayerTabs.DOWNLOADS) + tabs.names.map { PlayerTabs.NAMED + it }
    val background = style.normalBg
    val bg = background.luminance()
    val fg = style.normal.luminance()
    val contrast = (maxOf(bg, fg) + .05f) / (minOf(bg, fg) + .05f)
    val text = if (contrast >= 4.5f) style.normal else if (bg < .179f) Color.White else Color.Black
    val context = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(tabs.failed) {
        if (tabs.failed) android.widget.Toast.makeText(context, R.string.ytd_disk_error, android.widget.Toast.LENGTH_LONG).show()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { tabs.refresh() }
    LaunchedEffect(vm.state.playerCovered) { if (!vm.state.playerCovered) tabs.refresh() }
    LaunchedEffect(tabs.selected, choices) {
        val index = choices.indexOf(tabs.selected)
        if (index >= 0 && scroll.layoutInfo.visibleItemsInfo.none { it.index == index && it.offset >= 0 && it.offset + it.size <= scroll.layoutInfo.viewportEndOffset }) scroll.scrollToItem(index)
    }
    @Composable fun tab(label: String, selected: Boolean, hold: (() -> Unit)? = null, click: () -> Unit) {
        Box(Modifier.fillMaxHeight().widthIn(min = 38.dp, max = 154.dp)
            .background(if (selected) text else background)
            .combinedClickable(onClick = click, onLongClick = hold)
            .padding(horizontal = 9.dp), contentAlignment = Alignment.Center) {
            Text(label, color = if (selected) background else text, fontSize = 12.sp, fontFamily = FontFamily.Monospace,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal, maxLines = 1, softWrap = false, overflow = if (selected) TextOverflow.Clip else TextOverflow.Ellipsis,
                modifier = if (selected) Modifier.basicMarquee(iterations = Int.MAX_VALUE) else Modifier)
        }
    }
    Row(modifier.background(background).padding(horizontal = 3.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        LazyRow(Modifier.weight(1f).fillMaxHeight(), state = scroll, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            items(choices, key = { it }) { key ->
                val selected = tabs.selected == key
                val name = key.removePrefix(PlayerTabs.NAMED)
                val label = when (key) {
                    PlayerTabs.LOCAL -> stringResource(R.string.ytd_offline)
                    PlayerTabs.STREAM -> "YouTube"
                    PlayerTabs.DOWNLOADS -> stringResource(R.string.ytd_downloads) +
                        if (downloads.pending.isEmpty()) "" else " ↓${downloads.pending.size}"
                    else -> name
                }
                tab(label, selected, hold = {
                    if (key.startsWith(PlayerTabs.NAMED)) menu = name
                    else if (key == PlayerTabs.STREAM) OnlineMusic.open(OnlineService.YOUTUBE)
                    else if (key == PlayerTabs.DOWNLOADS) {
                        OnlineMusic.showDownloads = true
                        OnlineMusic.open(OnlineService.YOUTUBE)
                    }
                    else vm.state.playlistTabsOpen = true
                }) {
                    vm.state.selectedRows = emptySet()
                    vm.state.playlistScroll = 0
                    when {
                        key == PlayerTabs.STREAM && (selected || tabs.rows(key).isEmpty()) -> OnlineMusic.open(OnlineService.YOUTUBE)
                        key == PlayerTabs.DOWNLOADS && (selected || tabs.rows(key).isEmpty()) -> {
                            OnlineMusic.showDownloads = true
                            OnlineMusic.open(OnlineService.YOUTUBE)
                        }
                        else -> tabs.select(key)
                    }
                }
            }
        }
        tab("+", false) { editor = "" }
        tab("≡", false) { vm.state.playlistTabsOpen = true }
    }
    menu?.let { name ->
        AlertDialog(onDismissRequest = { menu = null }, title = { Text(name) },
            text = { Column {
                TextButton(onClick = { menu = null; editor = name }) { Text(stringResource(R.string.action_rename)) }
                TextButton(onClick = { menu = null; removing = name }) { Text(stringResource(R.string.action_delete)) }
            } }, confirmButton = { TextButton(onClick = { menu = null }) { Text(stringResource(R.string.action_cancel)) } })
    }
    editor?.let { original ->
        NameEditor(if (original.isEmpty()) R.string.ytd_new else R.string.action_rename, original, onClose = { editor = null }) { name ->
            if (original.isEmpty()) tabs.create(name)
            else vm.playlistFiles.renameSavedPlaylist(original, name)
        }
    }
    removing?.let { name ->
        AlertDialog(onDismissRequest = { removing = null }, title = { Text(stringResource(R.string.anamp_remove, name)) },
            text = { Text(stringResource(R.string.anamp_keep_files)) },
            confirmButton = { TextButton(onClick = {
                removing = null
                scope.launch { vm.playlistFiles.deleteSavedPlaylist(name) }
            }) { Text(stringResource(R.string.action_delete)) } },
            dismissButton = { TextButton(onClick = { removing = null }) { Text(stringResource(R.string.action_cancel)) } })
    }
}
