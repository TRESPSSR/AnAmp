// SPDX-License-Identifier: GPL-3.0-or-later

package nl.mattix.alpaca.state

import android.app.Application
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nl.mattix.alpaca.R
import nl.mattix.alpaca.core.model.TrackKey
import nl.mattix.alpaca.core.model.Transport
import nl.mattix.alpaca.core.model.displayName
import nl.mattix.alpaca.core.model.durationSec
import nl.mattix.alpaca.core.playback.BrowseSource
import nl.mattix.alpaca.core.playback.PlaybackBackend
import nl.mattix.alpaca.core.player.PlayerFacade
import nl.mattix.alpaca.skin.Skin
import nl.mattix.alpaca.state.overlay.OverlayOps
import nl.mattix.alpaca.state.overlay.OverlayStore
import nl.mattix.alpaca.state.overlay.OverlaySupport
import nl.mattix.alpaca.ui.menu.promptFor
import nl.mattix.alpaca.wal.WalApart
import nl.mattix.alpaca.wal.WalGate
import nl.mattix.alpaca.wal.WalLook
import nl.mattix.alpaca.wal.WalPlayer
import nl.mattix.alpaca.wal.WalPrepare
import nl.mattix.alpaca.wal.WalSettings
import nl.mattix.alpaca.wal.WalSharp
import kotlin.math.roundToInt

/**
 * Where the app is wired together.
 *
 * It builds the collaborators (manual DI, so this is the one place that names them),
 * mirrors the backend's StateFlow into [WinampState]'s snapshot fields through a single
 * collector, and forwards user intents to the [PlayerFacade]. It holds no playback logic.
 *
 * The animation clocks are in `ui/UiClocks.kt`, reading and writing disk is in
 * [PersistenceOps], and the playlist's file operations are in [PlaylistFileOps].
 */
class WinampViewModel
    // the stores tests swap, and whether the engine draws classic skins
    @Suppress("LongParameterList")
    @JvmOverloads
    constructor(
        app: Application,
        // the real backend outlives this ViewModel (background playback) and is built by
        // PlaybackRoot, which the widget also uses; tests inject a scoped mock
        createBackend: (CoroutineScope) -> PlaybackBackend = { PlaybackRoot.backend(app) },
        presetStore: EqPresetStore = PrefsEqPresetStore(app),
        skinLibrary: SkinLibrary = SkinLibrary(app),
        private val playlistStore: PlaylistStore = PlaylistStore(app),
        private val transportStore: TransportStore = TransportStore(app),
        private val windowStore: WindowStore = WindowStore(app),
        browseSource: (MusicSource) -> BrowseSource = { Libraries.of(app, it) },
        playlistLibrary: PlaylistLibrary = PlaylistLibrary(java.io.File(app.filesDir, "playlists")),
        stationStore: StationStore = StationStore(java.io.File(app.filesDir, "stations.m3u")),
        bookmarkStore: BookmarkStore = BookmarkStore(java.io.File(app.filesDir, "bookmarks.m3u")),
        /** Whether the engine draws classic skins; see [SkinOps]. Tests that run without the engine turn it off. */
        classicLooks: Boolean = true,
    ) : AndroidViewModel(app),
        nl.mattix.alpaca.ui.window.WindowControls {
        /**
         * The app's strings, in the phone's language, for the menus, prompts and notices that are
         * worded outside a composable. A composable uses `stringResource` instead.
         */
        val words: Words = Words.of(app)

        override val state = WinampState()

        private val backend = createBackend(viewModelScope)
        internal val tabs get() = backend as? PlayerTabs
        private val facade = PlayerFacade(backend)

        /** Not a constructor parameter: tests reach it through the prefs the app writes. */
        private val visualsStore = VisualsStore(app)
        private val eqStore = EqStore(app)
        private val library = MediaStoreAudio(app)
        private val readable = ReadableUri(app, library)
        private val mediaFiles = MediaFiles(app, library, readable::of)
        val playlistOps = PlaylistOps(state, facade, words)
        val volumeModes = VolumeModeStore(app)

        /** Whether windows may be collapsed to their title bar; see [ShadeStore]. */
        val shadeStore = ShadeStore(app)

        /** Whether a hold opens the magnifier; see [TapAssistStore]. */
        val tapAssistStore = TapAssistStore(app)

        /** The playlist's font and the height of a list's rows; see [ListStyleStore]. */
        val listStyleStore = ListStyleStore(app)

        /** Whether the welcome screen has been shown; see [WelcomeStore]. */
        val welcome = WelcomeStore(app)

        val eqOps = EqOps(state, facade, presetStore, words)
        private val displayPrefs = app.getSharedPreferences("anamp-display", 0)
        private var fullscreen by androidx.compose.runtime.mutableStateOf(displayPrefs.getBoolean("fullscreen", false))
        var playerFullscreen: Boolean
            get() = fullscreen
            set(value) {
                fullscreen = value
                displayPrefs.edit().putBoolean("fullscreen", value).apply()
            }

        internal val anampProfiles by lazy { AnAmpProfiles(app, this) }

        /** Preferences > Effects. */
        val dspOps = DspOps(app, facade)

        /** Non-null when the backend can feed real PCM to the visualizer. */
        val audioTap get() = facade.audioTap

        val skinOps =
            SkinOps(
                app,
                state,
                viewModelScope,
                skinLibrary,
                words = words,
                // the stored switch, not WalGate.on, which reads off until it has been read; sharp
                // pixels are read with it, so a modern skin's first frame already wears them
                modernOn = {
                    WalSharp.read(app)
                    WalApart.read(app)
                    WalGate.read(app)
                },
                // stored in order with the Preferences switch's changes
                turnModernOn = { WalGate.write(app, true) },
                classicLooks = classicLooks,
                openModern = { id, file, name, siblings ->
                    // the player is made before its look, and its file picker is the look's sink
                    val opened = arrayOfNulls<WalLook>(1)
                    val main = Handler(Looper.getMainLooper())
                    val player =
                        WalPlayer(
                            this,
                            state,
                            tapOf = { audioTap },
                            positionMs = { facade.state.value.positionMs },
                            openFile = { andPlay -> opened[0]?.sink?.openFile(andPlay) },
                            post = { main.post(it) },
                        )
                    WalLook(
                        id,
                        file,
                        name,
                        siblings,
                        app.cacheDir,
                        WalSettings(app),
                        player,
                        windowOpen =
                            WalPrepare.windowOpen(
                                libraryOpen = { state.libraryOpen },
                                visualizerOn = { state.milkdropOn },
                                alwaysOnTop = { overlayOps.gate.wanted },
                                filled = { nl.mattix.alpaca.wal.WalFilled.filled },
                            ),
                        listStyle = {
                            nl.mattix.alpaca.wal.WalListStyle(
                                skinFont = state.listFont == ListFont.SKIN,
                                rowExtra = state.rowHeight.px - RowHeight.CLASSIC.px,
                            )
                        },
                        wake = {
                            listOf(
                                player.watched(),
                                state.libraryOpen,
                                state.milkdropOn,
                                overlayOps.gate.wanted,
                                state.listFont,
                                state.rowHeight,
                            )
                        },
                    ).also { opened[0] = it }
                },
            )

        /** The skin each music source asks for, worn while its tracks play; see [SourceSkins]. */
        val sourceSkinOps = SourceSkinOps(SourceSkins(app), skinOps::wear)

        /** What Android Auto shows; see [AndroidAutoStore]. */
        val androidAutoStore = AndroidAutoStore(app)

        val presetOps = PresetOps(app, state, viewModelScope)

        /**
         * The floating player. The permission is read through [Settings.canDrawOverlays]
         * every time, because it can be withdrawn in system settings while Alpaca runs.
         * Android 11 is the first that can show it; see [OverlaySupport].
         */
        val overlayOps: OverlayOps =
            OverlayOps(
                OverlayStore(app),
                permitted = { Settings.canDrawOverlays(app) },
                mirror = { state.alwaysOnTop = it },
                supported = OverlaySupport.here,
                words = words,
            )

        /** The museum browser: its catalog, and what has been installed from it. */
        val onlineSkins =
            nl.mattix.alpaca.state.online.OnlineSkins
                .of(
                    skinOps,
                    skinLibrary,
                    nl.mattix.alpaca.state.online
                        .InstalledSkins(app),
                    viewModelScope,
                    words,
                    java.io.File(app.cacheDir, "previews"),
                )

        init {
            // a skin removed in the Skin Manager also loses its museum record and, for a modern
            // skin, what it remembered; a source or Android Auto, if it asked for it, goes back
            // to Default
            skinOps.onRemoved = { id ->
                onlineSkins.ops.forgetId(id)
                sourceSkinOps.skins.forgetSkin(id)
                androidAutoStore.forgetSkin(id)
                WalSettings(app).forget(id)
            }
        }

        /** Winamp's bookmarks: the list, with Open and Enqueue. */
        val bookmarkOps =
            BookmarkOps(
                bookmarkStore,
                state,
                viewModelScope,
                // a bookmark is read from disk like a saved list; see FolderAccessOps.listRead
                queue = { tracks, from ->
                    facade.setQueue(tracks, from)
                    viewModelScope.launch { folderAccess.listRead(tracks) }
                },
                append = { tracks ->
                    facade.enqueue(tracks)
                    viewModelScope.launch { folderAccess.listRead(tracks) }
                },
                words = words,
            )

        /** Preferences > Plug-ins: installing and removing .lua files. */
        val pluginOps = PluginOps(app, facade, dspOps, viewModelScope)

        /** Which source the library window shows; see [LibrarySources]. */
        val librarySources =
            LibrarySources(
                LibrarySourceStore(app),
                // a source whose app is not installed is left out, so its rows are labeled
                // missing and not signed out
                MusicSource.present(BuiltinSourceRegistry.allExtras().filter { it.reachable(app) }.map { it.source }),
                BuiltinSourceRegistry
                    .allExtras()
                    .filter { it.reachable(app) && it.looksSignedIn(app) }
                    .map { it.source }
                    .toSet(),
                onReach = { state.reach = it },
            )

        /** The way back to a folder that can no longer be read; see [FolderAccessOps]. */
        val folderAccess =
            FolderAccessOps(
                state,
                facade,
                viewModelScope,
                playlistStore,
                readable,
                words = words,
            )

        /** The mark a pack's app gives or suggests for a source; see [PackMarks]. */
        private val packMark: (MusicSource) -> SourceMark? = { source -> PackMarks.forSource(app, source, source.shown(words)) }

        /** Every source the library can show, together; see [AllLibrary]. */
        private val allLibrary =
            AllLibrary { librarySources.usable.map { AllLibrary.Member(it, browseSource(it), markOf(it, words, packMark)) } }

        /** The library the window shows: every source together, or the one picked. */
        private val showingLibrary: () -> BrowseSource =
            { if (librarySources.showingAll) allLibrary else browseSource(librarySources.showing) }

        /** The lists the library makes itself, over what was added, played and bookmarked; see [SmartLists]. */
        private val smartLists =
            SmartLists(
                plays = { PlaybackRoot.playLog(app) },
                phone = { Libraries.phone(app) },
                bookmarks = bookmarkStore::list,
                words = words,
            )

        /** What the library the core draws asks of the player; see [ListStyleStore.coreLibrary]. */
        val coreLibraryPlay = CoreLibraryPlay(facade)

        /** The media library window: artists, albums, lists and radio. */
        val libraryOps =
            LibraryOps(
                showingLibrary,
                facade,
                state,
                viewModelScope,
                playlistLibrary,
                stationStore,
                nameOf = {
                    if (librarySources.showingAll) {
                        words.get(
                            R.string.source_all,
                        )
                    } else {
                        librarySources.showing.shown(words)
                    }
                },
                onListRead = folderAccess::listRead,
                words = words,
                // a source says whether its last answer got to the end
                wholeOf = { source -> (source as? PartialAnswers)?.whole ?: true },
                smartLists = {
                    val shown = if (librarySources.showingAll) librarySources.usable.toSet() else setOf(librarySources.showing)
                    smartLists.of(shown)
                },
                onOrder = { listStyleStore.albumOrder = it },
                infoOf = { uris -> withContext(Dispatchers.IO) { Libraries.infoOf(app, uris) } },
            )

        /** Picking a library, and what a sign-in or a sign-out changes; see [SourceOps]. */
        val sourceOps = SourceOps(state, librarySources, libraryOps)

        /**
         * The prompts for rows that cannot play; see [SourcePrompts]. The pages come from
         * the stored playlist, so a source whose app was uninstalled still has an address.
         */
        private val sourcePrompts =
            SourcePrompts(
                pages = { state.sourcePages },
                elsewhere = nl.mattix.alpaca.ui.prefs.MORE_SOURCES_URL,
                open = { page -> app.openOutside(android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse(page))) },
                settings = { source ->
                    PackSources.found
                        .firstOrNull { it.source == source }
                        ?.settings(app)
                        ?.let(app::openOutside)
                },
                words = words,
            )

        /** A song on the phone pressed while music access is off; see [LibraryPrompt]. */
        private val libraryPrompt by lazy {
            LibraryPrompt(canRead = playlistFiles::canReadLibrary)
        }

        init {
            // a source that reports account changes relabels its playlist rows when
            // somebody signs in or out
            sourceOps.follow(app, viewModelScope)
            // the source pages recorded in the stored playlist, read off the main thread
            viewModelScope.launch {
                val known = withContext(Dispatchers.IO) { playlistStore.pagesKnown() }
                if (known.isNotEmpty()) state.sourcePages = known
            }
        }

        /** Preferences > Music sources > This Phone: how much music, and a scan; see [PhoneLibrary]. */
        val phoneLibrary = PhoneLibrary(app, viewModelScope)

        /** Preferences > Support Alpaca: tips, bought through the store; see [TipJar]. */
        val tipJar = TipJar(Store.till(app) ?: NoTill, TipLedger(app), viewModelScope)

        // the home screen widget's mirror of the player is started by PlaybackRoot, since
        // the player outlives every window

        /** What this session leaves for the next one: settings, queue, visuals, windows. */
        val persistence =
            PersistenceOps(
                state,
                facade,
                viewModelScope,
                playlistStore,
                transportStore,
                windowStore,
                visualsStore,
                eqStore,
                namedElsewhere = {
                    val lists = playlistLibrary.uris()
                    val bookmarks = bookmarkStore.uris()
                    val parked = PlayerTabs.saved(app)
                    if (lists == null || bookmarks == null || parked == null) null else lists + bookmarks + parked
                },
            )

        /** Winamp's Alt+3. Not a constructor parameter: tests exercise [TrackInfoOps] directly. */
        val trackInfoOps =
            TrackInfoOps(
                state,
                FileInfoSource(app, liveSampleRateKhz = state::liveSampleRateKhz, readable = readable::of),
                viewModelScope,
                words,
            )

        /** LIST > SAVE/LOAD LIST, which need a document picker and the file system. */
        val playlistFiles =
            PlaylistFileOps(
                app,
                state,
                facade,
                playlistStore,
                viewModelScope,
                library,
                mediaFiles,
                playlistLibrary,
                onListDeleted = { name -> libraryOps.savedListDeleted(name); tabs?.deleted(name) },
                onRename = { from, to -> tabs?.renamed(from, to) },
                onSaved = { tabs?.refresh() },
                onOpenNamed = tabs?.let { it::openNamed },
                prepareLocal = { replace -> tabs?.prepareLocal(replace) },
                onListRead = folderAccess::listRead,
            )

        /** The skin every canvas draws with; null until the bundled one decodes. */
        val skin: Skin? get() = skinOps.skin

        init {
            // a plug-in's script finishes loading on a worker, so the list of effects can
            // change after the page has been drawn
            viewModelScope.launch {
                facade.effectsFlow.drop(1).collect {
                    dspOps.refresh()
                    pluginOps.settled()
                }
            }
            // before anything plays, so the slider moves the volume the listener chose
            facade.setVolumeMode(volumeModes.mode)
            // before the first window is drawn; the stores hold the settings and the
            // render state follows them
            state.shadeEnabled = shadeStore.enabled
            state.tapAssist = tapAssistStore.enabled
            state.listFont = listStyleStore.font
            state.rowHeight = listStyleStore.rowHeight
            state.albumOrder = listStyleStore.albumOrder
            state.rowFormat = listStyleStore.rowFormat
            viewModelScope.launch {
                snapshotFlow { shadeStore.enabled }.collect { state.shadeEnabled = it }
            }
            viewModelScope.launch {
                snapshotFlow { tapAssistStore.enabled }.collect { state.tapAssist = it }
            }
            viewModelScope.launch {
                snapshotFlow { listStyleStore.font }.collect { state.listFont = it }
            }
            viewModelScope.launch {
                snapshotFlow { listStyleStore.rowHeight }.collect { state.rowHeight = it }
            }
            viewModelScope.launch {
                snapshotFlow { listStyleStore.marks }.collect { state.listMarks = it }
            }
            viewModelScope.launch {
                snapshotFlow { listStyleStore.albumOrder }.collect { state.albumOrder = it }
            }
            // the windows follow once the typing between the blocks stops, so a page of songs is
            // written again once and not at every letter
            viewModelScope.launch {
                snapshotFlow { listStyleStore.rowFormat }.collectLatest { format ->
                    if (format == state.rowFormat) return@collectLatest
                    delay(ROW_FORMAT_SETTLE_MS)
                    state.rowFormat = format
                    libraryOps.restyle()
                }
            }
            // the playlist's rows ask the library's index only for a format that names more than
            // a track carries, and again when the phone's music is read again, which can bring tags
            viewModelScope.launch {
                snapshotFlow { state.rowFormat.needsIndex to state.playlist }.collectLatest { (needed, tracks) ->
                    if (!needed) {
                        state.rowInfo = emptyMap()
                        return@collectLatest
                    }
                    Libraries.phone(app).revision.collect {
                        state.rowInfo = withContext(Dispatchers.IO) { Libraries.infoOf(app, tracks.mapNotNull { it.uri }) }
                    }
                }
            }
            // a row's source needs telling apart only when there is more than one. A pack's mark is
            // read from its app, off the main thread, and again when the pack changes, as an update
            // can bring another
            viewModelScope.launch {
                snapshotFlow { librarySources.usable to PackMarks.changes }.collectLatest { (usable, _) ->
                    state.sourceMarks =
                        if (usable.size > 1) {
                            withContext(Dispatchers.IO) { usable.associate { it.id to markOf(it, words, packMark) } }
                        } else {
                            emptyMap()
                        }
                }
            }
            // a library read again while it is shown reaches the window; see ShelfUpdates. With
            // every source together, any of them read again does.
            viewModelScope.launch {
                snapshotFlow {
                    if (librarySources.showingAll) librarySources.usable else listOf(librarySources.showing)
                }.collectLatest { shown ->
                    shown
                        .mapNotNull { (browseSource(it) as? ShelfUpdates)?.revision?.drop(1) }
                        .merge()
                        .collect { libraryOps.shelfChanged() }
                }
            }
            // restores what a previous session left: settings, queue, visuals, windows
            persistence.start()
            PlaybackRoot.persistenceAttached = true
            PlaybackRoot.follow(state)
            skinOps.start()
            // modern skins turned on or off while the app runs; the first value is skipped,
            // as start reads the switch itself
            viewModelScope.launch { snapshotFlow { WalGate.on }.drop(1).collect(skinOps::betaChanged) }
            presetOps.start()
            dspOps.start() // pushes the stored rack
            // the installed plug-ins reach the backend, and the rack is then decoded again;
            // see PluginOps.start
            pluginOps.start()
            // a playlist restored from disk may hold uris whose grants lapsed; with the
            // library readable those rows can be found again
            playlistFiles.healRestoredEntries()
            // the sequence number of the last notice shown; see BackendState.noticeSeq
            var shownUpTo = 0L
            // single mirror: backend state -> snapshot fields the canvases read
            viewModelScope.launch {
                facade.state.collect { b ->
                    if (b.currentIndex != state.currentIndex) {
                        // a new title scrolls from its start
                        state.marqueeStep = 0
                        state.marqueePixels = 0
                    }
                    // the last track that played; it is set while playing and not cleared
                    if (b.transport == Transport.Playing) b.currentTrack?.let { state.lastPlayed = it }
                    state.transport = b.transport
                    state.currentTimeSec = (b.positionMs / 1000).toInt()
                    state.currentIndex = b.currentIndex
                    state.playlist = b.queue
                    state.streamBitrateKbps = b.streamBitrateKbps
                    state.streamSampleRateKhz = b.streamSampleRateKhz
                    state.streamChannels = b.streamChannels
                    state.station = b.station
                    state.connecting = b.connecting
                    state.volume = (b.volumeFraction * 100).roundToInt()
                    state.shuffle = b.shuffle
                    state.repeat = b.repeat
                    // a notice is part of the state, and is shown once per time it is
                    // raised: noticeSeq only grows, so a dialog the listener closed does
                    // not come back for the same notice, and does for the next one
                    val notice = b.notice
                    if (notice != null && b.noticeSeq > shownUpTo) {
                        shownUpTo = b.noticeSeq
                        // a notice follows a press that found nothing to play. Rows that
                        // cannot play are otherwise skipped without a prompt. A prompt
                        // that names the source and where to fix it is preferred; the
                        // notice's own words are used when the source cannot be named
                        val onDone = { state.prompt = null }
                        state.prompt =
                            sourcePrompts.of(state.playlist, state.reach, onDone)
                                ?: promptFor(notice, words, onDone)
                    }
                }
            }
            // Winamp's AUTO: a track that loads brings its own curve. Keyed by the song,
            // not by the queue entry, because the entry is rewritten while it plays (the
            // decoder patches its bitrate in) and the curve must not be reloaded then.
            viewModelScope.launch {
                facade.state
                    .map { it.currentTrack }
                    .distinctUntilChangedBy { track -> track?.let(TrackKey::of) }
                    .collect { eqOps.trackChanged(it) }
            }
            // a music source may ask for its own skin, worn while the current track is
            // from it. Keyed by source, so consecutive tracks from one source change nothing
            viewModelScope.launch {
                facade.state
                    .map { it.currentTrack?.let(SourceForRows::of) }
                    .filterNotNull()
                    .distinctUntilChanged()
                    .collect(sourceSkinOps::playingFrom)
            }
        }

        /** Preferences: whose volume the slider moves, stored for the next launch. */
        fun setVolumeMode(mode: nl.mattix.alpaca.core.model.VolumeMode) {
            volumeModes.mode = mode
            facade.setVolumeMode(mode)
        }

        /** Whether the backend offers that choice; see [nl.mattix.alpaca.core.model.Capabilities.canAttenuate]. */
        val canAttenuate get() = facade.capabilities.canAttenuate

        override fun play() {
            val row = state.playlist.getOrNull(state.currentIndex)
            // from a stop the press is for this row; a paused or playing one is open already
            if (state.transport == Transport.Stopped && row != null && folderAccess.pressed(row)) return
            facade.play()
            libraryPrompt.of(row)?.let { state.libraryAsk = it }
        }

        override fun pause() = facade.pause()

        override fun stop() = facade.stop()

        override fun next() = facade.next()

        override fun previous() = facade.previous()

        override fun playTrack(index: Int) {
            val row = state.playlist.getOrNull(index) ?: return
            // a row whose folder can no longer be read is taken care of there
            if (folderAccess.pressed(row)) return
            // the press goes through: the player skips a row nothing can open and plays
            // the next one it can. The prompt says why this row cannot play
            facade.playAt(index)
            if (state.prompt == null) {
                sourcePrompts.forRow(row, state.reach) { state.prompt = null }?.let { state.prompt = it }
            }
            // a song on the phone without the audio permission asks for the permission
            libraryPrompt.of(row)?.let { state.libraryAsk = it }
        }

        /**
         * The audio permission was given after [LibraryPrompt] asked: the pressed song
         * plays, wherever it is in the list by then. Nothing plays if it was removed.
         */
        fun accessGiven(ask: LibraryAsk) {
            playlistFiles.healRestoredEntries()
            val index = state.playlist.indexOfFirst { it.id == ask.then.id && it.uri == ask.then.uri }
            if (index >= 0) facade.playAt(index)
        }

        override fun seekTo(fraction: Float) {
            facade.seekToFraction(fraction)
            state.seekPreview = null
        }

        override fun setVolume(fraction: Float) = facade.setVolume(fraction)

        /**
         * Winamp's balance, -100..+100. The slider position is kept in [WinampState]; the
         * facade is given the pan as -1..1.
         */
        override fun setBalance(balance: Int) {
            val was = state.balance
            state.balance = balance.coerceIn(-BALANCE_RANGE, BALANCE_RANGE)
            if (state.balance == 0 && was != 0) state.snaps++
            facade.setBalance(state.balance / BALANCE_RANGE.toFloat())
        }

        override fun toggleShuffle() = facade.setShuffle(!state.shuffle)

        /** Winamp's Stop with fadeout. */
        fun stopWithFadeout() = facade.stopWithFadeout()

        /** Winamp's Stop after current track. The flag is kept in [WinampState] and the backend acts on it. */
        fun setStopAfterCurrent(on: Boolean) {
            state.stopAfterCurrent = on
            facade.setStopAfterCurrent(on)
        }

        /** Winamp's Ctrl+J: seeks to a typed time. */
        fun promptJumpToTime() {
            val length = state.playlist.getOrNull(state.currentIndex)?.durationSec ?: return
            if (length <= 0) return
            state.namePrompt =
                NamePrompt(
                    title = words.get(R.string.prompt_jump_to_time_title),
                    initial = "",
                    confirmLabel = words.get(R.string.prompt_jump_to_time_confirm),
                ) { typed ->
                    state.namePrompt = null
                    JumpToTime.seconds(typed)?.let { seconds ->
                        seekTo(seconds.coerceIn(0, length).toFloat() / length)
                    }
                }
        }

        /** Winamp's J: the queue in a searchable list; the chosen row plays. */
        fun promptJumpToFile() {
            if (state.playlist.isEmpty()) return
            state.presetPicker =
                PresetPicker(
                    title = words.get(R.string.jump_to_file_title),
                    entries =
                        state.playlist.mapIndexed { index, track ->
                            PresetEntry("$index", track.displayName, "${index + 1}")
                        },
                    confirmLabel = words.get(R.string.prompt_jump_to_time_confirm),
                    emptyMessage = words.get(R.string.jump_to_file_empty),
                ) { keys ->
                    keys.firstOrNull()?.toIntOrNull()?.let(::playTrack)
                }
        }

        override fun toggleRepeat() = facade.setRepeat(!state.repeat)

        // the equalizer's and the playlist's intents, forwarded so a window's widgets need
        // only WindowControls
        override fun toggleEq() = eqOps.toggleOn()

        override fun setBand(
            index: Int,
            value: Int,
        ) = eqOps.setBand(index, value)

        override fun setPreamp(value: Int) = eqOps.setPreamp(value)

        override fun resetBands() = eqOps.resetBands()

        override fun presetsMenu(anchor: nl.mattix.alpaca.state.MenuAnchor) = eqOps.presetsMenu(anchor)

        override fun scrollBy(
            rows: Int,
            visibleRows: Int,
        ) = playlistOps.scrollBy(rows, visibleRows)

        override fun selectTrack(index: Int) = playlistOps.selectTrack(index)

        override fun selectZero() = playlistOps.selectZero()

        /**
         * Main menu > Exit, as in Winamp: the music stops and nothing of the backend keeps
         * running, the media notification included. It goes through the facade, so this
         * class names no backend host.
         */
        fun exit() {
            // flush any pending playlist/current-track write before tearing down
            persistence.flush()
            // the widget's mirror stops with the player
            PlaybackRoot.stopMirroring()
            facade.exit()
        }

        /** Keeps the backend alive while the floating player is the only window. */
        fun keepPlayingWithoutAWindow() = facade.keepAlive()

        /** Writes an edit still held by the save debounce, which would otherwise be lost with the scope. */
        override fun onCleared() {
            super.onCleared()
            persistence.flush()
        }

        // nothing else is released here: the Media3 backend lives in Media3PlaybackHost so
        // playback survives the activity, and PlaybackService owns teardown

        private companion object {
            /** Winamp's balance slider runs -100..+100 either side of center. */
            const val BALANCE_RANGE = 100

            /** How long the row format rests before the windows write their songs in it. */
            const val ROW_FORMAT_SETTLE_MS = 300L
        }
    }
