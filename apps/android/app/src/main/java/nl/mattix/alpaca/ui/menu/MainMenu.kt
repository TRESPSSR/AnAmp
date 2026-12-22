// SPDX-License-Identifier: GPL-3.0-or-later

package nl.mattix.alpaca.ui.menu

import nl.mattix.alpaca.R
import nl.mattix.alpaca.state.OnlineMusic
import nl.mattix.alpaca.state.OnlineService
import nl.mattix.alpaca.state.AmpMenu
import nl.mattix.alpaca.state.AmpMenuItem
import nl.mattix.alpaca.state.MenuAnchor
import nl.mattix.alpaca.state.MusicSource
import nl.mattix.alpaca.state.SkinEntry
import nl.mattix.alpaca.state.SourceMark
import nl.mattix.alpaca.state.WinampViewModel
import nl.mattix.alpaca.state.WindowStore
import nl.mattix.alpaca.ui.prefs.SUPPORT_PAGE
import nl.mattix.alpaca.wal.WalFilled
import nl.mattix.alpaca.wal.WalSurface

/**
 * The titlebar options-button menu, the touch stand-in for Winamp's main menu (the top-left icon):
 * Play, file info, Bookmarks, the window toggles, then Options, Playback, Visualization and Skins,
 * and Exit. Media Library is Winamp 5's.
 */
@Suppress("LongParameterList") // one lambda per place the menu can send you
internal fun mainMenu(
    vm: WinampViewModel,
    onOpenFile: () -> Unit,
    onOpenFolder: () -> Unit,
    onPickSkin: () -> Unit,
    onExit: () -> Unit,
    onPreferences: () -> Unit = {},
    onMuseum: () -> Unit = {},
    /** Winamp's Ctrl+A, listed under Options as in Winamp. */
    onAlwaysOnTop: () -> Unit = {},
    /** Winamp's Ctrl+D, Double Size, listed under Options after Always On Top. */
    onDoubleSize: () -> Unit = {},
    /** Where the menu pops from: unless given, the options button in the titlebar, like Winamp's system-menu icon. */
    anchor: MenuAnchor = MenuAnchor(WindowStore.MAIN, OPTIONS_X, OPTIONS_Y, OPTIONS_W, OPTIONS_H),
    /**
     * A modern skin is worn. The player shows none of the classic windows and settings behind
     * Playlist Editor, Equalizer, Double Size and the in-player visualizer modes, so those entries
     * are grayed and unticked, and none of them changes unseen. The Milkdrop entries stay. A
     * classic skin is not a modern one whichever renderer draws it.
     */
    modernPlayer: Boolean = false,
    /** One part of the menu on its own, for a modern skin's menu bar entry; null for all of it. */
    section: MenuBarSection? = null,
    /**
     * The classic skin walkit draws, or null while the app draws the classic windows or a modern
     * skin is worn: Playlist Editor, Equalizer and Double Size then reach its own windows.
     */
    classicLook: WalSurface? = vm.skinOps.wal?.takeIf { it.classic },
    onImportMusic: () -> Unit = {},
): AmpMenu {
    val skins = skinItems(vm, onPickSkin, onMuseum)
    val bookmarks = bookmarksMenu(vm)
    val options = optionsItems(vm, onPreferences, skins, onAlwaysOnTop, onDoubleSize, modernPlayer, classicLook)
    val playback = playbackItems(vm)
    when (section) {
        MenuBarSection.OPTIONS -> return AmpMenu(vm.words.get(R.string.menu_options), options, anchor)
        MenuBarSection.PLAYBACK -> return AmpMenu(vm.words.get(R.string.menu_playback), playback, anchor)
        null -> Unit
    }
    return AmpMenu(
        vm.words.get(R.string.menu_winamp),
        listOfNotNull(
            AmpMenuItem.Submenu(
                vm.words.get(R.string.menu_play),
                listOf(
                    // pickers, which belong to whoever hosts the menu rather
                    // than to the app: both hosts can register one
                    AmpMenuItem.Action(vm.words.get(R.string.menu_play_file), onClick = onOpenFile),
                    AmpMenuItem.Action(vm.words.get(R.string.menu_play_directory), onClick = onOpenFolder),
                    AmpMenuItem.Divider,
                    // Winamp lists them here to play one straight off - the
                    // bookmarks only, not the two entries that manage them
                    AmpMenuItem.Submenu(vm.words.get(R.string.menu_bookmark), bookmarkList(vm)),
                ),
            ),
            // Winamp's Alt+3: the item playing, or the last one that did in
            // this session - dark until something has been heard
            // not marked: it is a dialog, and AmpModals draws it wherever it is
            // hosted - including over a home screen, which is where the widget's
            // menu hosts it
            AmpMenuItem.Action(vm.words.get(R.string.menu_view_file_info), enabled = vm.state.lastPlayed != null) {
                vm.trackInfoOps.show(vm.state.lastPlayed)
            },
            AmpMenuItem.Submenu(vm.words.get(R.string.menu_bookmarks), bookmarks),
            AmpMenuItem.Divider,
            // Winamp ticks its open windows here. There is no Main Window entry because the player
            // cannot be closed, and no Minibrowser because there is none
            classicWindowItem(vm, R.string.menu_playlist_editor, "pledit", modernPlayer, classicLook) {
                vm.state.setWindowOpen(WindowStore.PLAYLIST, !vm.state.plVisible) { vm.state.plVisible = it }
            },
            classicWindowItem(vm, R.string.menu_equalizer, "equalizer", modernPlayer, classicLook) {
                vm.state.setWindowOpen(WindowStore.EQ, !vm.state.eqVisible) { vm.state.eqVisible = it }
            },
            // a window, ticked while it is on screen like the others here
            libraryItem(vm.words.get(R.string.menu_media_library), open = vm.state.libraryOpen) {
                // open() raises on its own; this keeps both directions in one shape
                vm.state.setWindowOpen(WindowStore.LIBRARY, !vm.state.libraryOpen) { on ->
                    if (on) vm.libraryOps.open() else vm.state.libraryOpen = false
                }
            },
            AmpMenuItem.Divider,
            AmpMenuItem.Action(OnlineService.YANDEX.label, needsTheApp = true) {
                OnlineMusic.open(OnlineService.YANDEX)
            },
            AmpMenuItem.Action(OnlineService.YOUTUBE.label, needsTheApp = true) {
                OnlineMusic.open(OnlineService.YOUTUBE)
            },
            AmpMenuItem.Action(vm.words.get(R.string.anamp_import), needsTheApp = true, onClick = onImportMusic),
            AmpMenuItem.Action(vm.words.get(R.string.anamp_playlists), needsTheApp = true) { vm.state.playlistTabsOpen = true },
            AmpMenuItem.Submenu(vm.words.get(R.string.anamp_profiles), vm.anampProfiles.items(), needsTheApp = true),
            AmpMenuItem.Submenu(vm.words.get(R.string.menu_options), options),
            AmpMenuItem.Submenu(vm.words.get(R.string.menu_playback), playback),
            // every entry under it moves the player's own visualizer or opens the plug-in window,
            // so the whole branch is marked as needing the app
            AmpMenuItem.Submenu(
                vm.words.get(R.string.menu_visualization),
                visualizationItems(vm, modernPlayer),
                needsTheApp = true,
            ),
            AmpMenuItem.Submenu(vm.words.get(R.string.menu_skins), skins),
            AmpMenuItem.Divider,
            // Preferences, opened on the page with the tips; every host of the menu can open
            // Preferences
            AmpMenuItem.Action(vm.words.get(R.string.menu_support_alpaca)) {
                vm.state.arrivalPage = SUPPORT_PAGE
                onPreferences()
            },
            AmpMenuItem.Divider,
            AmpMenuItem.Action(vm.words.get(R.string.menu_exit), onClick = onExit),
        ),
        anchor,
    )
}

/**
 * The parts of the main menu a modern skin's menu bar opens on their own: Winamp's Options menu is
 * the Options list, and its Play menu, which starts and steps playback, the Playback list. The
 * bar's other entries (File, View, Help, a playlist's or library's own) have no part of their own
 * here and open the whole menu.
 */
enum class MenuBarSection {
    OPTIONS,
    PLAYBACK,
    ;

    companion object {
        /** The part for the menu a skin's menu bar names, such as `WA5:Options`; null for the whole menu. */
        fun of(menu: String?): MenuBarSection? =
            when (menu?.lowercase()) {
                "wa5:options" -> OPTIONS
                "wa5:play" -> PLAYBACK
                else -> null
            }
    }
}

/**
 * The entries of [visualizationMenu]. With a modern skin worn ([modernPlayer]) the in-player modes
 * are grayed, because the skin draws the player and a mode picked there would not show; the
 * Milkdrop entries stay.
 */
internal fun visualizationItems(
    vm: WinampViewModel,
    modernPlayer: Boolean,
): List<AmpMenuItem> {
    val items = visualizationMenu(vm).items
    if (!modernPlayer) return items
    val modes = vm.words.get(R.string.menu_visualization_options)
    return items.map { if (it is AmpMenuItem.Submenu && it.label == modes) it.copy(enabled = false) else it }
}

/**
 * Media Library: one entry, ticked while the library is open, [label] what it is called. Which
 * source the library shows is picked in the library, which lists them all.
 */
internal fun libraryItem(
    label: String,
    open: Boolean,
    onToggle: () -> Unit,
): AmpMenuItem = AmpMenuItem.Action(label, checked = open, needsTheApp = true, onClick = onToggle)

/** One entry per source, under one for every source together when [all] names it: the library's choice of source. */
@Suppress("LongParameterList") // the entries, what is ticked, and what each does
internal fun sourceItems(
    sources: List<MusicSource>,
    showing: MusicSource?,
    onSource: (MusicSource) -> Unit,
    named: (MusicSource) -> String,
    all: String?,
    showingAll: Boolean,
    onAll: () -> Unit,
    /** Each source's mark, beside its name, as its rows carry it. */
    markOf: (MusicSource) -> SourceMark? = { null },
): List<AmpMenuItem> {
    val each =
        sources.map { source ->
            AmpMenuItem.Action(named(source), checked = source == showing, needsTheApp = true, mark = markOf(source)) {
                onSource(source)
            }
        }
    if (all == null) return each
    return listOf(AmpMenuItem.Action(all, checked = showingAll, needsTheApp = true, onClick = onAll), AmpMenuItem.Divider) + each
}

/**
 * Winamp's Playback menu, on its own so the widget's menu shows the same one. Every verb acts on
 * the player, not on a window.
 */
internal fun playbackItems(vm: WinampViewModel) =
    listOf(
        AmpMenuItem.Action(vm.words.get(R.string.menu_previous), onClick = vm::previous),
        AmpMenuItem.Action(vm.words.get(R.string.menu_play), onClick = vm::play),
        AmpMenuItem.Action(vm.words.get(R.string.menu_pause), onClick = vm::pause),
        AmpMenuItem.Action(vm.words.get(R.string.menu_stop), onClick = vm::stop),
        AmpMenuItem.Action(vm.words.get(R.string.menu_next), onClick = vm::next),
        AmpMenuItem.Divider,
        // Winamp's two other ways to stop, in its own order
        AmpMenuItem.Action(vm.words.get(R.string.menu_stop_with_fadeout), onClick = vm::stopWithFadeout),
        AmpMenuItem.Action(vm.words.get(R.string.menu_stop_after_current), checked = vm.state.stopAfterCurrent) {
            vm.setStopAfterCurrent(!vm.state.stopAfterCurrent)
        },
        AmpMenuItem.Divider,
        AmpMenuItem.Action(vm.words.get(R.string.menu_back_5_seconds)) { vm.seekBySeconds(-STEP_S) },
        AmpMenuItem.Action(vm.words.get(R.string.menu_fwd_5_seconds)) { vm.seekBySeconds(STEP_S) },
        AmpMenuItem.Divider,
        // dialogs, both of them, so they draw wherever the menu is hosted
        AmpMenuItem.Action(vm.words.get(R.string.menu_jump_to_time), onClick = vm::promptJumpToTime),
        AmpMenuItem.Action(vm.words.get(R.string.menu_jump_to_file), onClick = vm::promptJumpToFile),
        AmpMenuItem.Divider,
        AmpMenuItem.Action(vm.words.get(R.string.menu_start_of_list)) { vm.playTrack(0) },
        AmpMenuItem.Action(
            vm.words.get(R.string.menu_ten_tracks_back),
        ) { vm.playTrack((vm.state.currentIndex - TEN_BACK).coerceAtLeast(0)) },
    )

/**
 * Winamp's Left and Right arrows, as a menu item. The backend seeks in fractions of a track, so
 * this needs the track's length; a stream with no known length does not seek.
 */
private fun WinampViewModel.seekBySeconds(by: Int) {
    val length =
        state.playlist
            .getOrNull(state.currentIndex)
            ?.durationMs
            ?.div(MILLIS) ?: return
    if (length <= 0) return
    seekTo(((state.currentTimeSec + by).coerceIn(0, length.toInt()).toFloat() / length))
}

private const val STEP_S = 5

/** Winamp's own jump backwards through the queue. */
private const val TEN_BACK = 10

private const val MILLIS = 1000

private const val OPTIONS_X = 6
private const val OPTIONS_Y = 3
private const val OPTIONS_W = 9
private const val OPTIONS_H = 9

/**
 * The Window menu's Playlist Editor or Equalizer, ticked while it shows. A classic skin walkit
 * draws opens and closes its own window of [container], as its main window's PL and EQ buttons do;
 * the classic windows the app draws switch through [toggle]. A modern skin shows neither, so the
 * entry is grayed and unticked.
 */
private fun classicWindowItem(
    vm: WinampViewModel,
    label: Int,
    container: String,
    modernPlayer: Boolean,
    look: WalSurface?,
    toggle: () -> Unit,
): AmpMenuItem {
    val open =
        when {
            look != null -> look.layout?.classicWindows?.containsKey(container) == true
            modernPlayer -> false
            container == "pledit" -> vm.state.plVisible
            else -> vm.state.eqVisible
        }
    return AmpMenuItem.Action(
        vm.words.get(label),
        enabled = !modernPlayer,
        checked = open,
        needsTheApp = true,
    ) {
        if (look != null) look.showClassicWindow(container, !open) else toggle()
    }
}

/**
 * Winamp's Options menu, as the clutter bar's O opens it: the same list the root menu shows under
 * Options.
 */
@Suppress("LongParameterList") // one lambda per thing only the screen can do
internal fun optionsMenu(
    vm: WinampViewModel,
    anchor: MenuAnchor? = null,
    onPreferences: () -> Unit = {},
    onPickSkin: () -> Unit = {},
    onMuseum: () -> Unit = {},
    /** Winamp's Ctrl+A; the same switch the clutter bar's A throws. */
    onAlwaysOnTop: () -> Unit = {},
    /** Winamp's Ctrl+D; the same switch the clutter bar's D throws. */
    onDoubleSize: () -> Unit = {},
    /** Grays Double Size while a modern skin is worn; see [mainMenu]. */
    modernPlayer: Boolean = false,
    /** See [mainMenu]. */
    classicLook: WalSurface? = vm.skinOps.wal?.takeIf { it.classic },
): AmpMenu =
    AmpMenu(
        vm.words.get(R.string.menu_options),
        optionsItems(
            vm,
            onPreferences,
            skinItems(vm, onPickSkin, onMuseum),
            onAlwaysOnTop,
            onDoubleSize,
            modernPlayer,
            classicLook,
        ),
        anchor,
    )

/**
 * Winamp's Skins submenu: the browser, the picker, "Color Themes" for the modern skin on screen,
 * and every skin in the library.
 *
 * "Color Themes" lists the skin's themes in the order the skin's theme list shows them, as the skin
 * names them, the one it wears ticked, each putting that theme on. It is left out with a classic
 * skin worn, with a modern one parked under a music source's skin, before the skin has loaded, and
 * for a skin with fewer than two themes. It is marked as needing the app: a theme shows only on the
 * player.
 */
internal fun skinItems(
    vm: WinampViewModel,
    onPickSkin: () -> Unit,
    onMuseum: () -> Unit,
): List<AmpMenuItem> =
    buildList {
        val ops = vm.skinOps
        val current = ops.currentId
        val starred = ops.isFavorite(current)
        val saved = vm.state.skinEntries.filter { ops.isFavorite(it.id) }
        add(
            AmpMenuItem.Action(vm.words.get(if (starred) R.string.anamp_unstar_skin else R.string.anamp_star_skin)) {
                ops.toggleFavorite(current)
            },
        )
        add(
            AmpMenuItem.Submenu(
                vm.words.get(R.string.anamp_favorite_skins),
                saved.map { entry -> AmpMenuItem.Action(entry.label(vm.words)) { ops.apply(entry.id) } },
                enabled = saved.isNotEmpty(),
            ),
        )
        add(AmpMenuItem.Action(vm.words.get(R.string.anamp_random_skin), enabled = vm.state.skinEntries.size > 1, onClick = ops::randomSkin))
        add(
            AmpMenuItem.Action(vm.words.get(R.string.menu_skin_browser), needsTheApp = true) {
                vm.state.skinManagerOpen = true
                vm.state.raiseWindow(WindowStore.SKINS)
            },
        )
        // Winamp's browser is a folder of skins; on a phone a skin arrives
        // through the picker, so this is what "put one in the folder" means
        // not marked either: the picker belongs to whoever hosts the menu, and
        // both hosts can open one
        add(AmpMenuItem.Action(vm.words.get(R.string.menu_load_skin), onClick = onPickSkin))
        vm.skinOps.wal?.takeIf { it.themes.size >= MIN_THEMES }?.let { look ->
            add(
                AmpMenuItem.Submenu(
                    vm.words.get(R.string.menu_color_themes),
                    look.themes.map { name ->
                        AmpMenuItem.Action(name.take(MAX_THEME_NAME), checked = name.equals(look.theme, ignoreCase = true)) {
                            look.pickTheme(name)
                        }
                    },
                    needsTheApp = true,
                ),
            )
        }
        add(AmpMenuItem.Divider)
        add(
            // Winamp's <Base Skin>, under the name of the skin the app ships with and falls back to
            AmpMenuItem.Action(SkinEntry.BASE_NAME, checked = vm.skinOps.currentId == SkinEntry.BASE_ID) {
                vm.skinOps.reset()
            },
        )
        // Winamp's own words, in Winamp's own place for them
        // not marked as needing the app: the museum is a screen of its own, so
        // like Preferences it is somewhere the widget's menu can send you and
        // come back from, rather than something only the player can do
        add(AmpMenuItem.Action(vm.words.get(R.string.menu_get_more_skins), onClick = onMuseum))
        // the library survives restarts, so past skins stay one tap away
        vm.state.skinEntries.filterNot { it.id == SkinEntry.BASE_ID }.forEach { entry ->
            add(
                AmpMenuItem.Action(entry.label(vm.words), checked = entry.id == vm.skinOps.currentId) {
                    vm.skinOps.apply(entry.id)
                },
            )
        }
    }

/** The fewest color themes a skin has for "Color Themes" to be offered: with one there is nothing to pick. */
private const val MIN_THEMES = 2

/** Characters shown of a color theme's name, as many as a skin's menus show of an entry's words. */
private const val MAX_THEME_NAME = 128

/** The Options list itself, shown under Options and behind the clutter bar's O. */
private fun optionsItems(
    vm: WinampViewModel,
    onPreferences: () -> Unit,
    skins: List<AmpMenuItem>,
    onAlwaysOnTop: () -> Unit,
    onDoubleSize: () -> Unit,
    /** Grays Double Size while a modern skin is worn; see [mainMenu]. */
    modernPlayer: Boolean,
    /** A classic skin walkit draws, whose Double Size fills the screen as its clutter bar's D does; see [mainMenu]. */
    classicLook: WalSurface?,
): List<AmpMenuItem> {
    val walkitClassic = classicLook != null
    return listOfNotNull(
        AmpMenuItem.Action(vm.words.get(R.string.menu_preferences), onClick = onPreferences),
        AmpMenuItem.Submenu(vm.words.get(R.string.menu_skins), skins),
        skinSettingsItem(vm),
        AmpMenuItem.Divider,
        AmpMenuItem.Action(vm.words.get(R.string.menu_time_elapsed), checked = !vm.state.timeRemaining) {
            vm.state.timeRemaining =
                false
        },
        AmpMenuItem.Action(vm.words.get(R.string.menu_time_remaining), checked = vm.state.timeRemaining) {
            vm.state.timeRemaining =
                true
        },
        AmpMenuItem.Divider,
        // Winamp's own group, minus EasyMove: every window here already moves with a finger
        AmpMenuItem.Action(
            vm.words.get(R.string.menu_always_on_top),
            checked = vm.state.alwaysOnTop,
            needsTheApp = true,
            onClick = onAlwaysOnTop,
        ),
        AmpMenuItem.Action(
            vm.words.get(R.string.menu_double_size),
            enabled = !modernPlayer,
            checked = walkitClassic && WalFilled.on,
            needsTheApp = true,
            onClick = onDoubleSize,
        ),
        AmpMenuItem.Divider,
        AmpMenuItem.Action(vm.words.get(R.string.menu_repeat), checked = vm.state.repeat) { vm.toggleRepeat() },
        AmpMenuItem.Action(vm.words.get(R.string.menu_shuffle), checked = vm.state.shuffle) { vm.toggleShuffle() },
    )
}
