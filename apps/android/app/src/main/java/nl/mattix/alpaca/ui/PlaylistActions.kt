// SPDX-License-Identifier: GPL-3.0-or-later

package nl.mattix.alpaca.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import nl.mattix.alpaca.state.LibraryOps
import nl.mattix.alpaca.state.MediaStoreAudio
import nl.mattix.alpaca.state.PickerPrompts
import nl.mattix.alpaca.state.WinampViewModel
import nl.mattix.alpaca.ui.window.PlaylistMenuActions

/**
 * The playlist menu entries that need something only the screen can hold: a
 * document picker, and the audio permission behind the device's library.
 *
 * The permission is asked for before a picker opens, while it is not held. Refusing it does
 * not stop the add: the picker opens either way, and the picked document plays on its own
 * grant.
 */
@Composable
fun rememberPlaylistActions(vm: WinampViewModel): PlaylistMenuActions {
    val noPicker = {
        vm.state.prompt = PickerPrompts.noFilePicker(vm.words) { vm.state.prompt = null }
    }
    // what the open picker was asked for: the three verbs share one launcher, and its
    // callback cannot tell them apart
    var audioAsked by remember { mutableStateOf(Picked.ADD) }
    val audioPicker =
        rememberDocumentPicker(
            onUnavailable = {
                audioAsked = Picked.ADD
                vm.state.prompt =
                    PickerPrompts.noFilePicker(
                        vm.words,
                        onDone = { vm.state.prompt = null },
                        openLibrary = { vm.libraryOps.open() },
                    )
            },
        ) { uri ->
            if (uri != null) {
                when (audioAsked) {
                    Picked.ADD -> vm.playlistFiles.addAudio(uri)
                    Picked.ADD_AND_PLAY -> vm.playlistFiles.addAudio(uri, thenPlay = true)
                    Picked.REPLACE -> vm.playlistFiles.playAudio(uri)
                }
            }
            audioAsked = Picked.ADD
        }
    // one launcher, two verbs, as with audioAsked
    var folderReplaces by remember { mutableStateOf(false) }
    val folderPicker =
        rememberFolderPicker(
            onUnavailable = {
                folderReplaces = false
                vm.libraryOps.open()
                vm.libraryOps.switchCategory(LibraryOps.Category.LISTS)
            },
        ) { uri ->
            if (uri != null) {
                if (folderReplaces) vm.playlistFiles.playFolder(uri) else vm.playlistFiles.addFolder(uri)
            }
            folderReplaces = false
        }
    val playlistExporter =
        rememberDocumentCreator(PLAYLIST_MIME, onUnavailable = noPicker) { uri ->
            if (uri != null) vm.playlistFiles.exportTo(uri)
        }

    var pendingAdd by remember { mutableStateOf<(() -> Unit)?>(null) }
    val libraryPermission =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            // a granted library can also re-find rows whose grants have lapsed
            if (granted) vm.playlistFiles.healRestoredEntries()
            pendingAdd?.invoke()
            pendingAdd = null
        }
    val withLibrary: (() -> Unit) -> Unit = { add ->
        if (vm.playlistFiles.canReadLibrary()) {
            add()
        } else {
            pendingAdd = add
            if (!tryStart { libraryPermission.launch(MediaStoreAudio.permission()) }) {
                pendingAdd = null
                add()
            }
        }
    }

    // one remembered instance: these actions are a remember key downstream, and a fresh
    // object per recomposition would rebuild the playlist's widgets and reset their
    // gesture state
    return remember(vm) {
        PlaylistMenuActions(
            addFile = {
                audioAsked = Picked.ADD
                withLibrary { audioPicker(arrayOf("audio/*")) }
            },
            addFileThenPlay = {
                audioAsked = Picked.ADD_AND_PLAY
                withLibrary { audioPicker(arrayOf("audio/*")) }
            },
            playFile = {
                audioAsked = Picked.REPLACE
                withLibrary { audioPicker(arrayOf("audio/*")) }
            },
            addDir = {
                folderReplaces = false
                withLibrary { folderPicker(null) }
            },
            playDir = {
                folderReplaces = true
                withLibrary { folderPicker(null) }
            },
            saveList = { vm.playlistFiles.saveList { name -> playlistExporter(name) } },
            loadList = { vm.state.playlistTabsOpen = true },
        )
    }
}

/**
 * What was asked of the one audio picker: [ADD] appends, [ADD_AND_PLAY] appends and plays
 * what it appended, [REPLACE] replaces the queue.
 */
private enum class Picked {
    ADD,
    ADD_AND_PLAY,
    REPLACE,
}

/** What an .m3u is called on this platform; the picker needs a type to create one. */
private const val PLAYLIST_MIME = "audio/x-mpegurl"
