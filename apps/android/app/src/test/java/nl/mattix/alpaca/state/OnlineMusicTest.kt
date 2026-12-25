// SPDX-License-Identifier: GPL-3.0-or-later
package nl.mattix.alpaca.state

import nl.mattix.alpaca.core.model.Track
import nl.mattix.alpaca.core.model.Transport
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class OnlineMusicTest {
    private val first = Track("a", "Creed", "One Last Breath", 239000, uri = "youtube:qcX9HNIHwkg")
    private val second = first.copy(id = "b", uri = "youtube:abcdefghijk")
    private val third = first.copy(id = "c", uri = "yandex:26053833:3091480")
    private val player = OnlineBackend(OnlineService.YANDEX)
    private val yandexNext = third.copy(id = "d", uri = "yandex:123:456")

    @After fun close() { OnlineMusic.dismiss() }

    @Test fun playlistRoundTripKeepsSource() {
        val rows = listOf(first, third)
        val saved = PlaylistCodec.decode(PlaylistCodec.encode(PlaylistCodec.Saved(rows, 1)))
        assertEquals(rows.map { it.uri }, saved.tracks.map { it.uri })
        assertEquals(listOf("YOUTUBE", "YANDEX"), saved.tracks.map { SourceForRows.of(it).id })
        assertEquals(1, saved.currentIndex)
    }

    @Test fun onlyAcceptPublicServiceLinks() {
        assertTrue(OnlineService.YANDEX.acceptsLink("https://music.yandex.kz/album/123"))
        assertTrue(OnlineService.YOUTUBE.acceptsLink("https://music.youtube.com/playlist?list=123"))
        assertFalse(OnlineService.YOUTUBE.acceptsLink("https://music.youtube.com.evil.example/"))
        assertFalse(OnlineService.YANDEX.acceptsLink("https://user@music.yandex.ru/album/1"))
        assertFalse(OnlineService.YANDEX.acceptsLink("http://music.yandex.ru/album/1"))
        assertFalse(OnlineService.YOUTUBE.address.matches("youtube:abc'badcode"))
        assertFalse(OnlineService.YANDEX.address.matches("yandex:15:3#id"))
    }

    @Test fun staleEventsDoNotAdvanceQueue() {
        player.setQueue(listOf(third, yandexNext), 0)
        player.playAt(0)
        val old = player.generation
        player.report(old, 1, 2000)
        player.next()
        player.report(old, 0, 0)
        player.report(old, 1, 90000)
        assertEquals(yandexNext, player.state.value.currentTrack)
        assertEquals(0L, player.state.value.positionMs)
        assertEquals(Transport.Paused, player.state.value.transport)
    }

    @Test fun endAdvancesAndDismissPauses() {
        player.setQueue(listOf(third), 0)
        player.play()
        player.enqueue(listOf(yandexNext))
        player.report(player.generation, 1, 230000)
        player.report(player.generation, 0, 0)
        assertEquals(yandexNext, player.state.value.currentTrack)
        player.report(player.generation, 1, 3200)
        OnlineMusic.dismiss()
        assertEquals(3200L, player.state.value.positionMs)
        assertEquals(Transport.Paused, player.state.value.transport)
        assertNull(OnlineMusic.active)
        player.play()
        assertSame(player, OnlineMusic.active)
        player.report(player.generation, 1, 9000)
        player.report(player.generation, 0, 0)
        assertEquals(Transport.Stopped, player.state.value.transport)
    }

    @Test fun youtubeAudioKeepsOnlyShortLivedPublicStreamAddresses() {
        var time = 0L
        var calls = 0
        val audio = YouTubeAudio({ id ->
            calls++
            "https://audio.googlevideo.com/videoplayback?id=$id"
        }, { time })
        assertNull(audio.resolve("youtube:invalid"))
        assertNull(audio.resolve(third.uri!!))
        assertEquals(0, calls)
        val stream = audio.resolve(first.uri!!)
        assertEquals("https://audio.googlevideo.com/videoplayback?id=qcX9HNIHwkg", stream?.url)
        OnlineMusic.open(OnlineService.YOUTUBE)
        OnlineMusic.dismiss()
        assertEquals(stream, audio.resolve(first.uri!!))
        assertEquals(1, calls)
        time = java.util.concurrent.TimeUnit.MINUTES.toNanos(6)
        audio.resolve(first.uri!!)
        assertEquals(2, calls)
    }

    @Test fun youtubeRejectsForeignSourcesAndInvalidMediaHosts() {
        for (url in listOf("https://foo.googlevideo.com.evil.example/play", "http://foo.googlevideo.com/play",
            "https://user@foo.googlevideo.com/play", "file:///tmp/music", "https://127.0.0.1/")) {
            assertNull(YouTubeAudio({ url }).resolve(second.uri!!))
        }
    }

    @Test fun invalidEntryDoesNotOpenBrowser() {
        player.setQueue(listOf(first), 0)
        player.play()
        assertNull(OnlineMusic.active)
        assertNotNull(player.state.value.notice)
    }
}
