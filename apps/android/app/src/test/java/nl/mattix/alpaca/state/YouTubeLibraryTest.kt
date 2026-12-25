// SPDX-License-Identifier: GPL-3.0-or-later
package nl.mattix.alpaca.state

import java.io.IOException
import kotlinx.coroutines.runBlocking
import nl.mattix.alpaca.R
import nl.mattix.alpaca.ui.libraryMessage
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class YouTubeLibraryTest {
    @Test fun microGRegistrationFailureIsNotReportedAsOffline() {
        val failure = IOException("provider", IOException("UNREGISTERED_ON_API_CONSOLE"))
        val error = authorizationFailure(failure) as LibraryError
        assertEquals(R.string.account_registration, libraryMessage(error))
        assertNull(error.message)
        assertNull(error.cause)
        assertEquals(R.string.account_registration, libraryMessage(LibraryError(403, "accessNotConfigured")))
    }

    @Test fun filteredProviderErrorsDoNotClaimNetworkFailureOrSuccessfulSignIn() {
        assertEquals(R.string.account_provider_failed, libraryMessage(authorizationFailure(IOException()) as LibraryError))
        assertEquals(R.string.account_network, libraryMessage(authorizationFailure(java.net.UnknownHostException()) as LibraryError))
        assertEquals(R.string.account_denied, libraryMessage(LibraryError(403, "forbidden")))
        assertEquals(R.string.account_quota, libraryMessage(LibraryError(403, "quotaExceeded")))
        assertEquals(R.string.account_channel_required, libraryMessage(LibraryError(401, "youtubeSignupRequired")))
    }

    @Test fun cancellationSurvivesProviderMapping() {
        val canceled = android.accounts.OperationCanceledException()
        val stopped = kotlinx.coroutines.CancellationException()
        assertSame(canceled, authorizationFailure(canceled))
        assertSame(stopped, authorizationFailure(stopped))
    }

    @Test fun libraryLoadsChannelListsAndOnlyMusicLikes() = runBlocking {
        val requests = mutableListOf<String>()
        val library = LibraryApi("fixture") { request ->
            assertEquals("https", request.url.scheme)
            assertEquals("www.googleapis.com", request.url.host)
            assertEquals("Bearer fixture", request.header("Authorization"))
            assertFalse(request.url.toString().contains("fixture"))
            val path = request.url.pathSegments.last()
            requests += path
            when (path) {
                "channels" -> JSONObject("""{"items":[{"snippet":{"title":"My channel"}}]}""")
                "playlists" -> JSONObject("""{"items":[{"id":"PLabc123","snippet":{"title":"Road"},"contentDetails":{"itemCount":3}}]}""")
                "videos" -> {
                    assertEquals("like", request.url.queryParameter("myRating"))
                    JSONObject("""{"items":[
                        {"id":"abcDEFG1234","snippet":{"title":"Song","categoryId":"10","channelTitle":"Band - Topic"},"contentDetails":{"duration":"PT4M2S"}},
                        {"id":"xyz12345678","snippet":{"title":"News","categoryId":"25"}},
                        {"id":"bad","snippet":{"title":"Invalid","categoryId":"10"}}]}""")
                }
                else -> error("Unexpected request")
            }
        }.library()
        assertEquals(listOf("channels","playlists","videos"), requests)
        assertEquals("My channel", library.channel)
        assertEquals("Road", library.playlists.single().title)
        assertEquals(3, library.playlists.single().count)
        val song = library.likes.single()
        assertEquals("youtube:abcDEFG1234", song.uri)
        assertEquals(242000L, song.durationMs)
        assertEquals("Band", song.artist)
    }

    @Test fun playlistPreservesOrderDuplicatesAndStopsAtRepeatedPage() = runBlocking {
        var calls = 0
        val list = LibraryApi("fixture") { request ->
            assertEquals("PLabc123", request.url.queryParameter("playlistId"))
            calls++
            assertTrue(calls <= 2)
            val title = if (request.url.queryParameter("pageToken") == null) "First" else "Second"
            JSONObject("""{"nextPageToken":"two","items":[
                {"snippet":{"title":"$title","resourceId":{"videoId":"abcDEFG1234"}}},
                {"snippet":{"title":"Skip","resourceId":{"videoId":"abcDEFg1234"}},"status":{"privacyStatus":"private"}},
                {"snippet":{"title":"Deleted video","resourceId":{"videoId":"abcDEFg1234"}}}
            ]}""")
        }.tracks("PLabc123")
        assertEquals(listOf("First", "Second"), list.map { it.title })
        assertEquals(1, list.map { it.uri }.distinct().size)
    }

    @Test fun deniedLibraryNeverReturnsPartialAccountData() = runBlocking {
        val api = LibraryApi("fixture") { req ->
            if (req.url.pathSegments.last() == "playlists") throw LibraryError(403, "accessNotConfigured")
            JSONObject("""{"items":[]}""")
        }
        val error = runCatching { api.library() }.exceptionOrNull() as LibraryError
        assertEquals(403, error.status)
    }

    @Test fun externalPlaylistUrlIsRejectedBeforeNetwork() = runBlocking {
        var calls = 0
        val api = LibraryApi("fixture") { calls++; JSONObject() }
        assertTrue(runCatching { api.tracks("https://example.org/") }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(0, calls)
    }
}
