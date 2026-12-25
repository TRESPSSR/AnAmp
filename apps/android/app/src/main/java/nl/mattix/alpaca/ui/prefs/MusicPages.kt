// SPDX-License-Identifier: GPL-3.0-or-later
package nl.mattix.alpaca.ui.prefs

import android.content.Intent
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nl.mattix.alpaca.R
import nl.mattix.alpaca.state.PickerPrompts
import nl.mattix.alpaca.ui.rememberDocumentPicker
import nl.mattix.alpaca.state.PlaylistLibrary
import nl.mattix.alpaca.state.WinampViewModel
import nl.mattix.alpaca.wal.WalFilled
import org.acoustixaudio.eva.importer.ImportActivity
import org.acoustixaudio.eva.importer.ImportStore

@Composable
internal fun DisplayRows(vm: WinampViewModel) {
    SwitchRow(stringResource(R.string.menu_fullscreen), stringResource(R.string.anamp_full_summary),
        vm.playerFullscreen, "prefs.fullscreen", { vm.playerFullscreen = it })
    if (vm.skinOps.wal?.classic == true) {
        SwitchRow(stringResource(R.string.menu_double_size), stringResource(R.string.anamp_size_summary),
            WalFilled.on, "prefs.double_size", { if (it != WalFilled.on) WalFilled.toggle(vm.getApplication()) })
    }
}

private data class Shelf(
    val saved: List<PlaylistLibrary.Entry>,
    val drafts: List<ImportStore.Collection>,
)

@Composable
internal fun PlaylistCollection(vm: WinampViewModel, onClose: () -> Unit) {
    val context = LocalContext.current
    val files = vm.playlistFiles
    val openFile = rememberDocumentPicker(
        onUnavailable = {
            vm.state.prompt = PickerPrompts.noFilePicker(vm.words) { vm.state.prompt = null }
            onClose()
        },
    ) { uri ->
        if (uri != null) {
            files.import(uri)
            onClose()
        }
    }
    val scope = rememberCoroutineScope()
    var refresh by remember { mutableIntStateOf(0) }
    var shelf by remember { mutableStateOf<Shelf?>(null) }
    var editor by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refresh++ }
    LaunchedEffect(refresh) {
        failed = false
        try {
            val saved = files.savedPlaylists()
            val drafts = withContext(Dispatchers.IO) {
                ImportStore(context.applicationContext).use { store ->
                    store.collections(false).filterNot { it.published }
                }
            }
            shelf = Shelf(saved, drafts)
        } catch (cancel: kotlinx.coroutines.CancellationException) {
            throw cancel
        } catch (_: Exception) {
            failed = true
        }
    }
    val data = shelf
    LazyColumn(
        modifier = Modifier.fillMaxSize().widthIn(max = PAGE_MAX),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        item {
            Section(stringResource(R.string.anamp_queue))
            Group {
                if (vm.state.playlist.isNotEmpty()) {
                    NavRow(stringResource(R.string.anamp_save_queue), stringResource(R.string.anamp_track_count, vm.state.playlist.size),
                        "prefs.queue.save", { editor = "" })
                } else {
                    StatRow(stringResource(R.string.anamp_queue), stringResource(R.string.anamp_no_tracks))
                }
                NavRow(stringResource(R.string.anamp_add), stringResource(R.string.anamp_add_summary),
                    "prefs.queue.add", { ImportActivity.open(context) })
                NavRow(stringResource(R.string.playlist_import), stringResource(R.string.playlist_import_note),
                    "prefs.queue.file", { openFile(arrayOf("*/*")) })
            }
        }
        if (failed) item { TextButton(onClick = { refresh++ }) { Text(stringResource(R.string.anamp_retry)) } }
        if (data == null && !failed) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        if (data != null) {
            item { Section(stringResource(R.string.anamp_playlists)) }
            if (data.saved.isEmpty()) item { Note(stringResource(R.string.playlist_open_empty)) }
            items(data.saved, key = { "saved:" + it.name }) { entry ->
                var menu by remember { mutableStateOf(false) }
                Group {
                    Row(
                        Modifier.fillMaxWidth().combinedClickable(
                            onClick = { files.openSavedPlaylist(entry.name); onClose() },
                            onLongClick = { menu = true },
                        ).padding(start = 16.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(entry.name, style = MaterialTheme.typography.titleMedium)
                            Text(stringResource(R.string.anamp_track_count, entry.trackCount), style = MaterialTheme.typography.bodySmall)
                        }
                        Box {
                            IconButton(onClick = { menu = true }) {
                                Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.anamp_edit))
                            }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                DropdownMenuItem(text = { Text(stringResource(R.string.action_rename)) },
                                    onClick = { menu = false; editor = entry.name })
                                DropdownMenuItem(text = { Text(stringResource(R.string.action_delete)) },
                                    onClick = { menu = false; removing = entry.name })
                            }
                        }
                    }
                }
            }
            if (data.drafts.isNotEmpty()) item { Section(stringResource(R.string.anamp_drafts)) }
            items(data.drafts, key = { "draft:" + it.id }) { draft ->
                Group {
                    NavRow(draft.title, stringResource(R.string.anamp_draft_count, draft.ready, draft.total), "prefs.draft.${draft.id}", {
                        context.startActivity(Intent(context, ImportActivity::class.java).putExtra("collection", draft.id))
                    })
                }
            }
        }
    }
    editor?.let { original ->
        NameEditor(if (original.isBlank()) R.string.anamp_save_queue else R.string.action_rename, original,
            onClose = { editor = null }) { title ->
            val ok = if (original.isBlank()) files.saveNewPlaylist(title) else files.renameSavedPlaylist(original, title)
            if (ok) refresh++
            ok
        }
    }
    removing?.let { title ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text(stringResource(R.string.anamp_remove, title)) },
            text = { Text(stringResource(R.string.anamp_keep_files)) },
            confirmButton = {
                TextButton(onClick = {
                    removing = null
                    scope.launch { if (files.deleteSavedPlaylist(title)) refresh++ else failed = true }
                }) { Text(stringResource(R.string.action_delete)) }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

@Composable
internal fun ProfilePage(vm: WinampViewModel, onClose: () -> Unit) {
    val profiles = vm.anampProfiles
    var names by remember { mutableStateOf(profiles.names()) }
    var editing by remember { mutableStateOf(false) }
    var replace by remember { mutableStateOf<String?>(null) }
    Section(stringResource(R.string.anamp_profiles))
    Group {
        NavRow(stringResource(R.string.anamp_save_profile), stringResource(R.string.anamp_profiles_summary),
            "prefs.profile.save", { editing = true })
        names.forEach { name ->
            NavRow(name, stringResource(R.string.anamp_apply), "prefs.profile.$name", { profiles.load(name); onClose() })
        }
    }
    if (editing) NameEditor(R.string.anamp_save_profile, "", 64, { editing = false }) { name ->
        if (name in names) replace = name else {
            profiles.save(name)
            names = profiles.names()
        }
        true
    }
    replace?.let { name ->
        AlertDialog(
            onDismissRequest = { replace = null },
            title = { Text(stringResource(R.string.anamp_replace_profile, name)) },
            confirmButton = { TextButton(onClick = { profiles.save(name); replace = null }) { Text(stringResource(R.string.action_save)) } },
            dismissButton = { TextButton(onClick = { replace = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

@Composable
internal fun NameEditor(label: Int, initial: String, limit: Int = 80, onClose: () -> Unit, save: suspend (String) -> Boolean) {
    var value by remember { mutableStateOf(initial) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = { if (!saving) onClose() },
        title = { Text(stringResource(label)) },
        text = {
            OutlinedTextField(value, { value = it.take(limit); error = false }, singleLine = true, enabled = !saving,
                label = { Text(stringResource(R.string.anamp_name)) }, isError = error,
                supportingText = if (error) ({ Text(stringResource(R.string.anamp_name_error)) }) else null)
        },
        confirmButton = {
            TextButton(enabled = !saving && value.isNotBlank(), onClick = {
                saving = true
                scope.launch {
                    error = !save(value.trim())
                    saving = false
                    if (!error) onClose()
                }
            }) { Text(stringResource(R.string.action_save)) }
        },
        dismissButton = { TextButton(enabled = !saving, onClick = onClose) { Text(stringResource(R.string.action_cancel)) } },
    )
}
