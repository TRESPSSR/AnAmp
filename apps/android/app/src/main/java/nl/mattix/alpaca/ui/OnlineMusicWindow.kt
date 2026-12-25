// SPDX-License-Identifier: GPL-3.0-or-later
package nl.mattix.alpaca.ui

import android.content.Intent
import android.net.Uri
import android.webkit.WebView
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.activity.compose.BackHandler
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import nl.mattix.alpaca.R
import nl.mattix.alpaca.core.model.Track
import nl.mattix.alpaca.core.model.displayName
import nl.mattix.alpaca.core.playback.PlaybackBackend
import nl.mattix.alpaca.state.OnlineBackend
import nl.mattix.alpaca.state.OnlineMusic
import nl.mattix.alpaca.state.OnlineService
import nl.mattix.alpaca.state.PlaybackRoot
import nl.mattix.alpaca.state.PlayerTabs

@Composable
internal fun OnlineMusicWindow(onPlayer: () -> Unit) {
    val source = OnlineMusic.catalog ?: return
    val context = LocalContext.current
    val queue = remember { PlaybackRoot.backend(context) }
    val active = OnlineMusic.active?.takeIf { it.service == source }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { OnlineMusic.active?.hide() }
    BackHandler { OnlineMusic.dismiss() }
    nl.mattix.alpaca.ui.AnAmpTheme(darkTheme = androidx.compose.foundation.isSystemInDarkTheme()) {
        Surface(Modifier.fillMaxSize()) {
            if (source == OnlineService.YOUTUBE) {
                YouTubeMusicScreen(queue, onPlayer)
                return@Surface
            }
            BoxWithConstraints(Modifier.safeDrawingPadding().imePadding().padding(horizontal = 12.dp)) {
                val side = maxWidth > maxHeight && maxWidth >= 540.dp
                if (side) {
                    Row {
                        if (active != null) Box(Modifier.weight(1f)) { PlayerPanel(active, queue) }
                        Box(Modifier.weight(1f)) { Catalog(source, queue) }
                    }
                } else {
                    Column {
                        if (active != null) PlayerPanel(active, queue)
                        Box(Modifier.weight(1f)) { Catalog(source, queue) }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlayerPanel(active: OnlineBackend, queue: PlaybackBackend) {
    val context = LocalContext.current
    val token = active.generation
    val current = active.state.value.currentTrack ?: return
    val uri = current.uri ?: return
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(active.service.label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            TextButton(onClick = {
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(active.service.link(uri)))) }
                    .onFailure { Toast.makeText(context, R.string.anamp_no_browser, Toast.LENGTH_SHORT).show() }
            }) { Text(stringResource(R.string.online_original)) }
            TextButton(onClick = active::hide) { Text(stringResource(R.string.online_hide)) }
        }
        key(active, token) {
            if (remember { runCatching { WebView.getCurrentWebViewPackage() != null }.getOrDefault(false) }) {
                ProviderView(active, token, uri, Modifier.fillMaxWidth().height(208.dp))
            } else {
                Text(stringResource(R.string.online_webview))
            }
        }
        if (active.service == OnlineService.YANDEX && !active.error) {
            Text(stringResource(R.string.online_widget), style = MaterialTheme.typography.bodySmall)
        }
        if (active.error) Text(stringResource(R.string.online_blocked), color = MaterialTheme.colorScheme.error)
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = queue::previous) { Text("◀◀") }
            Text(current.displayName, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            TextButton(onClick = queue::next) { Text("▶▶") }
        }
    }
}

@Composable
private fun Catalog(service: OnlineService, queue: PlaybackBackend) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    var input by remember { mutableStateOf("") }
    var request by remember(service) { mutableStateOf<Pair<String, Int>?>(null) }
    var results by remember(service) { mutableStateOf(emptyList<Track>()) }
    var loading by remember(service) { mutableStateOf(false) }
    var message by remember(service) { mutableIntStateOf(R.string.online_hint) }
    var showQueue by remember { mutableStateOf(false) }
    // Progress ticks should not recompose a long list.
    val selection by remember(queue) {
        queue.state.map { it.queue to it.currentIndex }.distinctUntilChanged()
    }.collectAsState(initial = queue.state.value.let { it.queue to it.currentIndex })
    val (tracks, current) = selection
    fun search() {
        val value = input.trim()
        if (value.isEmpty()) return
        focus.clearFocus()
        showQueue = false
        request = value to ((request?.second ?: 0) + 1)
    }
    fun add(tracks: List<Track>) {
        queue.enqueue(tracks)
        Toast.makeText(context, context.getString(R.string.online_added, tracks.size), Toast.LENGTH_SHORT).show()
    }
    LaunchedEffect(service, request) {
        val query = request?.first ?: return@LaunchedEffect
        loading = true
        results = emptyList()
        try {
            results = service.lookup(query, 10000)
            message = R.string.online_empty
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IllegalArgumentException) {
            message = R.string.online_link
        } catch (_: Exception) {
            message = R.string.online_failure
        } finally {
            loading = false
        }
    }
    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OnlineService.entries.forEach { item ->
                TextButton(onClick = { OnlineMusic.open(item); showQueue = false }, modifier = Modifier.weight(1f)) {
                    Text(item.label, color = if (service == item && !showQueue) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                }
            }
            TextButton(onClick = OnlineMusic::dismiss) { Text(stringResource(R.string.online_close)) }
        }
        OutlinedTextField(
            value = input,
            onValueChange = { input = it.take(2048) },
            label = { Text(stringResource(R.string.online_search)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { search() }),
            trailingIcon = {
                TextButton(enabled = input.isNotBlank(), onClick = { search() }) { Text(stringResource(R.string.online_find)) }
            },
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            FilterChip(
                selected = showQueue, onClick = { showQueue = !showQueue },
                label = { Text(stringResource(R.string.online_queue, tracks.size)) },
            )
            if (!showQueue && results.size > 1) {
                TextButton(onClick = { add(results) }) { Text(stringResource(R.string.online_all, results.size)) }
            }
        }
        if (!showQueue && loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        val rows = if (showQueue) tracks else results
        key(service, request, showQueue) {
            LazyColumn(Modifier.fillMaxSize()) {
                if (rows.isEmpty() && (!loading || showQueue)) item {
                    Text(stringResource(if (showQueue) R.string.online_queue_empty else message),
                        modifier = Modifier.padding(vertical = 12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(stringResource(R.string.online_guest), style = MaterialTheme.typography.bodySmall)
                }
                itemsIndexed(rows) { index, track ->
                    val selected = if (showQueue) index == current else tracks.getOrNull(current)?.uri == track.uri
                    Row(Modifier.fillMaxWidth().clickable {
                        focus.clearFocus()
                        val at = if (showQueue) index else tracks.indexOfFirst { it.uri == track.uri }
                        if (at >= 0) queue.playAt(at) else {
                            (queue as? PlayerTabs)?.prepareLocal(false)
                            val end = queue.state.value.queue.size
                            queue.enqueue(listOf(track))
                            queue.playAt(end)
                        }
                    }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(track.title.ifBlank { track.displayName }, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                            val seconds = track.durationMs / 1000
                            val length = if (seconds > 0) "  ·  ${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}" else ""
                            Text(track.artist + length, style = MaterialTheme.typography.bodySmall, maxLines = 1,
                                color = MaterialTheme.colorScheme.onSurfaceVariant, overflow = TextOverflow.Ellipsis)
                        }
                        if (!showQueue) TextButton(onClick = { add(listOf(track)) }) { Text("+", style = MaterialTheme.typography.titleLarge) }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
        }
    }
}
