// SPDX-License-Identifier: GPL-3.0-or-later
package nl.mattix.alpaca.ui

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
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
import nl.mattix.alpaca.state.OnlineMusic
import nl.mattix.alpaca.state.PlayerTabs
import nl.mattix.alpaca.state.YouTubeDownloads
import nl.mattix.alpaca.state.LibraryList
import nl.mattix.alpaca.state.playlistLink
import org.acoustixaudio.eva.importer.ImportWebCatalog

/** The catalog owns only browsing state. Playback and the mixed queue outlive this screen. */
@Composable
internal fun YouTubeMusicScreen(queue: PlaybackBackend, onPlayer: () -> Unit) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val service = OnlineService.YOUTUBE
    val session = rememberLibrarySession()
    val tabs = queue as PlayerTabs
    val download by YouTubeDownloads.status.collectAsState()
    var offline by rememberSaveable { mutableStateOf(OnlineMusic.showDownloads) }
    LaunchedEffect(OnlineMusic.showDownloads) {
        if (OnlineMusic.showDownloads) { offline = true; OnlineMusic.showDownloads = false }
    }
    var library by rememberSaveable { mutableStateOf(false) }
    var personal by remember { mutableStateOf("") }
    var origin by remember { mutableStateOf<android.accounts.Account?>(null) }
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
    val (activeTracks, index, transport) = selection
    val tracks = if (tabs.selected == PlayerTabs.STREAM) activeTracks else tabs.rows(PlayerTabs.STREAM)
    val downloaded = if (tabs.selected == PlayerTabs.DOWNLOADS) activeTracks else tabs.rows(PlayerTabs.DOWNLOADS)
    val savedIds = remember(downloaded) { downloaded.mapTo(mutableSetOf()) { "youtube:" + it.id.removePrefix("offline:") } }
    fun openDownloads() { focus.clearFocus(); showQueue = false; offline = true }
    val health by remember(queue) {
        queue.state.map { it.connecting to it.notice }.distinctUntilChanged()
    }.collectAsState(initial = queue.state.value.let { it.connecting to it.notice })
    val current = activeTracks.getOrNull(index)
    val home = query.isEmpty() && personal.isEmpty()
    val bookmark = remember(query) { playlistLink(query) }
    val radioSeed = current?.takeIf { service.address.matches(it.uri.orEmpty()) }
    fun browse(value: String, title: String = "", item: String = "") {
        library = false
        offline = false
        personal = item
        origin = if (item.isEmpty()) null else session.account
        focus.clearFocus()
        showQueue = false
        query = value.trim()
        heading = if (item.isNotEmpty()) "" else title
        attempt++
    }
    fun openLibrary() {
        browse("")
        input = ""
        library = true
    }
    fun radio(track: Track) {
        val id = track.uri?.takeIf { service.address.matches(it) }?.substringAfter(':') ?: return
        browse("https://music.youtube.com/watch?v=$id&list=RDAMVM$id", context.getString(R.string.yt_based, track.title))
    }
    fun add(songs: List<Track>) {
        tabs.addStream(songs)
        Toast.makeText(context, context.getString(R.string.online_added, songs.size), Toast.LENGTH_SHORT).show()
    }
    fun start(songs: List<Track>, at: Int, wholeList: Boolean = false) {
        focus.clearFocus()
        if (offline || showQueue) {
            tabs.select(if (offline) PlayerTabs.DOWNLOADS else PlayerTabs.STREAM, at)
            return
        }
        // Opening a mix appends it once. Preserve the user's existing queue and duplicate positions.
        val group = if (wholeList || personal.isNotEmpty() || query.startsWith("https://")) songs else listOf(songs[at])
        val offset = if (group.size == 1) 0 else at
        tabs.addStream(group, offset)
    }
    fun back() {
        when {
            offline -> offline = false
            showQueue -> showQueue = false
            personal.isNotEmpty() -> openLibrary()
            library || !home -> { input = ""; browse("") }
            else -> onPlayer()
        }
    }
    LaunchedEffect(session.account, origin) {
        if (origin != null && origin != session.account) openLibrary()
    }
    BackHandler { back() }
    LaunchedEffect(query, attempt, library, personal, origin, if (personal == "likes") session.data?.likes else null) {
        if (library) {
            loading = false
            rows = emptyList()
            error = 0
            return@LaunchedEffect
        }
        error = 0
        rows = emptyList()
        loading = true
        try {
            if (personal == "likes") {
                rows = session.data?.likes.orEmpty()
                if (rows.isEmpty()) error = R.string.online_empty
            } else if (home) {
                if (picks.isEmpty()) picks = withContext(Dispatchers.IO) { ImportWebCatalog.youtubePicks() }
                if (picks.isEmpty()) error = R.string.online_empty
            } else {
                var title = ""
                rows = service.lookup(query, 10000) { title = it }
                if (heading.isBlank()) heading = title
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
            if (!home || showQueue || library || offline) IconButton(onClick = ::back) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.yt_home))
            }
            Text(service.label, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, maxLines = 1)
            MusicAccountButton(session, onLibrary = ::openLibrary)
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
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = home && !library && !showQueue && !offline, onClick = { input = ""; browse("") },
                label = { Text(stringResource(R.string.yt_home)) })
            FilterChip(selected = library && !showQueue && !offline, onClick = ::openLibrary,
                label = { Text(stringResource(R.string.account_library)) })
            FilterChip(selected = offline, onClick = ::openDownloads,
                label = { Text(stringResource(R.string.ytd_downloads)) })
            FilterChip(selected = showQueue, onClick = { focus.clearFocus(); offline = false; showQueue = !showQueue },
                label = { Text(stringResource(R.string.ytd_stream, tracks.size)) })
            if (radioSeed != null) AssistChip(onClick = { radio(radioSeed) },
                label = { Text(stringResource(R.string.yt_radio)) })
        }
        DownloadFolder(download, offline, downloaded)
        DownloadsProgress(download, offline, ::openDownloads)
        if (loading && !showQueue && !offline) LinearProgressIndicator(Modifier.fillMaxWidth())
        key(query, attempt, showQueue, offline, library, personal, session.account) {
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 12.dp)) {
                if (!offline && !showQueue && error != 0) item {
                    Text(stringResource(error), Modifier.padding(vertical = 16.dp))
                    OutlinedButton(onClick = { attempt++ }) { Text(stringResource(R.string.ytd_retry)) }
                }
                if (library && !showQueue && !offline) {
                    val data = session.data
                    item {
                        Text(stringResource(R.string.account_library),
                            style = MaterialTheme.typography.headlineSmall)
                        Spacer(Modifier.height(8.dp))
                        Text(stringResource(when {
                            session.busy -> R.string.account_loading
                            session.error != 0 -> session.error
                            data == null -> R.string.account_storage
                            data.likes.isEmpty() && data.playlists.isEmpty() -> R.string.account_empty
                            else -> R.string.account_library_hint
                        }))
                        if (data == null && !session.busy) {
                            Button(onClick = { session.showAccount = true }) { Text(stringResource(R.string.account_title)) }
                        }
                    }
                    if (data != null && !session.busy) {
                        if (data.likes.isNotEmpty()) item {
                            val label = stringResource(R.string.account_likes)
                            ListItem(
                                headlineContent = { Text(label) },
                                supportingContent = { Text(stringResource(R.string.anamp_track_count, data.likes.size)) },
                                leadingContent = { Icon(Icons.Default.Favorite, null, tint = MaterialTheme.colorScheme.primary) },
                                modifier = Modifier.clickable { browse("likes", label, "likes") },
                            )
                            FilledTonalButton(onClick = { radio(data.likes.random()) }) {
                                Icon(Icons.Default.Radio, null)
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.account_mix))
                            }
                        }
                        if (data.playlists.isNotEmpty()) item {
                            Text(stringResource(R.string.account_playlists), style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.padding(vertical = 12.dp))
                        }
                        itemsIndexed(data.playlists) { _, pick ->
                            ListItem(
                                headlineContent = { Text(pick.title) },
                                supportingContent = { Text(stringResource(R.string.anamp_track_count, pick.count)) },
                                leadingContent = { Cover(pick.image, Modifier.size(48.dp)) },
                                trailingContent = {
                                    IconButton(onClick = { session.update { it.toggle(pick) } }) {
                                        Icon(Icons.Default.BookmarkRemove, stringResource(R.string.account_remove_list))
                                    }
                                },
                                modifier = Modifier.clickable { browse(pick.id, pick.title, pick.id) },
                            )
                        }
                    }
                } else if (home && !showQueue && !offline) {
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
                    val list = if (offline) downloaded else if (showQueue) tracks else rows
                    if ((showQueue || offline) && list.isEmpty()) item {
                        Text(stringResource(if (offline) R.string.ytd_empty else R.string.ytd_stream_empty),
                            modifier = Modifier.padding(vertical = 16.dp))
                    }
                    if (showQueue && list.isNotEmpty()) item { DownloadAll(list, savedIds, download.pending) }
                    if (!showQueue && list.isNotEmpty()) item {
                        val title = if (offline) stringResource(R.string.ytd_downloads) else when (personal) {
                            "" -> heading
                            "likes" -> stringResource(R.string.account_likes)
                            else -> session.data?.playlists?.firstOrNull { it.id == personal }?.title.orEmpty()
                        }
                        if (title.isNotBlank()) Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 2)
                        if (!offline && bookmark != null && session.data != null) {
                            val saved = session.data?.playlists?.any { it.id == bookmark } == true
                            val name = title.ifBlank { list.first().displayName }
                            val image = "https://i.ytimg.com/vi/${list.first().uri?.substringAfter(':')}/mqdefault.jpg"
                            TextButton(enabled = !session.busy, onClick = {
                                session.update { it.toggle(LibraryList(bookmark, name, list.size, image)) }
                            }) {
                                Icon(if (saved) Icons.Default.Bookmark else Icons.Default.BookmarkBorder, null)
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(if (saved) R.string.account_remove_list else R.string.account_save_list))
                            }
                        }
                        if (list.size > 1) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Button(onClick = { start(list, 0, wholeList = true) }) { Text(stringResource(R.string.yt_play_all)) }
                            if (!offline) {
                                TextButton(onClick = { add(list) }) { Text(stringResource(R.string.online_all, list.size)) }
                                DownloadAll(list, savedIds, download.pending)
                            }
                        }
                    }
                    itemsIndexed(list) { at, track ->
                        val selected = current?.uri == track.uri && (!(showQueue || offline) || index == at)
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
                            if (offline) AddOfflineButton(tabs, track)
                            if (yt && session.data != null) {
                                val liked = track.uri in session.data?.likedUris.orEmpty()
                                IconButton(enabled = !session.busy, onClick = { session.update { it.toggle(track) } }) {
                                    Icon(if (liked) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                        stringResource(if (liked) R.string.account_unlike else R.string.account_like),
                                        tint = if (liked) MaterialTheme.colorScheme.primary else LocalContentColor.current)
                                }
                            }
                            if (yt) {
                                DownloadButton(track, track.uri in savedIds, track.uri in download.pending, ::openDownloads)
                                Box {
                                    var menu by remember(track.uri) { mutableStateOf(false) }
                                    IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, stringResource(R.string.anamp_edit)) }
                                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                        DropdownMenuItem(text = { Text(stringResource(R.string.yt_add)) },
                                            onClick = { menu = false; add(listOf(track)) })
                                        DropdownMenuItem(text = { Text(stringResource(R.string.yt_start_radio)) },
                                            onClick = { menu = false; radio(track) })
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        if (current != null && (radioSeed != null || tabs.selected == PlayerTabs.DOWNLOADS)) {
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
