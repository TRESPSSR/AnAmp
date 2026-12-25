// SPDX-License-Identifier: GPL-3.0-or-later
package nl.mattix.alpaca.state

import android.accounts.Account
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import nl.mattix.alpaca.core.model.Track
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class YouTubeLibraryTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val client = YouTubeLibrary(context)
    private val a = Account("example-a", MICROG_TYPE)
    private val b = Account("example-b", MICROG_TYPE)
    private val song = Track("youtube:abcDEFG1234", "Band", "Song", 123000, uri = "youtube:abcDEFG1234")
    private val link = "https://music.youtube.com/playlist?list=PLabcdefghijk"
    private val playlist = LibraryList(link, "Road", 5, "")

    @Test fun pickerOnlyOffersMicroGReAndRequestsNoToken() {
        val picker = microGPicker()
        assertArrayEquals(arrayOf(MICROG_TYPE), picker.getStringArrayExtra("allowableAccountTypes"))
        assertNull(picker.getStringExtra("authTokenType"))
        assertNull(picker.getBundleExtra("addAccountOptions"))
        assertEquals(a, microGChoice(a.name, a.type, true))
        assertNull(microGChoice(a.name, "com.google", true))
        assertNull(microGChoice(a.name, "com.mgoogle", true))
        assertNull(microGChoice(a.name, a.type, false))
        assertNull(microGChoice("", a.type, true))
        assertNull(microGChoice("user\nother", a.type, true))
    }

    @Test fun guestAndMicroGProfilesStaySeparateAcrossRestarts() {
        client.save(a, MusicLibrary().toggle(song))
        client.save(b, MusicLibrary().toggle(playlist))
        val reopened = YouTubeLibrary(context)
        assertEquals(listOf(song), reopened.load(a).likes)
        assertTrue(reopened.load(a).playlists.isEmpty())
        assertEquals(listOf(playlist), reopened.load(b).playlists)
        assertTrue(reopened.load(b).likes.isEmpty())
        assertEquals(MusicLibrary(), reopened.load(null))
        client.save(null, MusicLibrary().toggle(playlist).toggle(song))
        assertEquals(listOf(playlist), reopened.load(null).playlists)
        assertTrue(reopened.load(b).likes.isEmpty())
    }

    @Test fun unavailableProfileIsForgottenAndItsLibraryStaysOnDevice() {
        client.save(a, MusicLibrary().toggle(song))
        client.select(a)
        assertEquals(a, client.restore(listOf(b, a)))
        assertNull(client.restore(listOf(b)))
        assertNull(client.restore(listOf(a, b)))
        assertEquals(listOf(song), client.load(a).likes)
    }

    @Test fun migrateOnlyMicroGSelectionAndRemovePlaintextAccountName() {
        val old = File(context.noBackupFilesDir, "yt-library-account")
        old.writeText("com.google\nexample-a")
        assertNull(client.restore(listOf(a)))
        assertFalse(old.exists())
        old.writeText("$MICROG_TYPE\nexample-a")
        assertEquals(a, client.restore(listOf(a)))
        assertFalse(old.readText().contains(a.name))
        client.select(null)
        assertFalse(old.exists())
    }

    @Test fun saveAndRemoveFavoritesByStableSourceId() {
        val saved = MusicLibrary().toggle(song).toggle(playlist)
        assertTrue(song.uri in saved.likedUris)
        assertEquals(MusicLibrary(), saved.toggle(song.copy(title = "Changed")).toggle(playlist.copy(count = 8)))
        assertEquals(saved, saved.toggle(song.copy(uri = "file:///private")))
        assertEquals(saved, saved.toggle(playlist.copy(id = "https://invalid.example/")))
    }

    @Test fun playlistsStoreOnlyPublicCatalogIds() {
        assertEquals(link, playlistLink("https://www.youtube.com/playlist?list=PLabcdefghijk&si=discard"))
        assertEquals(link, playlistLink("https://music.youtube.com/browse/VLPLabcdefghijk"))
        val album = "https://music.youtube.com/browse/MPREb_abcd123"
        assertEquals(album, playlistLink("$album?si=discard"))
        assertNull(playlistLink("https://music.youtube.com.evil.example/playlist?list=PLabcdefghijk"))
        assertNull(playlistLink("https://music.youtube.com/watch?v=abcDEFG1234&list=RDAMVMabcDEFG1234"))
        assertNull(playlistLink("https://music.youtube.com/playlist?list=PLabc%2Fdefghijk"))
        assertNull(playlistLink("artist search"))
    }
}
