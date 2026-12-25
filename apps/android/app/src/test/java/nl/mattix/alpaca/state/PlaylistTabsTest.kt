// SPDX-License-Identifier: GPL-3.0-or-later
package nl.mattix.alpaca.state

import kotlinx.coroutines.*
import nl.mattix.alpaca.backend.mock.MockBackend
import nl.mattix.alpaca.core.model.Track
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

class PlaylistTabsTest {
    @get:Rule val temp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val local = Track("local", "artist", "song", 30000, uri = "content://audio/1")
    private val stream = local.copy(id = "youtube:abcdefghijk", uri = "youtube:abcdefghijk")
    private val offline = local.copy(id = "offline:abcdefghijk", uri = "file:///music/abcdefghijk.webm")
    private fun tabs(tracks: List<Track>, at: Int = 0) =
        PlayerTabs(MockBackend(tracks, scope, startIndex = at), temp.root, scope, Dispatchers.Unconfined)
    @After fun close() { scope.cancel() }

    @Test fun splitsLegacyQueueAndPreservesDuplicateCursor() {
        val it = tabs(listOf(local, stream, local, stream), 3)
        assertEquals(PlayerTabs.STREAM, it.selected)
        assertEquals(listOf(stream, stream), it.state.value.queue)
        assertEquals(1, it.state.value.currentIndex)
        assertEquals(listOf(local, local), it.rows(PlayerTabs.LOCAL))
    }

    @Test fun switchingKeepsTheLocalPositionAndAppendingDoesNotSwitch() {
        val it = tabs(listOf(local))
        it.playAt(0)
        it.seekTo(1234)
        it.addStream(listOf(stream))
        assertEquals(local, it.state.value.currentTrack)
        it.addStream(listOf(stream), 0)
        assertEquals(listOf(stream), it.state.value.queue)
        it.downloaded(offline)
        it.downloaded(offline)
        assertEquals(listOf(offline), it.rows(PlayerTabs.DOWNLOADS))
        assertEquals(stream, it.state.value.currentTrack)
        it.select(PlayerTabs.LOCAL)
        assertEquals(local, it.state.value.currentTrack)
        assertEquals(1234L, it.state.value.positionMs)
    }

    @Test fun survivesRestartWithAnEmptyStreamingQueue() {
        val it = tabs(listOf(local))
        it.addStream(listOf(stream), 0)
        it.downloaded(offline)
        it.setQueue(emptyList())
        val next = tabs(emptyList())
        next.select(PlayerTabs.DOWNLOADS)
        assertEquals(offline.uri, next.state.value.currentTrack?.uri)
        next.prepareLocal(false)
        assertEquals(local.uri, next.state.value.currentTrack?.uri)
    }

    @Test fun editsNamedListWithoutOverwritingMixedImports() = runBlocking {
        val it = tabs(listOf(local))
        val lists = PlaylistLibrary(File(temp.root, "playlists"))
        assertTrue(it.create("Mix"))
        assertFalse(it.create("Mix"))
        assertFalse(it.create("../outside"))
        it.enqueue(listOf(local))
        it.select(PlayerTabs.LOCAL)
        assertEquals(local.uri, lists.load("Mix")?.single()?.uri)
        assertTrue(lists.save("Older", listOf(stream, local)))
        it.select(PlayerTabs.NAMED + "Older")
        assertEquals(listOf(local.uri), it.state.value.queue.map { row -> row.uri })
        it.select(PlayerTabs.LOCAL)
        assertEquals(listOf(stream.uri, local.uri), lists.load("Older")?.map { row -> row.uri })
    }

    @Test fun activeNamedEditsSurviveProcessRestart() = runBlocking {
        val it = tabs(listOf(local))
        assertTrue(it.create("Saved"))
        it.enqueue(listOf(offline))
        val next = tabs(listOf(offline))
        assertEquals(PlayerTabs.NAMED + "Saved", next.selected)
        next.setQueue(emptyList())
        next.select(PlayerTabs.LOCAL)
        assertEquals(local.uri, next.state.value.currentTrack?.uri)
        assertNull(PlaylistLibrary(File(temp.root, "playlists")).load("Saved"))
    }

    @Test fun sharedDownloadCanJoinAnyPlaylistWithoutChangingPlayback() = runBlocking {
        val it = tabs(listOf(local))
        val shared = offline.copy(uri = "content://provider/tree/Music/document/Song.webm")
        val lists = PlaylistLibrary(File(temp.root, "playlists"))
        it.downloaded(offline)
        it.downloaded(shared)
        assertEquals(listOf(shared), it.rows(PlayerTabs.DOWNLOADS))
        it.addStream(listOf(stream), 0)
        assertTrue(it.newOffline("Mix", local))
        assertTrue(it.addOffline(PlayerTabs.NAMED + "Mix", shared))
        assertTrue(it.addOffline(PlayerTabs.NAMED + "Mix", shared))
        assertTrue(it.addOffline(PlayerTabs.LOCAL, shared))
        assertFalse(it.addOffline(PlayerTabs.STREAM, shared))
        assertFalse(it.addOffline(PlayerTabs.NAMED + "Missing", shared))
        assertFalse(it.addOffline(PlayerTabs.LOCAL, stream))
        assertEquals(stream, it.state.value.currentTrack)
        assertEquals(listOf(local.uri, shared.uri), lists.load("Mix")?.map { row -> row.uri })
        it.select(PlayerTabs.LOCAL)
        assertEquals(listOf(local, shared), it.state.value.queue)
        it.select(PlayerTabs.NAMED + "Mix")
        assertEquals(shared.uri, it.state.value.queue.last().uri)
    }

    @Test fun folderNamesAreReadableAndBounded() {
        assertEquals("artist - song.webm", SharedMusic.filename(local, "webm"))
        val dirty = local.copy(artist = "../unsafe", title = "a:b?c/d")
        assertEquals("_unsafe - a_b_c_d.m4a", SharedMusic.filename(dirty, "m4a"))
        val long = SharedMusic.filename(local.copy(title = "音🎵".repeat(120)), "webm")
        assertTrue(long.toByteArray().size <= 215)
        assertFalse(long.contains('?'))
        assertTrue(FolderScan.isAudio(FolderScan.Doc("a", long, "application/octet-stream")))
    }

    @Test fun rejectsInvalidSources() {
        val it = tabs(listOf(local))
        it.addStream(listOf(stream.copy(uri = "youtube:../../track")), 0)
        it.addStream(listOf(local), 0)
        it.downloaded(stream)
        assertTrue(it.rows(PlayerTabs.STREAM).isEmpty())
        assertTrue(it.rows(PlayerTabs.DOWNLOADS).isEmpty())
    }

    @Test fun transferChecksSizeAndReportsProgress() {
        val bytes = ByteArray(150000) { it.toByte() }
        val output = ByteArrayOutputStream()
        val updates = mutableListOf<Int>()
        assertEquals(bytes.size.toLong(), copyAudio(bytes.inputStream(), output, bytes.size.toLong()) { updates.add(it) })
        assertArrayEquals(bytes, output.toByteArray())
        assertEquals(100, updates.last())
        assertTrue(updates.zipWithNext().all { it.first < it.second })
        for (size in listOf(0L, 120000L, 150001L, 513L * 1024 * 1024)) {
            assertThrows(IOException::class.java) { copyAudio(bytes.inputStream(), output, size) {} }
        }
        assertThrows(IOException::class.java) { copyAudio(byteArrayOf().inputStream(), output, -1L) {} }
    }
}
