// SPDX-License-Identifier: GPL-3.0-or-later

package nl.mattix.alpaca.state

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import kotlinx.coroutines.sync.Mutex
import nl.mattix.alpaca.core.model.Track
import nl.mattix.alpaca.core.model.Transport
import nl.mattix.alpaca.ui.window.WindowScreen
import nl.mattix.alpaca.visualizer.core.PresetGaps
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KMutableProperty0
import kotlin.reflect.KProperty

/**
 * The commands the plug-in window accepts from the rest of the app. Implemented by
 * whatever is rendering; every call is run on the render thread, which holds the GL
 * context.
 */
interface VisualCommands {
    fun nextPreset()

    fun previousPreset()

    /** Plays the preset at [index] of [WinampState.presetNames]. */
    fun goToPreset(index: Int)
}

/** Winamp's click-to-cycle visualizer modes. */
enum class VisMode {
    Analyzer,
    Oscilloscope,
    Off,
    ;

    fun next(): VisMode = entries[(ordinal + 1) % entries.size]
}

/**
 * Which engine draws the plug-in window: Winamp's "Select plug-in".
 *
 * AVS and MilkDrop were separate plug-ins in Winamp and neither can run the other's
 * presets. AVS is the default (docs/avs-integration.md).
 */
enum class VisPlugin(
    val menuLabel: String,
) {
    /** `:visualizer:avs`: a reimplementation of Winamp's AVS that runs `.avs` presets. */
    Avs("AVS"),

    /** libprojectM via `:visualizer:projectm`, running `.milk` presets. Needs GLES 3. */
    Milkdrop("Milkdrop"),
}

/**
 * Render state for the canvases, one snapshot field per concern, so only the canvases that
 * read a changed field redraw. A single state object would redraw all six windows on every
 * drag or visualizer tick.
 *
 * Playback fields (transport, time, index, playlist, volume, shuffle, repeat) are mirrored
 * from the backend by WinampViewModel's collector. Draw code reads them; interactions go
 * through the ViewModel to the PlayerFacade.
 */
@Stable
class WinampState {
    var transport by mutableStateOf(Transport.Stopped)
    var currentTimeSec by mutableIntStateOf(0)
    var currentIndex by mutableIntStateOf(0)
    var playlist by mutableStateOf(FakeTracks.tracks)

    /**
     * Where each source's app is handed out, by source id, as the saved playlist records
     * it, for a source that is not installed. See [PlaylistCodec.Saved.sources].
     */
    var sourcePages by mutableStateOf(emptyMap<String, String>())

    var volume by mutableIntStateOf(78) // 0..100
    var balance by mutableIntStateOf(0) // -100..100

    /** Counts the times a balance or preamp set from a slider snapped to the middle or 0 dB; see [SnapTicks]. */
    var snaps by mutableIntStateOf(0)
    var shuffle by mutableStateOf(false)
    var repeat by mutableStateOf(false)

    var eqOn by mutableStateOf(true)
    var eqAuto by mutableStateOf(false)

    // 0..63 with 32 = 0 dB
    val eqBands = mutableStateListOf<Int>().apply { repeat(EQ_BANDS) { add(EqOps.CENTER) } }
    var preamp by mutableIntStateOf(EqOps.CENTER) // 0..63

    /**
     * Whether the phone is held sideways: the screen is wider than it is tall. Set by
     * whatever hosts the player (the activity, the floating window) before the windows are
     * laid out, so the first layout after a turn already shows the right arrangement.
     *
     * Each window keeps one arrangement for upright and one for sideways; see
     * [WindowPlacementState].
     */
    var sideways by mutableStateOf(false)

    /** The workspace on screen, upright or sideways; see [Workspace]. */
    val workspace: Workspace get() = Workspace.of(sideways = sideways)

    /**
     * Every window's placement, one entry per [WindowStore.WINDOWS] id. The named
     * properties below delegate to this map: `plOffset` is the playlist's `offset`, in the
     * arrangement for the workspace on screen.
     */
    private val placements = WindowPlacementState.forWindows { workspace }

    /** One window's placement; every id in play is one of [WindowStore.WINDOWS]. */
    fun placementOf(id: String): WindowPlacementState = placements.getValue(id)

    /** A window's property that may be unset, read with [default] in its place. */
    private fun <T : Any> KMutableProperty0<T?>.orDefault(default: T) =
        object : ReadWriteProperty<Any?, T> {
            override fun getValue(
                thisRef: Any?,
                property: KProperty<*>,
            ) = get() ?: default

            override fun setValue(
                thisRef: Any?,
                property: KProperty<*>,
                value: T,
            ) = set(value)
        }

    var eqVisible: Boolean by (placementOf(WindowStore.EQ)::open).orDefault(false)

    /**
     * Window shade: the window collapsed to its title bar, in the layout on screen. Stored
     * per window and per layout across restarts.
     */
    var mainShaded: Boolean by (placementOf(WindowStore.MAIN)::shaded).orDefault(false)

    var eqShaded: Boolean by (placementOf(WindowStore.EQ)::shaded).orDefault(false)

    var plShaded: Boolean by (placementOf(WindowStore.PLAYLIST)::shaded).orDefault(false)

    /**
     * Whether collapsing is offered at all; see [ShadeStore]. It is mirrored here so the
     * windows read it as render state and redraw when it changes.
     */
    var shadeEnabled: Boolean by mutableStateOf(ShadeStore.DEFAULT)

    /**
     * Whether holding a small control opens the magnifier over it; see [TapAssistStore].
     * Mirrored here for the same reason as [shadeEnabled].
     */
    var tapAssist: Boolean by mutableStateOf(TapAssistStore.DEFAULT)

    /**
     * The font of the playlist and the media library; see [ListStyleStore]. Mirrored here for the same
     * reason as [shadeEnabled].
     */
    var listFont: ListFont by mutableStateOf(ListStyleStore.DEFAULT_FONT)

    /** How tall a row of a list is; see [ListStyleStore]. Mirrored like [listFont]. */
    var rowHeight: RowHeight by mutableStateOf(ListStyleStore.DEFAULT_ROW_HEIGHT)

    /** The order of the library's ALBUMS page; see [ListStyleStore.albumOrder]. Mirrored like [listFont]. */
    var albumOrder: AlbumOrder by mutableStateOf(AlbumOrder.TITLE)

    /** How a list writes a song; see [ListStyleStore.rowFormat]. Mirrored like [listFont]. */
    var rowFormat: RowFormat by mutableStateOf(RowFormat.DEFAULT)

    /**
     * What the library's index knows of the playlist's tracks, by uri, for a [rowFormat] that
     * names more than a track carries; empty otherwise. Kept by [WinampViewModel].
     */
    var rowInfo: Map<String, TrackInfo> by mutableStateOf(emptyMap())

    /** Where the playlist's rows show their source's mark; see [ListStyleStore.marks]. Mirrored like [listFont]. */
    var listMarks: MarkPlace by mutableStateOf(MarkPlace.OFF)

    /**
     * The mark of each source this install shows, by its id; empty while there is only the
     * phone, when no row needs telling apart. Kept by [WinampViewModel].
     */
    var sourceMarks: Map<String, SourceMark> by mutableStateOf(emptyMap())

    /**
     * How many 25px steps wider than 275 the playlist is: Winamp's width index, as in
     * webamp (`size: [width, height]`, W = 275 + 25 * width).
     */
    var plCols: Int by (placementOf(WindowStore.PLAYLIST)::cols).orDefault(0)
    var plVisible: Boolean by (placementOf(WindowStore.PLAYLIST)::open).orDefault(false)

    // The plug-in window (AVS or Milkdrop), independent of the in-player visualizer.
    var milkdropOn: Boolean by (placementOf(WindowStore.MILKDROP)::open).orDefault(false)
    var milkdropFullscreen by mutableStateOf(false)

    /**
     * Whether a worn modern skin shows the visualizer in part of a window, as Winamp Modern's drawer
     * does in its visualizer mode; set by the skin's layer.
     */
    var visInSkin by mutableStateOf(false)

    /** Whether the visualizer fills the screen: fullscreen asked for while its window or a modern skin shows it. */
    val visualizerFullscreen: Boolean get() = milkdropFullscreen && (milkdropOn || visInSkin)
    var visPlugin by mutableStateOf(VisPlugin.Avs)

    /** Name of the preset pack the current engine runs; null is the engine's idle preset. */
    var presetPack by mutableStateOf<String?>(null)

    /** Whether the current engine plays the listener's favorites, from every pack, instead of [presetPack]. */
    var presetFavorites by mutableStateOf(false)

    /**
     * A preset to go to once the engine has loaded its list: one picked from a list that was not
     * playing yet, such as a favorite while a pack played. Cleared when used.
     */
    var presetWanted by mutableStateOf<String?>(null)
    var presetShuffle by mutableStateOf(false)

    /** The preset now showing, as the engine reported it. Shown in the window's title. */
    var presetName by mutableStateOf<String?>(null)

    /** What the engine could not show of that preset. */
    var presetGaps by mutableStateOf(PresetGaps.NONE)

    /** Whether the window says so when a preset is missing something; see [PresetNotice]. */
    var presetNotices by mutableStateOf(true)

    /**
     * Every preset in the loaded pack, by name, in the engine's playlist order, so an index
     * into this list is what [VisualCommands.goToPreset] takes. Empty while no pack is
     * loaded.
     */
    var presetNames by mutableStateOf<List<String>>(emptyList())

    /** The same presets' files, in the same order. */
    var presetPaths by mutableStateOf<List<String>>(emptyList())

    /** Whether a Material screen covers the player; its visual then rests, see `VisualizerView.resting`. */
    var playerCovered by mutableStateOf(false)

    /** Whether a preset's page covers the selector's preview; the preview then rests. */
    var visualPreviewHidden by mutableStateOf(false)

    /** Whether the preset selector's list is being scrolled; its preview then draws fewer frames. */
    var presetListScrolling by mutableStateOf(false)

    /** Whether the back gesture is pulling a screen aside, showing the player under it. */
    var screenPulled by mutableStateOf(false)

    /**
     * Whether the preset selector's preview is up. Its engine then leads: it takes the visual's
     * commands and says what is showing, and the plug-in window's engine follows it.
     */
    var visualPreviewOpen by mutableStateOf(false)

    /** The file of the preset showing, as the engine announced it; null for its idle preset. */
    var presetPath by mutableStateOf<String?>(null)

    /**
     * The commands the visual accepts, published by it while it is on screen, so a menu
     * item and a preferences page can reach the render thread without holding the view.
     * Null while the plug-in window is closed.
     */
    var visualCommands by mutableStateOf<VisualCommands?>(null)

    /** Set by the menu, consumed by the screen, which owns the document picker. */
    var presetPickRequested by mutableStateOf(false)

    /** Set by the menu, consumed by the screen, which navigates. */
    var presetManagerRequested by mutableStateOf(false)

    /**
     * Whether anything modal is up. The floating player uses it to decide whether to take
     * touches itself. It is defined next to the fields it reads, so a new modal is added
     * here too.
     */
    val modalShowing: Boolean
        get() =
            activeMenu != null || namePrompt != null || presetPicker != null ||
                bookmarkSheet != null || choiceSheet != null || trackInfo != null ||
                prompt != null || aboutOpen || skinSettings != null

    /**
     * The magnifier over a title bar, while a finger is holding one open. It is kept here
     * because it is drawn over all the windows and must not be clipped by one.
     */
    var loupe by mutableStateOf<nl.mattix.alpaca.ui.window.Loupe?>(null)

    /** The about box, opened from the logo in the corner of the main window. */
    var aboutOpen by mutableStateOf(false)

    /** The modern skin whose Skin Settings dialog is open, from Options > Skin Settings. */
    internal var skinSettings by mutableStateOf<nl.mattix.alpaca.wal.WalSurface?>(null)

    /**
     * Where the activity should navigate on arrival, set by the floating player, whose menu
     * can name a destination (Preferences, the museum) that only an activity can show. The
     * screen navigates and clears it. The player's route closes the screens over the player,
     * where a skin handed over from another app goes on.
     */
    var arrivalDestination by mutableStateOf<String?>(null)

    /**
     * Which page of that screen to open, where the screen has pages: "Widget settings" on
     * the widget's menu opens the widget's page of Preferences.
     */
    var arrivalPage by mutableStateOf<String?>(null)

    /**
     * The route this visit was for, when the visit came from outside the app.
     *
     * Done on a screen opened from the home screen widget goes back to the home screen.
     * The route is kept, so going deeper (Preferences into the museum) and pressing Done
     * comes back one step, and only leaving the route that was asked for leaves the app.
     *
     * [arrivalDestination] is cleared when the navigation happens; this lasts until the
     * visit ends.
     */
    var arrivedAt by mutableStateOf<String?>(null)

    /**
     * Whether one of the player's modals other than the menu is on screen (everything
     * `AmpModals` draws apart from the menu). The widget's menu host closes when the menu
     * closes, unless this says a dialog the menu opened is showing.
     */
    fun showingAModal(): Boolean =
        presetPicker != null ||
            trackInfo != null ||
            choiceSheet != null ||
            bookmarkSheet != null ||
            namePrompt != null ||
            prompt != null ||
            modernOffer != null ||
            aboutOpen ||
            skinSettings != null

    /**
     * Leaving the app ends a visit that came from outside it, so a later Done inside the
     * app does not leave the app.
     */
    fun leftTheApp() {
        arrivedAt = null
    }

    /**
     * Whether leaving [route] ends a visit that came from outside the app. A true answer
     * clears the visit, so it is given once.
     */
    fun leavingEndsTheVisit(route: String): Boolean {
        if (arrivedAt != route) return false
        arrivedAt = null
        return true
    }

    var selectedRows by mutableStateOf(setOf<Int>())
    var playlistScroll by mutableIntStateOf(0) // first visible row index
    var openMenu by mutableStateOf<String?>(null) // expanded bottom-bar menu id, e.g. "pl.menu.add"

    // the skin library window
    var skinManagerOpen by mutableStateOf(false)

    var skinEntries by mutableStateOf(emptyList<SkinEntry>())
    var skinScroll by mutableIntStateOf(0)

    /** Where the skin manager floats, in virtual px from screen center. */
    var skinManagerOffset: androidx.compose.ui.unit.IntOffset by (
        placementOf(
            WindowStore.SKINS,
        )::offset
    ).orDefault(IntOffset.Zero)

    /** How many rows the skin manager shows; null until the listener resizes it. */
    var skinRows: Int? by placementOf(WindowStore.SKINS)::size

    // the media library window
    var libraryOpen by mutableStateOf(false)
    var libraryScroll by mutableIntStateOf(0)
    var libraryOffset: androidx.compose.ui.unit.IntOffset by (placementOf(WindowStore.LIBRARY)::offset).orDefault(IntOffset.Zero)

    /**
     * How many rows the library shows; null until it is resized, which opens it at
     * [nl.mattix.alpaca.ui.window.LibraryLayout.defaultRows].
     */
    var libraryRows: Int? by placementOf(WindowStore.LIBRARY)::size

    /** How many 25px steps wider than its narrowest the library is drawn. */
    var libraryCols: Int by (placementOf(WindowStore.LIBRARY)::cols).orDefault(0)

    /**
     * Where the playlist floats, and how tall it is. A null offset means the layout places
     * it: docked under the stack. A null size fills what is left.
     */
    var plOffset: androidx.compose.ui.unit.IntOffset? by placementOf(WindowStore.PLAYLIST)::offset
    var plSegments: Int? by placementOf(WindowStore.PLAYLIST)::size

    /**
     * Where the player, the equalizer and the plug-in window float. Null means the layout
     * places them in the classic stack, until the listener drags one.
     */
    var mainOffset: androidx.compose.ui.unit.IntOffset? by placementOf(WindowStore.MAIN)::offset
    var eqOffset: androidx.compose.ui.unit.IntOffset? by placementOf(WindowStore.EQ)::offset
    var milkdropOffset: androidx.compose.ui.unit.IntOffset? by placementOf(WindowStore.MILKDROP)::offset

    /** How tall the visual is, in resize steps; null is its default height. */
    var milkdropSteps: Int? by placementOf(WindowStore.MILKDROP)::size

    /** Steps wider than 275, like the playlist's; Winamp's width index. */
    var milkdropCols: Int by (placementOf(WindowStore.MILKDROP)::cols).orDefault(0)

    /** The skin browser's width index. */
    var skinCols: Int by (placementOf(WindowStore.SKINS)::cols).orDefault(0)

    /** The first row a window's handle may be on: below the strip kept for the notification shade. */
    var safeTop by mutableIntStateOf(0)

    /** The lowest row a window may reach: the screen minus the gesture bar. */
    var safeBottom by mutableIntStateOf(0)

    /**
     * The screen as the layout pass last published it, for the code that places windows
     * outside a layout pass; before the first one, the whole screen is safe.
     */
    fun screen() = WindowScreen(screenW, screenH, safeTop, safeBottom.takeIf { it > 0 } ?: screenH)

    /**
     * Every visible window's rectangle in screen space, for docking. Written by the
     * windows as they lay out; read only during a drag.
     */
    val windowRects = androidx.compose.runtime.mutableStateMapOf<String, androidx.compose.ui.unit.IntRect>()

    /**
     * The height of each window's drag handle, which has to stay reachable. A group drag
     * clamps by whichever member meets the edge first, and handle heights differ.
     */
    val windowHandles = androidx.compose.runtime.mutableStateMapOf<String, Int>()

    /**
     * What a window may dock against: every other window on screen, except the ones it is
     * carrying, whose rectangles lag a frame behind during the drag.
     */
    fun neighboursOf(
        id: String,
        carrying: Set<String> = emptySet(),
    ): List<androidx.compose.ui.unit.IntRect> =
        windowRects.entries.filter { it.key != id && it.key !in carrying }.map { it.value }

    /** The screen size in virtual px; published by the layout pass. */
    var screenW by mutableIntStateOf(0)
    var screenH by mutableIntStateOf(0)

    /** Each workspace's windows, bottom to top; the last one is drawn on top. */
    private val orders =
        androidx.compose.runtime.mutableStateMapOf<Workspace, List<String>>().apply {
            Workspace.entries.forEach { put(it, WindowStore.WINDOWS) }
        }

    /** The windows of the workspace on screen, bottom to top; the last one is drawn on top. */
    var windowOrder: List<String>
        get() = orders.getValue(workspace)
        set(value) {
            orders[workspace] = value
        }

    /** The windows of [workspace], bottom to top. */
    fun orderOf(workspace: Workspace): List<String> = orders.getValue(workspace)

    fun setOrder(
        workspace: Workspace,
        order: List<String>,
    ) {
        orders[workspace] = order
    }

    /** A window's current offset, computed from the rectangle it published. */
    fun offsetOfWindow(id: String): IntOffset? = windowRects[id]?.let { screen().offsetOf(it) }

    /** Puts a window at [moved]; used for the carried windows of a group drag. */
    fun placeWindow(
        id: String,
        moved: IntOffset,
    ) {
        placementOf(id).offset = moved
    }

    /**
     * Opens or closes a window in the workspace on screen. An opening window is raised to
     * the front, so it is not hidden behind another. Closing leaves the order alone.
     */
    fun setWindowOpen(
        id: String,
        open: Boolean,
        setOpen: (Boolean) -> Unit,
    ) {
        setOpen(open)
        if (open) windowOrder = windowOrder.withInFront(id)
    }

    /**
     * Brings a window to the front of the workspace on screen. Each workspace has its own
     * order, so a press in one does not restack another.
     */
    fun raiseWindow(id: String) {
        windowOrder = windowOrder.withInFront(id)
    }

    /** This order with [id] last, which is in front; the same list when it is there already or not in it. */
    private fun List<String>.withInFront(id: String): List<String> =
        if (lastOrNull() == id || id !in this) this else filterNot { it == id } + id

    /** The selected track row at the library's leaf; -1 for none. */
    var librarySelected by mutableIntStateOf(-1)

    /** The row under a finger, for the pressed highlight; -1 for none. */
    var libraryPressedRow by mutableIntStateOf(-1)

    // modals, rendered outside the skin canvases
    var activeMenu by mutableStateOf<AmpMenu?>(null)
    var namePrompt by mutableStateOf<NamePrompt?>(null)
    var playlistTabsOpen by mutableStateOf(false)
    var importOpened by mutableStateOf(false)

    /** Winamp's preset dialogs: a titled list to load from or delete from. */
    var presetPicker by mutableStateOf<PresetPicker?>(null)

    /** A question with a few answers; see [ChoiceSheet]. */
    var choiceSheet by mutableStateOf<ChoiceSheet?>(null)

    /** Winamp's Stop after current track; the backend acts on it. */
    var stopAfterCurrent by mutableStateOf(false)

    /** Winamp's Alt+3: the info box for one track. */
    var trackInfo by mutableStateOf<nl.mattix.alpaca.core.model.TrackInfo?>(null)

    /**
     * The last track that played in this session, for the main menu's View file info. It
     * is not stored across launches, and it is kept when the playlist is emptied.
     */
    var lastPlayed by mutableStateOf<nl.mattix.alpaca.core.model.Track?>(null)

    /** Winamp's Preferences > Bookmarks; null while it is not shown. */
    var bookmarkSheet by mutableStateOf<BookmarkSheet?>(null)

    private var promptShown by mutableStateOf<AmpPrompt?>(null)

    /**
     * A prompt for the listener; null while there is none. Setting it to null shows
     * [waitingNotice] instead, when one waits.
     */
    var prompt: AmpPrompt?
        get() = promptShown
        set(value) {
            promptShown = value ?: waitingNotice
            if (value == null) waitingNotice = null
        }

    /**
     * A notice waiting for [prompt] to be free, such as why a picked skin was not added. It
     * is set only while a prompt shows, and [prompt] going to null shows it.
     */
    var waitingNotice by mutableStateOf<AmpPrompt?>(null)

    /**
     * A picked modern skin offered to be added with modern skins turned on; null while there
     * is none. It shows while no [prompt] does, so a notice that comes meanwhile goes first.
     */
    var modernOffer by mutableStateOf<ModernSkinOffer?>(null)

    /** A request for music access, waiting for the screen to ask; see [LibraryPrompt]. */
    var libraryAsk by mutableStateOf<LibraryAsk?>(null)

    /** A folder to pick again, waiting for the screen to open the picker; see [FolderAccessOps]. */
    var folderAsk by mutableStateOf<FolderAsk?>(null)

    /**
     * Winamp's Always On Top, as the clutter bar draws it: its A is lit while the floating
     * window is switched on. Mirrored here because draw code reads this state only.
     */
    var alwaysOnTop by mutableStateOf(false)

    // interaction transients
    var pressedWidget by mutableStateOf<String?>(null)

    /**
     * The first tap of a double tap on a playlist row. It is kept here and not in the
     * widget, because the first tap also raises the window, which recomposes the widget.
     */
    var plTapRow by mutableIntStateOf(-1)
    var plTapAt by mutableLongStateOf(0L)
    var seekPreview by mutableStateOf<Float?>(null) // 0..1 while dragging posbar
    var timeRemaining by mutableStateOf(false) // time display shows remaining

    // animation drivers

    /**
     * A list that has been thrown, and how to carry it. There is one at a time, shared by
     * the playlist, the skin library and the media library; the thrown list supplies
     * [Flung.carry].
     */
    var flung by mutableStateOf<Flung?>(null)

    var marqueeStep by mutableIntStateOf(0)

    /**
     * How far a finger has pushed the title, in virtual pixels. The clock steps the title
     * in characters ([marqueeStep]) and the finger moves it in pixels; the drawing adds
     * the two.
     */
    var marqueePixels by mutableIntStateOf(0)

    /** Whether a finger is on the title, which stops the clock from stepping it. */
    var marqueeHeld by mutableStateOf(false)
    var blinkOn by mutableStateOf(true) // pause blink phase

    /**
     * Held by the surface that is stepping the clocks. The player can be on the phone's screen
     * and on a lent surface at once, and each would step this state; the second waits here
     * until the first stops.
     */
    val clocksTurn = Mutex()
    var visMode by mutableStateOf(VisMode.Analyzer)

    /**
     * What the marquee shows instead of the track while a slider is held, as in Winamp.
     * The EQ band wording is from Winamp 2.8 (`EQ: 6KHZ: +0.0 DB`); the volume, balance
     * and preamp wording follows webamp's marqueeUtils.
     */
    val marqueeOverride: String?
        get() =
            when (val widget = pressedWidget) {
                null -> null
                "main.volume" -> "VOLUME: $volume%"
                "main.balance" -> balanceText()
                "eq.preamp" -> "EQ: PREAMP: ${formatDb(preamp)} DB"
                else -> bandText(widget)
            }

    private fun balanceText(): String =
        when {
            balance == 0 -> "BALANCE: CENTER"
            balance < 0 -> "BALANCE: ${-balance}% LEFT"
            else -> "BALANCE: $balance% RIGHT"
        }

    private fun bandText(widget: String): String? {
        if (!widget.startsWith("eq.band")) return null
        val band = widget.removePrefix("eq.band").toIntOrNull() ?: return null
        val label = EQ_BAND_LABELS.getOrNull(band) ?: return null
        return "EQ: ${label}HZ: ${formatDb(eqBands[band])} DB"
    }

    companion object {
        const val EQ_BANDS = 10

        /** Band names as the skin prints them under the sliders. */
        val EQ_BAND_LABELS = listOf("60", "170", "310", "600", "1K", "3K", "6K", "12K", "14K", "16K")

        /** Signed, one decimal, like Winamp's readout, from the dB mapping the DSP uses. */
        fun formatDb(sliderValue: Int): String {
            val db = EqOps.eqDb(sliderValue)
            val sign = if (db < 0f) "-" else "+"
            val magnitude = kotlin.math.abs(db)
            val tenths = kotlin.math.round(magnitude * 10).toInt()
            return "$sign${tenths / 10}.${tenths % 10}"
        }
    }

    /** Null when the playlist has been emptied (REM > ALL). */
    val currentTrack: Track? get() = playlist.getOrNull(currentIndex)

    /**
     * The bitrate of the frame going through the decoder, when the backend reports it, so
     * the readout follows a VBR file. Null falls back to the track's own bitrate.
     */
    var streamBitrateKbps by mutableStateOf<Int?>(null)

    /** The rate of what the decoder is producing, when the backend reports it; see [BackendState.streamSampleRateKhz]. */
    var streamSampleRateKhz by mutableStateOf<Int?>(null)

    /** How many channels are playing, when the backend reports it; see [BackendState.streamChannels]. */
    var streamChannels by mutableStateOf<Int?>(null)

    /** A source is being connected to and is not yet playing; see [BackendState.connecting]. */
    var connecting by mutableStateOf(false)

    /**
     * Which sources this install can reach, for labeling the rows it cannot play; see
     * [rowLabel]. While it is null no row is labeled. [LibrarySources] owns the facts and
     * keeps this copy in step.
     */
    var reach: SourceReach? by mutableStateOf(null)

    /** The playing station's headers; null when no stream is playing. */
    var station by mutableStateOf<nl.mattix.alpaca.core.model.StationHeaders?>(null)

    /** What the kbps readout shows: the live bitrate, or the track's. */
    val bitrateKbps: Int? get() = streamBitrateKbps ?: currentTrack?.bitrateKbps

    /** What the kHz readout shows: the rate the player reports, or the track's. */
    val sampleRateKhz: Int? get() = streamSampleRateKhz ?: currentTrack?.sampleRateKhz

    /** The rate the player reports for [track], which it does only for the current track. */
    fun liveSampleRateKhz(track: Track): Int? = streamSampleRateKhz?.takeIf { track == currentTrack }

    /** Fraction 0..1 of the current track that has elapsed (or seek preview while dragging). */
    val positionFraction: Float
        get() {
            val track = currentTrack ?: return 0f
            // a station has no position, and a stored playlist can hold a length for one
            if (track.isStream) return 0f
            val duration = track.durationMs
            // no length: 0/0 is NaN, which survives coerceIn and makes the posbar's
            // roundToInt throw
            if (duration <= 0) return 0f
            return seekPreview ?: (currentTimeSec * 1000f / duration).coerceIn(0f, 1f)
        }
}

/**
 * The text of a playlist row.
 *
 * A row whose source is absent says so and names the source; that label comes first. A
 * station being connected to shows `[Connecting]` and its address, as Winamp does; this
 * applies only to the current row. Any other row writes its song in [WinampState.rowFormat].
 */
fun WinampState.rowLabel(
    track: nl.mattix.alpaca.core.model.Track,
    index: Int,
): String {
    val known = reach
    val source = SourceForRows.of(track)
    val absent = known?.absence(source)
    val song = rowFormat.write(track, track.uri?.let(rowInfo::get))
    return when {
        known != null && absent != null -> "[${absent.words}: ${known.named(source).label}] $song"
        connecting && index == currentIndex && track.isStream -> "[Connecting] ${track.uri.orEmpty()}"
        else -> song
    }
}
