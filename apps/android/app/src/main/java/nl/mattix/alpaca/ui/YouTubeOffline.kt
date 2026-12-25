// SPDX-License-Identifier: GPL-3.0-or-later
package nl.mattix.alpaca.ui

import androidx.compose.foundation.layout.*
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
