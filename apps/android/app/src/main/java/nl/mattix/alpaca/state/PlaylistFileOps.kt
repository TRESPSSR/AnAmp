// SPDX-License-Identifier: GPL-3.0-or-later

package nl.mattix.alpaca.state

import android.app.Application
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nl.mattix.alpaca.R
import nl.mattix.alpaca.core.model.Track
import nl.mattix.alpaca.core.model.Transport
import nl.mattix.alpaca.core.player.PlayerFacade
import java.time.LocalDate
import org.acoustixaudio.eva.importer.ImportStore

/**
 * The playlist's file operations: ADD > FILE and ADD > DIR, REM > MISC's dead-file sweep,
 * and Winamp's LIST > SAVE LIST and LOAD LIST.
 *
 * These are the queue operations that touch storage, a document picker or the media
 * library; the queue edits themselves are in [PlaylistOps].
 */
@Suppress("LongParameterList") // storage, library, picker and scope are all needed here
class PlaylistFileOps(
    private val app: Application,
    private val state: WinampState,
    private val facade: PlayerFacade,
    private val store: PlaylistStore,
    private val scope: CoroutineScope,
    private val library: MediaStoreAudio = MediaStoreAudio(app),
    private val mediaFiles: MediaFiles = MediaFiles(app, library),
    private val listsLibrary: PlaylistLibrary = PlaylistLibrary(java.io.File(app.filesDir, "playlists")),
    private val queue: PlaylistOps = PlaylistOps(state, facade, Words.of(app)),
    /** Where the file and library work happens. */
    private val io: kotlin.coroutines.CoroutineContext = Dispatchers.IO,
    /** Told the name of a saved list once it is deleted, so the library window can drop its row. */
    private val onListDeleted: (String) -> Unit = {},
    /** Told the rows of a saved list once they are read; see [FolderAccessOps.listRead]. */
    private val onListRead: suspend (List<Track>) -> Unit = {},
) {
    /** True when the device's audio library may be read; drives the permission prompt. */
    fun canReadLibrary() = library.hasPermission()

    /** Accepts the selection from the import screen and opens it as a saved player playlist. */
    internal fun openImport(id: String) {
        if (!id.matches(Regex("[a-f0-9-]{36}"))) return
        scope.launch {
            val result =
                withContext(io) {
                    runCatching {
                        ImportStore(app).use { imports ->
                            val collection = imports.collectionByPlaylist(id)?.takeIf { it.published } ?: return@use null
                            val tracks =
                                imports.tracks(collection.id)
                                    .filter { it.ready() }
                                    .mapNotNull { row ->
                                        val uri = Uri.parse(row.uri)
                                        if (uri.scheme !in setOf("content", "file", "http", "https")) return@mapNotNull null
                                        Track("import:${row.id}", row.artist, row.title, row.duration, uri = row.uri)
                                    }
                            if (tracks.isEmpty()) return@use emptyList()
                            val label = "${collection.title.take(70)} · ${id.take(8)}"
                            tracks.takeIf { listsLibrary.save(label, tracks) }
                        }
                    }.getOrNull()
                }
            when {
                result == null -> importNotice(R.string.anamp_import_failed)
                result.isEmpty() -> importNotice(R.string.anamp_import_empty)
                else -> {
                    facade.setQueue(result)
                    app.getSharedPreferences("anamp-import-player", 0).edit().putString("current", id).apply()
                }
            }
        }
    }

    private fun importNotice(message: Int) {
        state.prompt = AmpPrompt(app.getString(R.string.anamp_import), app.getString(message), app.getString(android.R.string.ok), null) {
            state.prompt = null
        }
    }

    internal suspend fun savedPlaylists(): List<PlaylistLibrary.Entry> = withContext(io) { listsLibrary.list() }

    internal fun openSavedPlaylist(name: String) {
        scope.launch {
            val tracks = withContext(io) { listsLibrary.load(name) } ?: return@launch
            onListRead(tracks)
            facade.setQueue(tracks)
        }
    }

    internal suspend fun renameSavedPlaylist(from: String, to: String): Boolean =
        withContext(io) { listsLibrary.rename(from, to.trim().take(80)) }

    /**
     * Re-finds restored rows whose uri does not open, once the library can be read.
     * Called on launch and whenever the permission is granted.
     */
    fun healRestoredEntries() {
        if (!library.hasPermission()) return
        scope.launch {
            // read from the backend: at launch this can run before the render state has
            // received the queue
            val before = facade.state.value.queue
            if (before.isEmpty()) return@launch
            val replacements =
                withContext(io) {
                    val healed =
                        PlaylistHealer.heal(
                            before,
                            playable = { uri -> mediaFiles.isAlive(Track("", "", "", 0, uri = uri)) },
                            lookUp = { name, durationMs -> library.findByName(name, durationMs) },
                        )
                    PlaylistHealer.replacements(before, healed)
                }
            if (replacements.isEmpty()) return@launch
            // applied to the queue as it is by then: tracks may have been added while the
            // lookups ran
            val live = facade.state.value
            val updated = PlaylistHealer.applyTo(live.queue, replacements)
            // only while stopped: replacing the queue mid-track would restart it
            if (updated != live.queue && state.transport == Transport.Stopped) {
                facade.setQueue(updated, live.currentIndex)
            }
        }
    }

    /**
     * ADD > FILE: reads tags off the main thread, then appends to the queue.
     *
     * [thenPlay] is for the file picker that Play opens on an empty playlist, where the
     * picked file should play. ADD > FILE passes false and leaves playback alone.
     */
    fun addAudio(
        uri: Uri,
        thenPlay: Boolean = false,
    ) = audio(uri, replace = false, thenPlay = thenPlay)

    /**
     * Winamp's Play file...: the queue becomes what was picked, and plays from the top.
     * ADD > FILE appends instead.
     */
    fun playAudio(uri: Uri) = audio(uri, replace = true, thenPlay = true)

    private fun audio(
        uri: Uri,
        replace: Boolean,
        thenPlay: Boolean,
    ) {
        scope.launch {
            // persist the grant first: the picker's grant ends with the process
            store.remember(uri)
            val track = withContext(io) { mediaFiles.readAdded(uri) }
            val base = if (replace) emptyList() else state.playlist
            val at = base.size
            facade.setQueue(base + track, if (thenPlay) at else state.currentIndex)
            if (thenPlay) facade.playAt(at)
        }
    }

    /**
     * ADD > DIR: every audio file in a picked folder, in the order a file manager shows
     * them, added at once and named by their files. Tags are read afterwards, one row at
     * a time.
     */
    fun addFolder(treeUri: Uri) = folder(treeUri, replace = false)

    /** Winamp's Play directory...: the folder becomes the queue and plays from the top. */
    fun playFolder(treeUri: Uri) = folder(treeUri, replace = true)

    private fun folder(
        treeUri: Uri,
        replace: Boolean,
    ) {
        scope.launch {
            store.rememberTree(treeUri)
            val tree = SafDocumentTree(app.contentResolver, treeUri)
            val files = withContext(io) { FolderScan.audioFiles(tree, tree.rootId) }
            if (files.isEmpty()) return@launch

            // The whole folder is added at once, each row named by its file, because the
            // per-file tag read is slow.
            val arriving = FolderScan.arrivals(files, System.nanoTime()) { tree.uriFor(it).toString() }
            val base = if (replace) emptyList() else state.playlist
            facade.setQueue(base + arriving)
            // Play directory... starts at the top of what was picked; ADD > DIR leaves the
            // player where it was
            if (replace) facade.playAt(0)

            // The tags are read one row at a time, so the list stays readable and playable
            // meanwhile.
            TagFill.run(
                rows = arriving,
                io = io,
                read = { entry ->
                    // kept under the tree's uri, not the library's; see readInTree
                    entry.uri?.let { uri ->
                        mediaFiles.readInTree(Uri.parse(uri)).copy(id = entry.id, defaultName = entry.defaultName)
                    }
                },
                patch = facade::patchTracks,
            )
        }
    }

    /** REM > MISC, Winamp's "Remove all dead files": drops entries whose media does not open. */
    fun removeDeadFiles() {
        scope.launch {
            val snapshot = state.playlist
            val dead = withContext(io) { snapshot.filterNot(mediaFiles::isAlive).map(Track::id).toSet() }
            queue.removeDead(dead)
        }
    }

    /**
     * LIST > SAVE LIST: asks where to save. In Alpaca's own library the list is browsable
     * in the media library's LISTS tab and needs no picker; as a file it is an `.m3u`
     * other players can read.
     */
    fun saveList(exportTo: (String) -> Unit) {
        state.choiceSheet =
            ChoiceSheet(
                title = app.getString(R.string.playlist_save_title),
                options =
                    listOf(
                        ChoiceSheet.Choice(
                            app.getString(R.string.playlist_save_in_alpaca),
                            app.getString(R.string.playlist_save_in_alpaca_note),
                        ) { saveToLibrary() },
                        ChoiceSheet.Choice(
                            app.getString(R.string.playlist_export),
                            app.getString(R.string.playlist_export_note),
                        ) { promptForName(exportTo) },
                    ),
            )
    }

    /** LIST > LOAD LIST: asks where to load from, with the same two places. */
    fun loadList(importFrom: () -> Unit) {
        state.choiceSheet =
            ChoiceSheet(
                title = app.getString(R.string.playlist_load_title),
                options =
                    listOf(
                        ChoiceSheet.Choice(
                            app.getString(R.string.playlist_open_from_alpaca),
                            app.getString(R.string.playlist_open_from_alpaca_note),
                        ) { loadFromLibrary() },
                        ChoiceSheet.Choice(
                            app.getString(R.string.playlist_import),
                            app.getString(R.string.playlist_import_note),
                        ) { importFrom() },
                    ),
            )
    }

    /** Asks for a name and passes it on, with the .m3u extension, to [onNamed]. */
    fun promptForName(onNamed: (String) -> Unit) {
        state.namePrompt =
            NamePrompt(
                title = app.getString(R.string.playlist_save_as_title),
                initial = PlaylistNaming.fileName(state.playlist, LocalDate.now()).removeSuffix(PlaylistNaming.EXTENSION),
                confirmLabel = app.getString(R.string.prompt_save),
            ) { typed ->
                state.namePrompt = null
                onNamed(PlaylistNaming.withExtension(typed))
            }
    }

    /** Saves the queue as a named list in the app's own library. */
    fun saveToLibrary() {
        promptForName { named ->
            val tracks = state.playlist
            val name =
                named
                    .removeSuffix(
                        PlaylistNaming.EXTENSION,
                    ).trim()
                    .ifEmpty { app.getString(R.string.playlist_default_name) }
            scope.launch {
                withContext(io) { listsLibrary.save(name, tracks) }
            }
        }
    }

    /** Writes the queue as an .m3u to a document the listener picked. */
    fun exportTo(uri: Uri) {
        val tracks = state.playlist
        val index = state.currentIndex
        scope.launch {
            withContext(io) {
                runCatching {
                    app.contentResolver.openOutputStream(uri)?.let { out -> store.export(out, tracks, index) }
                }.onFailure { Log.w(TAG, "Could not export the playlist", it) }
            }
        }
    }

    /**
     * Shows the lists saved in the app's library, to open one or to delete one. The picker
     * opens once they are read.
     */
    fun loadFromLibrary() {
        scope.launch {
            val saved = withContext(io) { listsLibrary.list() }
            state.presetPicker =
                PresetPicker(
                    title = app.getString(R.string.playlist_open_title),
                    entries =
                        saved.map {
                            PresetEntry(
                                it.name,
                                it.name,
                                app.getString(R.string.library_track_count_short, it.trackCount),
                            )
                        },
                    confirmLabel = app.getString(R.string.playlist_open_confirm),
                    emptyMessage = app.getString(R.string.playlist_open_empty),
                    extra =
                        PresetPicker.Extra(app.getString(R.string.prompt_delete), destructive = true) { keys ->
                            keys.firstOrNull()?.let(::promptDelete)
                        },
                ) { keys ->
                    val name = keys.firstOrNull() ?: return@PresetPicker
                    scope.launch {
                        val tracks = withContext(io) { listsLibrary.load(name) }
                        if (!tracks.isNullOrEmpty()) {
                            facade.setQueue(tracks)
                            onListRead(tracks)
                        }
                    }
                }
        }
    }

    /** Asks over the picker, which stays open and lists what is left once the list is gone. */
    private fun promptDelete(name: String) {
        state.prompt =
            deleteListPrompt(name, Words.of(app), onDone = { state.prompt = null }) {
                scope.launch {
                    if (withContext(io) { listsLibrary.delete(name) }) onListDeleted(name)
                    if (state.presetPicker != null) loadFromLibrary()
                }
            }
    }

    /**
     * LIST > LOAD LIST: replaces the queue with a picked .m3u.
     *
     * Entries the file names by path (as another player writes them) are listed but may
     * not open: scoped storage grants only the document that was picked.
     */
    fun import(uri: Uri) {
        scope.launch {
            val saved =
                withContext(io) {
                    runCatching {
                        app.contentResolver.openInputStream(uri)?.let { input ->
                            store.import(input)
                        }
                    }.onFailure { Log.w(TAG, "Could not load the playlist", it) }.getOrNull()
                }
            if (saved != null) facade.setQueue(saved.tracks, saved.currentIndex)
        }
    }

    private companion object {
        const val TAG = "PlaylistFileOps"
    }
}
