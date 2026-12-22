// SPDX-License-Identifier: GPL-3.0-or-later
package nl.mattix.alpaca.state

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.flow.MutableStateFlow
import nl.mattix.alpaca.core.model.BackendNotice
import nl.mattix.alpaca.core.model.BackendState
import nl.mattix.alpaca.core.model.Capabilities
import nl.mattix.alpaca.core.model.Track
import nl.mattix.alpaca.core.model.Transport
import nl.mattix.alpaca.core.playback.PlaybackBackend
import nl.mattix.alpaca.core.playback.TransportRules
import kotlin.random.Random

/** One run in the mixed queue. Only the foreground window can supply a player. */
internal class OnlineBackend(val service: OnlineService) : PlaybackBackend {
    override val state = MutableStateFlow(BackendState())
    override val capabilities = Capabilities(canSeek = service == OnlineService.YOUTUBE, canEditQueue = true)
    private var now: BackendState
        get() = state.value
        set(value) { state.value = value }
    var generation by mutableStateOf(0L)
        private set
    var command: ((String) -> Unit)? = null
    var error by mutableStateOf(false)
        private set
    private var stopAfter = false

    override fun setQueue(tracks: List<Track>, startIndex: Int) {
        val next = TransportRules.setQueue(now, tracks, startIndex)
        if (next.transport == Transport.Stopped) detach()
        now = next.copy(connecting = next.transport != Transport.Stopped && next.connecting)
    }
    override fun enqueue(tracks: List<Track>) { now = TransportRules.enqueue(now, tracks) }
    override fun playAt(index: Int) {
        if (index !in now.queue.indices) return
        begin(TransportRules.playAt(now, index))
    }
    private fun begin(target: BackendState) {
        detach()
        if (!service.address.matches(target.currentTrack?.uri.orEmpty())) {
            now = TransportRules.stop(target).copy(connecting = false).raising(BackendNotice.SourceCannotPlay)
            return
        }
        error = false
        now = target.copy(transport = Transport.Paused, connecting = service == OnlineService.YOUTUBE, notice = null)
        OnlineMusic.active = this
        OnlineMusic.open(service)
    }
    override fun play() {
        if (now.currentTrack == null) return
        if (command == null || error) begin(TransportRules.play(now))
        else command?.invoke("play()")
    }
    override fun pause() {
        if (OnlineMusic.active === this && service == OnlineService.YANDEX) hide()
        else if (now.transport == Transport.Paused && !now.connecting) play() else hide()
    }
    fun hide() {
        detach()
        if (now.transport != Transport.Stopped) now = now.copy(transport = Transport.Paused, connecting = false)
    }
    private fun detach() {
        generation++
        command?.invoke("pause()")
        command = null
        if (OnlineMusic.active === this) OnlineMusic.active = null
    }
    override fun stop() {
        detach()
        now = TransportRules.stop(now).copy(connecting = false)
    }
    override fun previous() = playAt(TransportRules.previous(now).currentIndex)
    override fun next() = playAt(TransportRules.next(now, Random::nextInt).currentIndex)
    override fun seekTo(positionMs: Long) {
        if (!capabilities.canSeek) return
        val ms = positionMs.coerceIn(0, now.currentTrack?.durationMs?.takeIf { it > 0 } ?: Long.MAX_VALUE)
        now = now.copy(positionMs = ms)
        command?.invoke("seek(${ms / 1000.0})")
    }
    override fun setVolume(fraction: Float) {
        now = now.copy(volumeFraction = fraction.coerceIn(0f, 1f))
        command?.invoke("volume(${now.volumeFraction})")
    }
    override fun setShuffle(enabled: Boolean) { now = now.copy(shuffle = enabled) }
    override fun setRepeat(enabled: Boolean) { now = now.copy(repeat = enabled) }
    override fun setStopAfterCurrent(on: Boolean) { stopAfter = on }
    override fun release() = stop()

    // A previous page can deliver a final callback after skip, rotation or dismissal.
    fun report(token: Long, status: Int, position: Long) {
        if (token != generation || OnlineMusic.active !== this) return
        when (status) {
            0 -> {
                if (now.transport != Transport.Playing) return
                val next = TransportRules.trackEnded(now, Random::nextInt, stopAfter)
                stopAfter = false
                if (next.transport == Transport.Stopped) stop() else begin(next)
            }
            1, 2 -> {
                error = false
                now = now.copy(
                    positionMs = position.coerceAtLeast(0),
                    transport = if (status == 1) Transport.Playing else Transport.Paused,
                    connecting = false,
                )
            }
            -2 -> {
                error = true
                now = now.copy(transport = Transport.Paused, connecting = false)
            }
            -1 -> now = now.copy(connecting = false)
        }
    }
}
