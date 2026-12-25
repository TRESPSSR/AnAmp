// SPDX-License-Identifier: GPL-3.0-or-later
package nl.mattix.alpaca.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import nl.mattix.alpaca.R
import nl.mattix.alpaca.core.model.Track
import nl.mattix.alpaca.state.*

@Composable
internal fun DownloadButton(track: Track, saved: Boolean, pending: Boolean, openDownloads: () -> Unit) {
    val context = LocalContext.current
    IconButton(onClick = {
        if (saved || pending) openDownloads() else YouTubeDownloads.add(context, listOf(track))
    }) {
        Icon(when {
            saved -> Icons.Default.DownloadDone
            pending -> Icons.Default.Downloading
            else -> Icons.Default.Download
        }, stringResource(if (saved || pending) R.string.ytd_downloads else R.string.ytd_download),
            tint = if (saved || pending) MaterialTheme.colorScheme.primary else LocalContentColor.current)
    }
}

@Composable
internal fun DownloadsProgress(state: DownloadState, show: Boolean, open: () -> Unit) {
    val context = LocalContext.current
    if (state.needsFolder) return
    if (state.pending.isNotEmpty()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.ytd_progress, state.done + 1, state.total) + " · " + state.current,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                if (state.percent < 0) LinearProgressIndicator(Modifier.fillMaxWidth())
                else LinearProgressIndicator(progress = { state.percent / 100f }, modifier = Modifier.fillMaxWidth())
            }
            IconButton(onClick = YouTubeDownloads::cancel) {
                Icon(Icons.Default.Close, stringResource(R.string.action_cancel))
            }
        }
    } else if (state.failures.isNotEmpty()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.ytd_failed, state.failures.size), modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            TextButton(onClick = { YouTubeDownloads.add(context, state.failures) }) { Text(stringResource(R.string.ytd_retry)) }
        }
    } else if (!show && !state.stopped && state.done > 0) {
        TextButton(onClick = open) { Text(stringResource(R.string.ytd_ready, state.done)) }
    }
}

@Composable
internal fun DownloadAll(rows: List<Track>, saved: Set<String>, pending: Set<String>) {
    val context = LocalContext.current
    var confirm by remember { mutableStateOf(false) }
    val missing = remember(rows, saved, pending) { rows.filter { it.youtubeRow() && it.uri !in pending && it.uri !in saved }.distinctBy { it.uri } }
    IconButton(enabled = missing.isNotEmpty(), onClick = { confirm = true }) {
        Icon(if (missing.isEmpty()) Icons.Default.DownloadDone else Icons.Default.Download, stringResource(R.string.ytd_all))
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text(stringResource(R.string.ytd_count, missing.size)) },
        text = { Text(stringResource(R.string.ytd_note)) },
        confirmButton = { TextButton(onClick = {
            confirm = false
            YouTubeDownloads.add(context, missing)
        }) { Text(stringResource(R.string.ytd_download)) } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.action_cancel)) } })
}

@Composable
internal fun DownloadFolder(state: DownloadState, offline: Boolean, downloaded: List<Track>) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var folder by remember { mutableStateOf<android.net.Uri?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    var requested by rememberSaveable { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) { refresh++ }
    LaunchedEffect(refresh, state.needsFolder, busy) {
        if (!busy) folder = withContext(Dispatchers.IO) { runCatching { SharedMusic.selected(context) }.getOrNull() }
    }
    val pick = rememberFolderPicker(onUnavailable = { error = true }) { uri ->
        if (uri != null) scope.launch {
            busy = true
            error = !withContext(Dispatchers.IO) { runCatching { SharedMusic.choose(context, uri) }.isSuccess }
            busy = false
            if (!error) {
                folder = uri
                if (state.needsFolder) YouTubeDownloads.add(context, state.failures)
            }
        }
    }
    fun choose() {
        requested = true
        pick(folder ?: android.net.Uri.parse("content://com.android.externalstorage.documents/document/primary%3AMusic"))
    }
    LaunchedEffect(state.needsFolder) {
        if (!state.needsFolder) requested = false
        else if (!requested) choose()
    }
    if (!offline && !state.needsFolder) return
    val name = folder?.let { GrantScope.folderName(it.toString()) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        TextButton(enabled = !busy && state.pending.isEmpty(), onClick = ::choose) {
            Icon(Icons.Default.Folder, null)
            Spacer(Modifier.width(8.dp))
            Text(if (name == null || state.needsFolder) stringResource(R.string.ytd_choose) else "$name / YouTube",
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    if (error || state.needsFolder) Text(stringResource(R.string.ytd_access), style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error)
    if (offline) {
        val old = remember(downloaded) {
            downloaded.filter { it.uri?.startsWith("file:") == true && it.id.startsWith("offline:") }.map {
                val uri = "youtube:" + it.id.removePrefix("offline:")
                it.copy(id = uri, uri = uri)
            }.filter { it.youtubeRow() }
        }
        if (old.isNotEmpty()) TextButton(enabled = state.pending.isEmpty(), onClick = { YouTubeDownloads.add(context, old) }) {
            Text(stringResource(R.string.ytd_copy, old.size))
        }
    }
}

@Composable
internal fun AddOfflineButton(tabs: PlayerTabs, track: Track) {
    var choosing by remember(track.uri) { mutableStateOf(false) }
    var creating by remember(track.uri) { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val label = stringResource(R.string.ytd_add)
    IconButton(onClick = { tabs.refresh(); choosing = true }) {
        Icon(Icons.Default.PlaylistAdd, label)
    }
    fun append(key: String, name: String) {
        if (saving) return
        saving = true
        scope.launch {
            val ok = tabs.addOffline(key, track)
            saving = false
            choosing = !ok
            val message = if (ok) context.getString(R.string.ytd_added, name) else context.getString(R.string.ytd_disk_error)
            android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    if (choosing) AlertDialog(onDismissRequest = { choosing = false },
        title = { Text(label) },
        text = {
            val local = stringResource(R.string.ytd_offline)
            androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                item {
                    TextButton(onClick = { choosing = false; creating = true }) { Text("+ " + stringResource(R.string.ytd_new)) }
                }
                item {
                    ListItem(headlineContent = { Text(local) }, modifier = Modifier.clickable { append(PlayerTabs.LOCAL, local) })
                }
                items(tabs.names.size) { index ->
                    val name = tabs.names[index]
                    ListItem(headlineContent = { Text(name) }, modifier = Modifier.clickable { append(PlayerTabs.NAMED + name, name) })
                }
            }
        },
        confirmButton = { TextButton(onClick = { choosing = false }) { Text(stringResource(R.string.action_cancel)) } })
    if (creating) nl.mattix.alpaca.ui.prefs.NameEditor(R.string.ytd_new, "", onClose = { creating = false }) {
        tabs.newOffline(it, track)
    }
}
