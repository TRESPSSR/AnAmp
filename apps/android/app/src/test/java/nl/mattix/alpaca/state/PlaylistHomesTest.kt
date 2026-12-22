// SPDX-License-Identifier: GPL-3.0-or-later

package nl.mattix.alpaca.state

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import nl.mattix.alpaca.backend.mock.MockBackend
import nl.mattix.alpaca.core.player.PlayerFacade
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File

/** Saving, opening and editing the same playlist library from the player and settings. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PlaylistHomesTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private lateinit var state: WinampState
    private lateinit var lists: PlaylistLibrary
    private lateinit var ops: PlaylistFileOps
    private lateinit var backend: MockBackend
    private val deleted = mutableListOf<String>()

    /** Rows with a uri: the codec stores only rows that have one. */
    private val queue =
        (1..4).map { n ->
            nl.mattix.alpaca.core.model
                .Track("t$n", "Artist $n", "Title $n", 200_000, uri = "content://media/audio/$n")
        }

    @Before
    fun setUp() {
        val dir = File(app.filesDir, "playlists").also { it.deleteRecursively() }
        lists = PlaylistLibrary(dir)
        state = WinampState()
        backend = MockBackend(queue, scope)
        ops =
            PlaylistFileOps(
                app,
                state,
                PlayerFacade(backend),
                PlaylistStore(app),
                scope,
                listsLibrary = lists,
                io = Dispatchers.Unconfined,
                onListDeleted = { deleted += it },
            )
        state.playlist = queue
    }

    private fun pick(label: String) {
        val sheet = requireNotNull(state.choiceSheet) { "a choice sheet is shown" }
        sheet.options.first { it.label == label }.onPick()
        state.choiceSheet = null
    }

    @Test
    fun `saving offers the library and a file, in that order`() {
        ops.saveList {}

        val sheet = requireNotNull(state.choiceSheet)
        assertEquals("Save playlist", sheet.title)
        assertEquals(listOf("Save in Alpaca", "Export as file…"), sheet.options.map { it.label })
    }

    @Test
    fun `opening the collection requires no intermediate picker`() = runBlocking {
        assertTrue(ops.savedPlaylists().isEmpty())
        assertNull(state.choiceSheet)
        assertNull(state.presetPicker)
    }

    @Test
    fun `saving in Alpaca asks for a name and keeps the list under it`() {
        ops.saveList {}
        pick("Save in Alpaca")

        val prompt = requireNotNull(state.namePrompt) { "a name prompt is shown" }
        prompt.onSubmit("Road trip")

        assertEquals(listOf("Road trip"), lists.list().map { it.name })
        assertEquals(queue.size, lists.load("Road trip")?.size)
    }

    @Test
    fun `exporting asks for a name and hands it to the document picker`() {
        var suggested: String? = null
        ops.saveList { name -> suggested = name }
        pick("Export as file…")

        requireNotNull(state.namePrompt).onSubmit("Road trip")

        assertEquals("Road trip.m3u", suggested)
    }

    @Test
    fun `an exported file holds the queue`() {
        val out = ByteArrayOutputStream()
        PlaylistStore(app).export(out, queue, currentIndex = 0)

        val written = out.toString()
        assertTrue("the export names the first track", written.contains(queue.first().title))
    }

    @Test
    fun `the collection lists the same playlists saved by the player`() = runBlocking {
        lists.save("Road trip", queue.take(3))
        assertEquals(listOf("Road trip"), ops.savedPlaylists().map { it.name })
    }

    @Test
    fun `deleting from the collection notifies the player once and leaves other lists`() = runBlocking {
        lists.save("Road trip", queue.take(3))
        lists.save("Gym", queue.take(1))
        assertTrue(ops.deleteSavedPlaylist("Gym"))
        assertTrue(!ops.deleteSavedPlaylist("Gym"))
        assertEquals(listOf("Road trip"), ops.savedPlaylists().map { it.name })
        assertEquals(listOf("Gym"), deleted)
    }

    @Test
    fun `opening a saved list replaces the queue`() {
        lists.save("Road trip", queue.take(3))
        ops.openSavedPlaylist("Road trip")
        assertEquals(3, backend.state.value.queue.size)
    }

    @Test
    fun `saving or renaming over another playlist leaves both intact`() = runBlocking {
        lists.save("Gym", queue.take(1))
        assertTrue(ops.saveNewPlaylist("Road trip"))
        assertTrue(!ops.saveNewPlaylist("Gym"))
        assertTrue(!ops.renameSavedPlaylist("Road trip", "Gym"))
        assertEquals(1, lists.load("Gym")?.size)
        assertEquals(queue.size, lists.load("Road trip")?.size)
    }

    @Test
    fun `a name typed empty still lands somewhere findable`() {
        ops.saveList {}
        pick("Save in Alpaca")

        requireNotNull(state.namePrompt).onSubmit("   ")

        assertNotNull(lists.list().firstOrNull())
    }
}
