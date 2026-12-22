// SPDX-License-Identifier: GPL-3.0-or-later

package nl.mattix.alpaca.ui.menu

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import nl.mattix.alpaca.skin.TestSkins
import nl.mattix.alpaca.state.AmpMenuItem
import nl.mattix.alpaca.state.MenuAnchor
import nl.mattix.alpaca.state.MusicSource
import nl.mattix.alpaca.state.SkinEntry
import nl.mattix.alpaca.state.SkinKind
import nl.mattix.alpaca.state.SkinLibrary
import nl.mattix.alpaca.state.SourceMark
import nl.mattix.alpaca.state.WinampViewModel
import nl.mattix.alpaca.ui.window.testViewModel
import nl.mattix.alpaca.wal.FakeWalSurface
import nl.mattix.alpaca.wal.WalFilled
import nl.mattix.alpaca.wal.WalFit
import nl.mattix.alpaca.wal.WalLayout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w900dp-h1600dp-mdpi")
class MainMenuTest {
    private companion object {
        const val SETTLE_MS = 5_000L
    }

    private val app = ApplicationProvider.getApplicationContext<Application>()

    /** A stored classic skin a music source asks for. */
    private val spot by lazy { SkinLibrary(app).save(TestSkins.classic(app, "Spot"), "Spot.wsz").id }

    /** The view models that wore a modern skin; let go after each test. */
    private val wearing = ArrayList<WinampViewModel>()

    @After
    fun letGoOfModernSkins() {
        wearing.forEach { letGoOfModernSkin(app, it) }
    }

    private fun wear(
        vararg themes: String,
        started: Boolean = true,
    ) = wearThemedModernSkin(app, *themes, started = started).also { wearing += it }

    /** The Skins submenu's entries, named as [shape] names them. */
    private fun skinsShape(vm: WinampViewModel) = shape(submenu(mainMenu(vm, {}, {}, {}, {}), "Skins"))

    private fun actions(items: List<AmpMenuItem>) = items.filterIsInstance<AmpMenuItem.Action>()

    private fun submenu(
        menu: nl.mattix.alpaca.state.AmpMenu,
        label: String,
    ) = menu.items
        .filterIsInstance<AmpMenuItem.Submenu>()
        .first { it.label == label }
        .items

    @Test
    fun `menu anchors at the titlebar options button`() {
        val menu = mainMenu(testViewModel(), {}, {}, {}, {})
        assertEquals("Winamp", menu.title)
        assertEquals(MenuAnchor("main", 6, 3, 9, 9), menu.anchor)
    }

    @Test
    fun `a menu opened at a press anchors there`() {
        val press = MenuAnchor("main", 120, 40, 1, 1)

        assertEquals(press, mainMenu(testViewModel(), {}, {}, {}, {}, anchor = press).anchor)
    }

    @Test
    fun `the root starts at Settings`() {
        assertEquals("Settings", shape(mainMenu(testViewModel(), {}, {}, {}, {}).items).first())
    }

    @Test
    fun `with a modern skin worn, exactly the classic windows, Double Size and the in-player modes are grayed`() {
        val vm = testViewModel()

        val classic = mainMenu(vm, {}, {}, {}, {})
        val modern = mainMenu(vm, {}, {}, {}, {}, modernPlayer = true)

        assertEquals("the same entries in the same places", shape(classic.items), shape(modern.items))
        assertEquals(
            setOf("Playlist Editor", "Equalizer", "Double Size", "Visualization › Visualization options"),
            grayed(modern.items) - grayed(classic.items),
        )
        assertTrue("every entry grayed in the classic menu stays grayed", grayed(modern.items).containsAll(grayed(classic.items)))
        assertEquals(
            "the Milkdrop entries stay",
            listOf("Start/Stop plug-in", "Configure plug-in", "Select plug-in"),
            submenu(modern, "Visualization").drop(2).filter { enabled(it) }.map { labelOf(it) },
        )
    }

    @Test
    fun `with a modern skin worn, the grayed windows show no tick`() {
        val vm = testViewModel()
        vm.state.plVisible = true
        vm.state.eqVisible = true
        val entries = listOf("Playlist Editor", "Equalizer")

        val classic = ticked(mainMenu(vm, {}, {}, {}, {}).items)
        val modern = ticked(mainMenu(vm, {}, {}, {}, {}, modernPlayer = true).items)

        assertTrue("the classic player ticks them: $classic", classic.containsAll(entries))
        assertEquals("only those lose their tick", classic - entries.toSet(), modern)
    }

    /** The entries that are ticked, named as [shape] names them. */
    private fun ticked(
        items: List<AmpMenuItem>,
        path: String = "",
    ): Set<String> =
        items
            .flatMap { item ->
                when (item) {
                    is AmpMenuItem.Action -> listOfNotNull((path + item.label).takeIf { item.checked })
                    is AmpMenuItem.Submenu -> ticked(item.items, "$path${item.label} › ")
                    AmpMenuItem.Divider -> emptyList()
                }
            }.toSet()

    /** Every entry's label, a divider as "-", with submenus walked as "Parent › Entry". */
    private fun shape(
        items: List<AmpMenuItem>,
        path: String = "",
    ): List<String> =
        items.flatMap { item ->
            when (item) {
                is AmpMenuItem.Action -> listOf(path + item.label)
                is AmpMenuItem.Submenu -> listOf(path + item.label) + shape(item.items, "$path${item.label} › ")
                AmpMenuItem.Divider -> listOf("$path-")
            }
        }

    /** The entries that are grayed, named as [shape] names them. */
    private fun grayed(
        items: List<AmpMenuItem>,
        path: String = "",
    ): Set<String> =
        items
            .flatMap { item ->
                when (item) {
                    is AmpMenuItem.Action -> {
                        listOfNotNull((path + item.label).takeUnless { item.enabled })
                    }

                    is AmpMenuItem.Submenu -> {
                        listOfNotNull((path + item.label).takeUnless { item.enabled }) +
                            grayed(item.items, "$path${item.label} › ")
                    }

                    AmpMenuItem.Divider -> {
                        emptyList()
                    }
                }
            }.toSet()

    private fun enabled(item: AmpMenuItem) =
        when (item) {
            is AmpMenuItem.Action -> item.enabled
            is AmpMenuItem.Submenu -> item.enabled
            AmpMenuItem.Divider -> false
        }

    @Test
    fun `settings and window switches are directly reachable above the player submenus`() {
        val menu = mainMenu(testViewModel(), {}, {}, {}, {})
        assertEquals(
            listOf("Settings", "Fullscreen", "Always On Top", "Double Size", "Playlist Editor",
                "Equalizer", "Media Library", "Visualizer window", "View file info", "Exit"),
            actions(menu.items).map { it.label },
        )
        assertEquals(
            listOf("Skins", "Visualization", "Play", "Bookmarks", "Playback"),
            menu.items.filterIsInstance<AmpMenuItem.Submenu>().map { it.label },
        )
    }

    @Test
    fun `fullscreen in the quick menu reflects the same switch as settings`() {
        val vm = testViewModel()
        fun fullscreen() = actions(mainMenu(vm, {}, {}, {}, {}).items).first { it.label == "Fullscreen" }
        val original = vm.playerFullscreen
        fullscreen().onClick()
        assertEquals(!original, vm.playerFullscreen)
        assertEquals(!original, fullscreen().checked)
        vm.playerFullscreen = original
    }

    /** The entry calls the callback it is given and keeps no state of its own. */
    @Test
    fun `always on top is listed under Options, unticked while off, and calls its callback`() {
        val vm = testViewModel()
        var asked = 0

        val options = actions(optionsMenu(vm, onAlwaysOnTop = { asked++ }).items)
        val entry = options.first { it.label == "Always On Top" }
        entry.onClick()

        assertEquals(false, entry.checked)
        assertEquals("the entry calls its callback once", 1, asked)
    }

    @Test
    fun `double size is listed right under always on top, as in Winamp`() {
        val labels = actions(optionsMenu(testViewModel(), onDoubleSize = {}).items).map { it.label }

        assertEquals(labels.indexOf("Always On Top") + 1, labels.indexOf("Double Size"))
    }

    @Test
    fun `double size calls its callback, and with no classic skin drawn it shows no tick`() {
        val vm = testViewModel()
        var asked = 0

        fun entry() = actions(optionsMenu(vm, onDoubleSize = { asked++ }).items).first { it.label == "Double Size" }

        assertEquals(false, entry().checked)
        assertEquals(true, entry().enabled)
        entry().onClick()
        assertEquals("the entry calls its callback once", 1, asked)
    }

    @Test
    fun `with a modern skin worn, Options grays Double Size and leaves it unticked, and the rest as it was`() {
        val vm = testViewModel()

        val classic = actions(optionsMenu(vm).items)
        val modern = actions(optionsMenu(vm, modernPlayer = true).items)

        val doubleSize = modern.first { it.label == "Double Size" }
        assertEquals(false, doubleSize.enabled)
        assertEquals(false, doubleSize.checked)
        assertEquals(
            "every other entry reads the same",
            classic.filter { it.label != "Double Size" }.map { Triple(it.label, it.enabled, it.checked) },
            modern.filter { it.label != "Double Size" }.map { Triple(it.label, it.enabled, it.checked) },
        )
    }

    /**
     * Winamp's View file info describes what has been heard this session, not
     * what is queued: disabled on a fresh launch, and still enabled after the
     * playlist has been emptied.
     */
    @Test
    fun `view file info is dark until something has played`() {
        val vm = testViewModel()

        val entry = actions(mainMenu(vm, {}, {}, {}, {}).items).first { it.label == "View file info" }

        assertEquals(false, entry.enabled)
    }

    @Test
    fun `it lights up on what is playing`() {
        val vm = testViewModel()
        vm.play()
        settle { vm.state.lastPlayed != null }

        val entry = actions(mainMenu(vm, {}, {}, {}, {}).items).first { it.label == "View file info" }
        entry.onClick()
        settle { vm.state.trackInfo != null }

        assertEquals(true, entry.enabled)
        assertEquals(vm.state.playlist[vm.state.currentIndex].title, vm.state.trackInfo?.heading)
    }

    @Test
    fun `it still describes the last item when the playlist has been emptied`() {
        val vm = testViewModel()
        vm.play()
        settle { vm.state.lastPlayed != null }
        val heard = vm.state.lastPlayed!!.title

        vm.playlistOps.removeAll()
        settle { vm.state.playlist.isEmpty() }

        val entry = actions(mainMenu(vm, {}, {}, {}, {}).items).first { it.label == "View file info" }
        entry.onClick()
        settle { vm.state.trackInfo != null }

        assertEquals(true, entry.enabled)
        assertEquals(heard, vm.state.trackInfo?.heading)
    }

    /** Drives the looper until [until] holds; the mirror runs on the main thread. */
    private fun settle(until: () -> Boolean) {
        val deadline = System.currentTimeMillis() + SETTLE_MS
        while (!until() && System.currentTimeMillis() < deadline) {
            org.robolectric.Shadows
                .shadowOf(android.os.Looper.getMainLooper())
                .idle()
        }
    }

    @Test
    fun `the Bookmarks submenu has edit and add entries`() {
        // Winamp's order: edit them, add what is playing, then the bookmarks.
        // Adding takes no dialog, so it has no ellipsis
        val vm = testViewModel()
        val menu = mainMenu(vm, {}, {}, {}, {})

        val entries = actions(submenu(menu, "Bookmarks")).map { it.label }

        assertEquals(listOf("Edit bookmarks...", "Add current as bookmark"), entries)
    }

    @Test
    fun `under Play the Bookmark submenu is empty while nothing is bookmarked`() {
        // Winamp lists the bookmarks there without the two entries that manage them
        val menu = mainMenu(testViewModel(), {}, {}, {}, {})

        val bookmark =
            menu.items
                .filterIsInstance<AmpMenuItem.Submenu>()
                .first { it.label == "Play" }
                .items
                .filterIsInstance<AmpMenuItem.Submenu>()
                .first { it.label == "Bookmark" }

        assertEquals(emptyList<String>(), bookmark.items.map { (it as AmpMenuItem.Action).label })
    }

    @Test
    fun `preferences, repeat and shuffle are under Options`() {
        val options = optionsMenu(testViewModel()).items

        assertTrue(
            actions(options).map { it.label }.containsAll(
                listOf("Preferences...", "Repeat", "Shuffle"),
            ),
        )
    }

    @Test
    fun `the library is listed after Equalizer and ticked while it is showing`() {
        val menu = mainMenu(testViewModel(), {}, {}, {}, {})
        val listed = menu.items.indexOfFirst { labelOf(it) == "Media Library" }
        val windows = menu.items.indexOfFirst { labelOf(it) == "Equalizer" }
        assertTrue("the library is listed after Equalizer", listed == windows + 1)

        assertEquals(false, (libraryItem(LIBRARY, open = false, onToggle = {}) as AmpMenuItem.Action).checked)
        assertEquals(true, (libraryItem(LIBRARY, open = true, onToggle = {}) as AmpMenuItem.Action).checked)
    }

    @Test
    fun `the library entry calls its toggle`() {
        var toggled = 0

        val entry = libraryItem(LIBRARY, open = true, onToggle = { toggled++ })

        (entry as AmpMenuItem.Action).onClick()
        assertEquals(1, toggled)
    }

    @Test
    fun `each source in the library's choice carries its mark, every source together none`() {
        val example = MusicSource("EXAMPLE", "Example")
        val marks = mapOf(MusicSource.LOCAL.id to SourceMark.PHONE, example.id to SourceMark.letter("Example"))

        val entries =
            sourceItems(
                listOf(MusicSource.LOCAL, example),
                showing = example,
                onSource = {},
                named = { it.label },
                all = "All Sources",
                showingAll = false,
                onAll = {},
                markOf = { marks[it.id] },
            )

        assertEquals(listOf(null, SourceMark.PHONE, SourceMark.letter("Example")), actions(entries).map { it.mark })
        assertEquals("the source on screen is ticked", listOf(false, false, true), actions(entries).map { it.checked })
    }

    /** What an entry is called, whichever kind of entry it is. */
    private fun labelOf(item: AmpMenuItem): String? =
        when (item) {
            is AmpMenuItem.Action -> item.label
            is AmpMenuItem.Submenu -> item.label
            else -> null
        }

    @Test
    fun `the skins submenu is Winamp's, with the museum where more skins were`() {
        val skins = submenu(mainMenu(testViewModel(), {}, {}, {}, {}), "Skins")

        assertEquals(
            listOf("Star current skin", "Random installed skin", "Skin Browser...", "Load skin...",
                SkinEntry.BASE_NAME, "<< Get more skins! >>"),
            actions(skins).map { it.label },
        )
    }

    @Test
    fun `a modern skin's row in the skins submenu says it is one`() {
        val vm = testViewModel()
        vm.state.skinEntries = listOf(SkinEntry.BASE, SkinEntry("bento", "Bento", 0, SkinKind.MODERN))

        val skins = actions(submenu(mainMenu(vm, {}, {}, {}, {}), "Skins")).map { it.label }

        assertTrue(skins.toString(), "Bento · Modern skin" in skins)
    }

    @Test
    fun `a worn modern skin's color themes follow Load skin in Skins, the worn one ticked, and a pick puts one on`() {
        val vm = wear("Two", "one", "Three")

        val skins = submenu(mainMenu(vm, {}, {}, {}, {}), "Skins")

        val load = skins.indexOfFirst { labelOf(it) == "Load skin..." }
        assertTrue(load >= 0)
        val themes = skins[load + 1] as AmpMenuItem.Submenu
        assertEquals("Color Themes", themes.label)
        assertEquals("after Load skin..., before the divider", AmpMenuItem.Divider, skins[load + 2])
        assertTrue("only the player shows a theme", themes.needsTheApp)
        assertEquals(
            "in the order the skin's theme list shows them",
            listOf("one", "Three", "Two"),
            actions(themes.items).map {
                it.label
            },
        )
        assertEquals(
            "the skin wears its first theme",
            listOf("Two"),
            actions(themes.items).filter { it.checked }.map { it.label },
        )

        actions(themes.items).first { it.label == "Three" }.onClick()

        awaitModern("the picked theme is worn") { vm.skinOps.wal?.theme == "Three" }
        val after = submenu(mainMenu(vm, {}, {}, {}, {}), "Skins")[load + 1] as AmpMenuItem.Submenu
        assertEquals(listOf("Three"), actions(after.items).filter { it.checked }.map { it.label })
    }

    @Test
    fun `a modern skin with one color theme or none offers no Color Themes`() {
        val none = wear()
        assertEquals("the skin has loaded", emptyList<String>(), none.skinOps.wal?.themes)
        assertFalse(skinsShape(none).toString(), "Color Themes" in skinsShape(none))
        letGoOfModernSkin(app, none)

        val one = wear("Only")
        assertEquals("the skin has loaded", listOf("Only"), one.skinOps.wal?.themes)
        assertFalse(skinsShape(one).toString(), "Color Themes" in skinsShape(one))
    }

    @Test
    fun `a modern skin that has not loaded offers no Color Themes`() {
        val vm = wear("One", "Two", started = false)

        assertTrue("its look is on screen", vm.skinOps.wal != null)
        assertFalse(skinsShape(vm).toString(), "Color Themes" in skinsShape(vm))
    }

    @Test
    fun `a modern skin parked under a music source's skin offers no Color Themes`() {
        val vm = wear("One", "Two")
        val look = vm.skinOps.wal!!
        assertTrue("on screen it offers them", "Color Themes" in skinsShape(vm))

        try {
            vm.skinOps.wear(spot)
            awaitModern("the source's skin parks the modern look") { vm.skinOps.wal == null }

            assertFalse(skinsShape(vm).toString(), "Color Themes" in skinsShape(vm))
        } finally {
            look.release(save = false)
        }
    }

    @Test
    fun `the skin being worn is the one with the tick`() {
        val menu = mainMenu(testViewModel(), {}, {}, {}, {})

        val base = actions(submenu(menu, "Skins")).first { it.label == SkinEntry.BASE_NAME }
        assertTrue("the worn skin is ticked", base.checked)
    }

    @Test
    fun `the windows tick themselves`() {
        val vm = testViewModel()
        vm.state.eqVisible = false

        val menu = mainMenu(vm, {}, {}, {}, {})

        assertEquals(false, actions(menu.items).first { it.label == "Equalizer" }.checked)
        assertEquals(true, actions(menu.items).first { it.label == "Playlist Editor" }.checked)
    }

    @Test
    fun `a classic skin walkit draws keeps its windows, Double Size and the modes, and the windows open in the skin`() {
        val vm = testViewModel()
        WalFilled.forget(app)
        val look =
            FakeWalSurface().apply {
                classic = true
                layout =
                    WalLayout(
                        fit = WalFit(1080, 1920, 2.75f, sideways = false),
                        scale = 3f,
                        left = 0f,
                        top = 0f,
                        stackW = 275,
                        stackH = 232,
                        windowOpen = false,
                        animating = false,
                        menuTarget = null,
                        classicWindows = mapOf("main" to "normal", "pledit" to "normal"),
                    )
            }
        // the app's own windows read the other way round, so the ticks can only come from the skin
        vm.state.plVisible = false
        vm.state.eqVisible = true

        val menu = mainMenu(vm, {}, {}, {}, {}, classicLook = look)

        assertEquals("nothing grayed that the classic player has", grayed(mainMenu(vm, {}, {}, {}, {}).items), grayed(menu.items))
        val playlist = actions(menu.items).first { it.label == "Playlist Editor" }
        val equalizer = actions(menu.items).first { it.label == "Equalizer" }
        assertEquals("the skin's playlist is open", true, playlist.checked)
        assertEquals("its equalizer is not", false, equalizer.checked)
        playlist.onClick()
        equalizer.onClick()
        assertEquals(listOf("pledit false", "equalizer true"), look.shownWindows)
        assertEquals("the app's windows stay as they were", false to true, vm.state.plVisible to vm.state.eqVisible)
        val doubleSize = actions(menu.items).first { it.label == "Double Size" }
        assertEquals("Double Size reads the skin's fill switch", false, doubleSize.checked)
        WalFilled.toggle(app)
        val filled =
            actions(mainMenu(vm, {}, {}, {}, {}, classicLook = look).items).first {
                it.label ==
                    "Double Size"
            }
        assertEquals(true, filled.checked)
        WalFilled.forget()
    }

    @Test
    fun `play file and exit fire their callbacks, load skin fires the picker`() {
        var opened = false
        var picked = false
        var exited = false
        val menu = mainMenu(testViewModel(), { opened = true }, {}, { picked = true }, { exited = true })

        actions(submenu(menu, "Play")).first { it.label == "Play file..." }.onClick()
        actions(menu.items).first { it.label == "Exit" }.onClick()
        val skins = menu.items.filterIsInstance<AmpMenuItem.Submenu>().first { it.label == "Skins" }
        actions(skins.items).first { it.label == "Load skin..." }.onClick()

        assertTrue(opened)
        assertTrue(exited)
        assertTrue(picked)
    }

    @Test
    fun `the base skin row clears the persisted skin`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val library = SkinLibrary(app)
        val saved = library.save(ByteArray(16) { 1 }, "Saved.wsz")
        library.currentId = saved.id

        val vm = testViewModel() // uses the same app-backed SkinLibrary by default
        val skins = mainMenu(vm, {}, {}, {}, {}).items.filterIsInstance<AmpMenuItem.Submenu>().first { it.label == "Skins" }
        actions(skins.items).first { it.label == SkinEntry.BASE_NAME }.onClick()

        val deadline = System.currentTimeMillis() + 5_000
        while (library.currentId != SkinEntry.BASE_ID && System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertEquals(SkinEntry.BASE_ID, library.currentId)
        // the file stays in the library: Base skin switches, it does not delete
        assertEquals(true, library.open(saved.id) != null)
    }

    @Test
    fun `preferences and the museum are places the menu sends you`() {
        var toPreferences = false
        var toMuseum = false
        val menu =
            mainMenu(
                testViewModel(),
                {},
                {},
                {},
                {},
                onPreferences = { toPreferences = true },
                onMuseum = { toMuseum = true },
            )

        actions(menu.items).first { it.label == "Settings" }.onClick()
        actions(submenu(menu, "Skins")).first { it.label == "<< Get more skins! >>" }.onClick()

        assertTrue("the first entry opens Preferences", toPreferences)
        assertTrue(toMuseum)
    }
}

/** What the library's entry is called; the menu reads it from its strings. */
private const val LIBRARY = "Media Library"
