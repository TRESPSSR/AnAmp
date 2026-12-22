// SPDX-License-Identifier: GPL-3.0-or-later

package nl.mattix.alpaca.ui.menu

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import nl.mattix.alpaca.R
import nl.mattix.alpaca.state.PlaylistLibrary
import nl.mattix.alpaca.state.WinampViewModel

@Composable
internal fun PlaylistTabsDialog(vm: WinampViewModel) {
    var entries by remember { mutableStateOf<List<PlaylistLibrary.Entry>>(emptyList()) }
    var editing by remember { mutableStateOf<String?>(null) }
    var title by remember { mutableStateOf("") }
    var failed by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val close = { vm.state.playlistTabsOpen = false }
    LaunchedEffect(vm) { entries = vm.playlistFiles.savedPlaylists() }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.anamp_playlists)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (entries.isEmpty()) Text(stringResource(R.string.playlist_open_empty))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    entries.forEach { entry ->
                        Surface(tonalElevation = if (editing == entry.name) 6.dp else 2.dp) {
                            Text(
                                entry.name,
                                modifier = Modifier.combinedClickable(
                                    enabled = !saving,
                                    onClick = {
                                        vm.playlistFiles.openSavedPlaylist(entry.name)
                                        close()
                                    },
                                    onLongClick = {
                                        editing = entry.name
                                        title = entry.name
                                        failed = false
                                    },
                                ).padding(horizontal = 12.dp, vertical = 10.dp),
                            )
                        }
                    }
                }
                if (editing != null) {
                    OutlinedTextField(
                        value = title,
                        onValueChange = { title = it },
                        label = { Text(stringResource(R.string.anamp_rename_playlist)) },
                        singleLine = true,
                        enabled = !saving,
                        isError = failed,
                        supportingText = if (failed) ({ Text(stringResource(R.string.anamp_rename_failed)) }) else null,
                    )
                }
            }
        },
        confirmButton = {
            val selected = editing
            if (selected == null) {
                TextButton(onClick = {
                    close()
                    vm.playlistFiles.saveToLibrary()
                }) { Text(stringResource(R.string.anamp_save_queue)) }
            } else {
                TextButton(enabled = title.isNotBlank() && !saving, onClick = {
                    saving = true
                    scope.launch {
                        failed = !vm.playlistFiles.renameSavedPlaylist(selected, title)
                        if (!failed) {
                            entries = vm.playlistFiles.savedPlaylists()
                            editing = null
                        }
                        saving = false
                    }
                }) { Text(stringResource(R.string.prompt_save)) }
            }
        },
        dismissButton = {
            TextButton(onClick = close) { Text(stringResource(R.string.menu_cancel)) }
        },
    )
}
