// SPDX-License-Identifier: GPL-3.0-or-later
package nl.mattix.alpaca.state

import android.content.Context
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import nl.mattix.alpaca.core.model.Track
import nl.mattix.alpaca.core.playback.PlaybackBackend
import java.io.File

internal fun Track.youtubeRow() = OnlineService.YOUTUBE.address.matches(uri.orEmpty())

internal fun PlaylistCodec.Saved.partitionFor(streaming: Boolean): PlaylistCodec.Saved {
    val keep: (Track) -> Boolean = { it.youtubeRow() == streaming }
    val rows = tracks.filter(keep)
    return PlaylistCodec.Saved(rows, tracks.take(currentIndex).count(keep).coerceAtMost((rows.size - 1).coerceAtLeast(0)), sources)
}

/** One live player. A tab holds stable media IDs, never a temporary playback URL. */
internal class PlayerTabs(
    private val player: PlaybackBackend,
    private val dir: File,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : PlaybackBackend by player {
    private val lists = PlaylistLibrary(File(dir, "playlists"))
    private val slots = File(dir, "player-tabs")
    private val writes = kotlinx.coroutines.channels.Channel<() -> Unit>(kotlinx.coroutines.channels.Channel.UNLIMITED)
    private val mixedLists = mutableSetOf<String>()
    private val memory = mutableStateMapOf<String, PlaylistCodec.Saved>()
    private val positions = mutableMapOf<String, Long>()
    var selected by mutableStateOf(if (state.value.currentTrack?.youtubeRow() == true) STREAM else LOCAL)
        private set
    var names by mutableStateOf<List<String>>(emptyList())
        private set
    var failed by mutableStateOf(false)
        private set

    private fun slot(key: String) = File(slots, "$key.m3u")
    private fun read(key: String): PlaylistCodec.Saved {
        val file = slot(key)
        return if (!file.exists()) PlaylistCodec.Saved(emptyList(), 0)
            else PlaylistCodec.decode(file.readText())
    }

    init {
        scope.launch(io) {
            for (write in writes) {
                if (runCatching(write).isFailure) failed = true
            }
        }
        val old = PlaylistCodec.Saved(state.value.queue, state.value.currentIndex)
        val other = if (selected == STREAM) LOCAL else STREAM
        val split = old.partitionFor(other == STREAM)
        if (split.tracks.isNotEmpty()) {
            keep(other, split)
            val active = old.partitionFor(selected == STREAM)
            player.setQueue(active.tracks, active.currentIndex)
        }
        // Restore a named tab only when its saved rows still correspond to the live queue.
        val last = File(slots, "selected").readOrNull()
        if (last == STREAM && state.value.queue.isEmpty()) selected = STREAM
        if (selected == LOCAL && !last.isNullOrBlank() && last.startsWith(NAMED) &&
            lists.exists(last.removePrefix(NAMED)) && lists.load(last.removePrefix(NAMED)).orEmpty().map { it.uri } == state.value.queue.map { it.uri }) {
            selected = last
            memory[last] = PlaylistCodec.Saved(state.value.queue, state.value.currentIndex)
        }
        if (selected == LOCAL && last == DOWNLOADS && runCatching { read(DOWNLOADS) }.getOrNull()?.tracks?.map { it.uri } == state.value.queue.map { it.uri })
            selected = DOWNLOADS
        for (key in listOf(LOCAL, STREAM, DOWNLOADS)) if (key != selected && key !in memory) {
            memory[key] = runCatching { read(key) }.getOrElse { failed = true; PlaylistCodec.Saved(emptyList(), 0) }
        }
        refresh()
    }

    private fun keep(key: String, saved: PlaylistCodec.Saved) {
        if (memory[key] == saved) return
        memory[key] = saved
        if (!key.startsWith(NAMED)) writes.trySend { slot(key).writeAtomically(PlaylistCodec.encode(saved)) }
    }

    private fun park() {
        val now = state.value
        positions[selected] = now.positionMs
        val saved = PlaylistCodec.Saved(now.queue, now.currentIndex)
        if (selected.startsWith(NAMED)) persistNamed(saved) else keep(selected, saved)
    }

    private fun persistNamed(saved: PlaylistCodec.Saved = PlaylistCodec.Saved(state.value.queue, state.value.currentIndex)) {
        if (!selected.startsWith(NAMED)) return
        val previous = memory[selected]?.tracks
        keep(selected, saved)
        if (selected !in mixedLists && previous != saved.tracks) {
            val title = selected.removePrefix(NAMED)
            writes.trySend {
                if (lists.exists(title) && lists.load(title).orEmpty().map { it.uri } == previous.orEmpty().map { it.uri } &&
                    !lists.save(title, saved.tracks)) failed = true
            }
        }
    }

    suspend fun create(name: String): Boolean {
        if (name.isBlank() || name.any { it == '/' || it == '\\' || it.isISOControl() }) return false
        if (!withContext(io) { !lists.exists(name) && lists.save(name, emptyList()) }) return false
        mixedLists.remove(NAMED + name)
        openNamed(name, emptyList())
        return true
    }

    fun renamed(from: String, to: String) {
        val old = NAMED + from
        memory.remove(old)?.let { memory[NAMED + to] = it }
        positions.remove(old)?.let { positions[NAMED + to] = it }
        if (mixedLists.remove(old)) mixedLists.add(NAMED + to)
        if (selected == old) {
            selected = NAMED + to
            rememberSelection(selected)
        }
        refresh()
    }

    fun deleted(name: String) {
        val key = NAMED + name
        if (selected == key) select(LOCAL)
        memory.remove(key)
        mixedLists.remove(key)
        positions.remove(key)
        refresh()
    }

    private var refreshing: Job? = null
    fun refresh() {
        refreshing?.cancel()
        refreshing = scope.launch {
            names = withContext(io) { lists.names() }
            if (selected.startsWith(NAMED) && selected.removePrefix(NAMED) !in names) {
                val key = selected
                select(LOCAL)
                memory.remove(key)
            }
        }
    }

    fun rows(key: String): List<Track> = if (selected == key) state.value.queue else memory[key]?.tracks.orEmpty()

    private var request = 0
    fun select(key: String, play: Int? = null) {
        val ticket = ++request
        if (key == selected) {
            if (play != null) player.playAt(play)
            return
        }
        if (key.startsWith(NAMED) && key !in memory) {
            scope.launch {
                val tracks = withContext(io) { lists.load(key.removePrefix(NAMED)) ?: if (lists.exists(key.removePrefix(NAMED))) emptyList() else null } ?: return@launch
                if (ticket != request) return@launch
                if (tracks.any { it.youtubeRow() }) {
                    mixedLists.add(key)
                    val stream = tracks.filter { it.youtubeRow() }
                    addMissingStreams(stream)
                    if (stream.size == tracks.size) { select(STREAM); return@launch }
                }
                memory[key] = PlaylistCodec.Saved(tracks.filterNot { it.youtubeRow() }, 0)
                select(key, play)
            }
            return
        }
        val next = memory[key] ?: return
        park()
        selected = key
        rememberSelection(key)
        player.setQueue(next.tracks, next.currentIndex)
        if (play != null) player.playAt(play)
        else positions[key]?.takeIf { it > 0 && next.tracks.isNotEmpty() }?.let(player::seekTo)
    }

    private fun rememberSelection(key: String) {
        writes.trySend { File(slots, "selected").writeAtomically(key) }
    }

    fun prepareLocal(replace: Boolean) {
        if (replace || selected == STREAM || selected == DOWNLOADS) select(LOCAL)
    }

    fun addStream(songs: List<Track>, playAt: Int? = null) {
        if (songs.isEmpty() || !songs.all { it.youtubeRow() }) return
        val before = rows(STREAM)
        val at = if (playAt == null) -1 else java.util.Collections.indexOfSubList(before.map { it.uri }, songs.map { it.uri })
        if (at < 0) {
            if (selected == STREAM) player.enqueue(songs)
            else keep(STREAM, PlaylistCodec.Saved(before + songs, memory[STREAM]?.currentIndex ?: 0))
        }
        if (playAt != null) select(STREAM, (if (at < 0) before.size else at) + playAt)
    }

    fun downloaded(track: Track) {
        if (track.youtubeRow() || track.uri == null) return
        val old = rows(DOWNLOADS)
        val index = old.indexOfFirst { it.id == track.id }
        if (index >= 0 && old[index].uri == track.uri) return
        val next = if (index < 0) old + track else old.toMutableList().apply { set(index, track) }
        if (selected == DOWNLOADS) {
            if (index < 0) player.enqueue(listOf(track)) else player.setQueue(next, state.value.currentIndex)
        }
        keep(DOWNLOADS, PlaylistCodec.Saved(next, if (selected == DOWNLOADS) state.value.currentIndex else memory[DOWNLOADS]?.currentIndex ?: 0))
    }

    /** Append without switching tabs or interrupting playback. */
    suspend fun addOffline(key: String, track: Track): Boolean {
        if (track.youtubeRow() || track.uri == null || key != LOCAL && !key.startsWith(NAMED)) return false
        if (key == selected) {
            if (state.value.queue.none { it.uri == track.uri }) enqueue(listOf(track))
            return true
        }
        if (key == LOCAL) {
            val current = memory[key] ?: return false
            if (current.tracks.none { it.uri == track.uri }) keep(key, current.copy(tracks = current.tracks + track))
            return true
        }
        val name = key.removePrefix(NAMED)
        if (name !in names) return false
        // Serialize the append with any pending edits to the same list.
        val done = CompletableDeferred<List<Track>?>()
        writes.send {
            done.complete(runCatching { lists.appendLocal(name, track) }.getOrNull())
        }
        val result = done.await() ?: return false
        if (key == selected && state.value.queue.none { it.uri == track.uri }) player.enqueue(listOf(track))
        memory[key] = PlaylistCodec.Saved(result, memory[key]?.currentIndex ?: 0)
        return true
    }

    suspend fun newOffline(name: String, track: Track): Boolean {
        if (track.youtubeRow() || track.uri == null) return false
        val saved = withContext(io) { lists.saveNew(name, listOf(track)) }
        if (saved) refresh()
        return saved
    }

    private fun addMissingStreams(streams: List<Track>) {
        val existing = rows(STREAM).mapTo(hashSetOf()) { it.uri }
        addStream(streams.filterNot { it.uri in existing })
    }

    fun openNamed(title: String, tracks: List<Track>) {
        if (tracks.any { it.youtubeRow() }) {
            addMissingStreams(tracks.filter { it.youtubeRow() })
            if (tracks.all { it.youtubeRow() }) { select(STREAM); return }
            mixedLists.add(NAMED + title)
            openNamed(title, tracks.filterNot { it.youtubeRow() })
            return
        }
        val key = NAMED + title
        memory[key] = PlaylistCodec.Saved(tracks, 0)
        if (key == selected) player.setQueue(tracks) else select(key)
        refresh()
    }

    override fun enqueue(tracks: List<Track>) {
        val (online, local) = tracks.partition { it.youtubeRow() }
        if (online.isNotEmpty()) addStream(online)
        if (local.isNotEmpty()) {
            if (selected == STREAM || selected == DOWNLOADS) keep(LOCAL, PlaylistCodec.Saved(rows(LOCAL) + local, memory[LOCAL]?.currentIndex ?: 0))
            else {
                player.enqueue(local)
                persistNamed()
            }
        }
    }

    override fun setQueue(tracks: List<Track>, startIndex: Int) {
        if (tracks.isEmpty()) {
            player.setQueue(tracks)
            recordEdit()
            return
        }
        val streaming = tracks.getOrNull(startIndex)?.youtubeRow() ?: tracks.first().youtubeRow()
        val saved = PlaylistCodec.Saved(tracks, startIndex.coerceIn(tracks.indices))
        val next = saved.partitionFor(streaming)
        val other = saved.partitionFor(!streaming)
        if (streaming && selected != STREAM) select(STREAM)
        else if (!streaming && (selected == STREAM || selected == DOWNLOADS && tracks.any { !it.id.startsWith("offline:") })) select(LOCAL)
        if (other.tracks.isNotEmpty()) {
            if (!streaming) addStream(other.tracks)
            else keep(LOCAL, PlaylistCodec.Saved((rows(LOCAL) + other.tracks).distinctBy { it.id }, 0))
        }
        player.setQueue(next.tracks, next.currentIndex)
        recordEdit()
    }

    private fun recordEdit() {
        if (selected == DOWNLOADS) keep(DOWNLOADS, PlaylistCodec.Saved(state.value.queue, state.value.currentIndex))
        else persistNamed()
    }

    companion object {
        const val LOCAL = "local"
        const val STREAM = "youtube"
        const val DOWNLOADS = "downloads"
        const val NAMED = "list:"
        fun saved(context: Context): Set<String>? = runCatching {
            val held = mutableSetOf<String>()
            SharedMusic.selected(context)?.let { held.add(it.toString()) }
            for (key in listOf(LOCAL, DOWNLOADS)) {
                val file = File(context.filesDir, "player-tabs/$key.m3u")
                if (file.exists()) PlaylistCodec.decode(file.readText()).tracks.mapNotNullTo(held) { it.uri }
            }
            held
        }.getOrNull()
    }
}
