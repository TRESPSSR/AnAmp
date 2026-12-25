// SPDX-License-Identifier: GPL-3.0-or-later
package nl.mattix.alpaca.ui

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import nl.mattix.alpaca.R
import nl.mattix.alpaca.core.model.Track
import nl.mattix.alpaca.core.model.Transport
import nl.mattix.alpaca.core.model.displayName
import nl.mattix.alpaca.core.playback.PlaybackBackend
import nl.mattix.alpaca.state.OnlineService
import org.acoustixaudio.eva.importer.ImportWebCatalog

/** The catalog owns only browsing state. Playback and the mixed queue outlive this screen. */
@Composable
internal fun YouTubeMusicScreen(queue: PlaybackBackend, onPlayer: () -> Unit) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val service = OnlineService.YOUTUBE
    var input by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    var heading by rememberSaveable { mutableStateOf("") }
    var showQueue by rememberSaveable { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    var picks by remember { mutableStateOf(emptyList<ImportWebCatalog.MusicPick>()) }
    var rows by remember { mutableStateOf(emptyList<Track>()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableIntStateOf(0) }
    val selection by remember(queue) {
        queue.state.map { Triple(it.queue, it.currentIndex, it.transport) }.distinctUntilChanged()
    }.collectAsState(initial = queue.state.value.let { Triple(it.queue, it.currentIndex, it.transport) })
    val (tracks, index, transport) = selection
    val health by remember(queue) {
        queue.state.map { it.connecting to it.notice }.distinctUntilChanged()
    }.collectAsState(initial = queue.state.value.let { it.connecting to it.notice })
    val current = tracks.getOrNull(index)
    val home = query.isEmpty()
    val radioSeed = current?.takeIf { service.address.matches(it.uri.orEmpty()) }
    fun browse(value: String, title: String = "") {
        focus.clearFocus()
        showQueue = false
        query = value.trim()
        heading = title
        attempt++
    }
    fun radio(track: Track) {
        val id = track.uri?.takeIf { service.address.matches(it) }?.substringAfter(':') ?: return
        browse("https://music.youtube.com/watch?v=$id&list=RDAMVM$id", context.getString(R.string.yt_based, track.title))
    }
    fun add(songs: List<Track>) {
        queue.enqueue(songs)
        Toast.makeText(context, context.getString(R.string.online_added, songs.size), Toast.LENGTH_SHORT).show()
    }
    fun start(songs: List<Track>, at: Int, wholeList: Boolean = false) {
        focus.clearFocus()
        if (showQueue) {
            queue.playAt(at)
            return
        }
        // Opening a mix appends it once. Preserve the user's existing queue and duplicate positions.
        val group = if (wholeList || query.startsWith("https://")) songs else listOf(songs[at])
        val offset = if (group.size == 1) 0 else at
        val before = queue.state.value.queue
        val found = if (group.size == 1) before.indexOfFirst { it.uri == group[0].uri }
            else java.util.Collections.lastIndexOfSubList(before, group)
        if (found < 0) queue.enqueue(group)
        queue.playAt((if (found < 0) before.size else found) + offset)
    }
    BackHandler {
        when {
            showQueue -> showQueue = false
            !home -> { input = ""; browse("") }
            else -> onPlayer()
        }
    }
    LaunchedEffect(query, attempt) {
        error = 0
        rows = emptyList()
        loading = true
        try {
            if (home) {
                if (picks.isEmpty()) picks = withContext(Dispatchers.IO) { ImportWebCatalog.youtubePicks() }
                if (picks.isEmpty()) error = R.string.online_empty
            } else {
                rows = service.lookup(query, 10000)
                if (rows.isEmpty()) error = R.string.online_empty
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: IllegalArgumentException) {
            error = R.string.online_link
        } catch (_: Exception) {
            error = R.string.online_failure
        } finally {
            loading = false
        }
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (!home || showQueue) IconButton(onClick = {
                if (showQueue) showQueue = false else { input = ""; browse("") }
            }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.yt_home)) }
            Text(service.label, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, maxLines = 1)
            IconButton(onClick = onPlayer) { Icon(Icons.Default.Close, stringResource(R.string.yt_player)) }
        }
        OutlinedTextField(
            value = input, onValueChange = { input = it.take(2048) },
            modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(28.dp),
            placeholder = { Text(stringResource(R.string.yt_search), maxLines = 1) },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { if (input.isNotBlank()) browse(input) }),
            singleLine = true,
            trailingIcon = {
                IconButton(enabled = input.isNotBlank(), onClick = { browse(input) }) {
                    Icon(Icons.Default.Search, stringResource(R.string.online_find))
                }
            },
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = home && !showQueue, onClick = { input = ""; browse("") },
                label = { Text(stringResource(R.string.yt_home)) })
            FilterChip(selected = showQueue, onClick = { focus.clearFocus(); showQueue = !showQueue },
                label = { Text(stringResource(R.string.online_queue, tracks.size)) })
            if (radioSeed != null) AssistChip(onClick = { radio(radioSeed) },
                label = { Text(stringResource(R.string.yt_radio)) })
        }
        if (loading && !showQueue) LinearProgressIndicator(Modifier.fillMaxWidth())
        key(query, attempt, showQueue) {
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 12.dp)) {
                if (!showQueue && error != 0) item {
                    Text(stringResource(error), Modifier.padding(vertical = 16.dp))
                    OutlinedButton(onClick = { attempt++ }) { Text(stringResource(R.string.anamp_retry)) }
                }
                if (home && !showQueue) {
                    item { Text(stringResource(R.string.yt_collections), style = MaterialTheme.typography.titleMedium) }
                    itemsIndexed(picks, key = { _, pick -> pick.id }) { _, pick ->
                        Row(Modifier.fillMaxWidth().clickable {
                            browse("https://music.youtube.com/browse/${pick.id}", pick.title)
                        }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Cover(pick.image, Modifier.size(72.dp))
                            Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                                Text(pick.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Detail(pick.subtitle)
                            }
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null)
                        }
                    }
                } else {
                    val list = if (showQueue) tracks else rows
                    if (showQueue && list.isEmpty()) item { Text(stringResource(R.string.online_queue_empty)) }
                    if (!showQueue && list.isNotEmpty()) item {
                        if (heading.isNotBlank()) Text(heading, style = MaterialTheme.typography.titleLarge, maxLines = 2)
                        if (list.size > 1) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { start(list, 0, wholeList = true) }) { Text(stringResource(R.string.yt_play_all)) }
                            TextButton(onClick = { add(list) }) { Text(stringResource(R.string.online_all, list.size)) }
                        }
                    }
                    itemsIndexed(list) { at, track ->
                        val selected = if (showQueue) index == at else current?.uri == track.uri
                        val yt = service.address.matches(track.uri.orEmpty())
                        Row(Modifier.fillMaxWidth().clickable { start(list, at) }.padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            if (yt) Cover("https://i.ytimg.com/vi/${track.uri?.substringAfter(':')}/mqdefault.jpg", Modifier.size(54.dp))
                            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                                Text(track.title.ifBlank { track.displayName }, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                                val sec = track.durationMs / 1000
                                Detail(track.artist + if (sec > 0) "  ·  ${sec / 60}:${(sec % 60).toString().padStart(2, '0')}" else "")
                            }
                            if (yt) IconButton(onClick = { radio(track) }) {
                                Icon(Icons.Default.Radio, stringResource(R.string.yt_start_radio))
                            }
                            if (!showQueue) IconButton(onClick = { add(listOf(track)) }) {
                                Icon(Icons.Default.Add, stringResource(R.string.yt_add))
                            }
                        }
                    }
                }
            }
        }
        if (current != null && radioSeed != null) {
            Surface(Modifier.fillMaxWidth().padding(bottom = 6.dp), shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.secondaryContainer) {
                Row(Modifier.padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).clickable(onClick = onPlayer).padding(8.dp)) {
                        Text(current.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                        when {
                            health.first -> Detail(stringResource(R.string.yt_loading))
                            health.second != null -> Detail(stringResource(R.string.yt_error))
                            else -> Detail(current.artist)
                        }
                    }
                    IconButton(onClick = queue::previous) { Icon(Icons.Default.SkipPrevious, stringResource(R.string.yt_previous)) }
                    val playing = transport == Transport.Playing
                    IconButton(onClick = { if (playing) queue.pause() else queue.play() }) {
                        Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                            stringResource(if (playing) R.string.yt_pause else R.string.yt_play))
                    }
                    IconButton(onClick = queue::next) { Icon(Icons.Default.SkipNext, stringResource(R.string.yt_next)) }
                }
            }
        }
    }
}

@Composable private fun Detail(value: String) {
    Text(value, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
        maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable private fun Cover(url: String, modifier: Modifier) {
    Box(modifier.clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center) {
        Icon(Icons.Default.MusicNote, null, tint = MaterialTheme.colorScheme.primary)
        if (url.isNotBlank()) AsyncImage(model = url, contentDescription = null,
            contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
    }
}
