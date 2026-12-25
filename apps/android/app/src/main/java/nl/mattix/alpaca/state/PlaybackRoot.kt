// SPDX-License-Identifier: GPL-3.0-or-later

package nl.mattix.alpaca.state

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nl.mattix.alpaca.backend.media3.Media3PlaybackHost
import nl.mattix.alpaca.core.model.Transport
import nl.mattix.alpaca.core.playback.PlaybackBackend
import nl.mattix.alpaca.core.player.MixedQueueBackend
import nl.mattix.alpaca.core.player.PlayerFacade
import nl.mattix.alpaca.widget.WidgetOps

/**
 * Builds this process's player for whoever asks first: a window's view model or the home
 * screen widget. It is the composition root, the one place that names a backend.
 *
 * [Media3PlaybackHost] keeps the phone's player and the session. The player is always a
 * [MixedQueueBackend] over every source the phone has; [SourceLanes] follows which sources
 * those are.
 */
object PlaybackRoot {
    /**
     * The player, built if this process has none.
     *
     * The stored playlist is handed over at construction, because the host builds once
     * per process and a later setQueue would replace a queue that is already playing after
     * an activity restart.
     *
     * It is always the composite, even with no source but the phone, so a pack installed
     * later finds one: the view model, the widget's mirror and the media session each hold
     * the player they were given, and it cannot be swapped under them. A playlist of only
     * the phone's rows is one run handed to ExoPlayer whole, which keeps its own advance,
     * gapless playback, shuffle and repeat.
     *
     * The media session drives the composite, through [Media3PlaybackHost.host]. What is
     * returned is the composite as the host hands it back, which puts the session service in
     * the foreground before the music starts.
     *
     * Called again once built, it returns the same player and starts the widget's mirror
     * again, which [stopMirroring] may have stopped.
     */
    fun backend(context: Context): PlaybackBackend {
        built?.let {
            mirror?.start()
            return it
        }
        val app = context.applicationContext
        val restored = PlaylistStore(app).initial(DefaultTracks.tracks)
        // the notification uses the app's own icon; set here because the drawable is the app's
        Media3PlaybackHost.notificationIcon = nl.mattix.alpaca.R.drawable.ic_launcher_monochrome
        // what the player opens a row's file under is worked out here, where grants and the
        // library are known; see ReadableUri
        val readable = ReadableUri(app)
        Media3PlaybackHost.readableUri = { uri -> android.net.Uri.parse(readable.of(uri.toString())) }
        val player = mixed(app, restored)
        // the host owns the media session, and with it the notification, the lock screen,
        // the headset button and the foreground service. It is given the composite, so the
        // session covers every source's rows and not only the phone's. What it hands back
        // is the player the windows and the widget drive
        val driven = PlayerTabs(Media3PlaybackHost.host(app, player), app.filesDir, scope)
        built = driven
        resume(app, driven)
        startMirroring(app, driven)
        startCounting(app, driven)
        persistHeadless(app, facadeOver(driven), scope) { persistenceAttached }
        return driven
    }

    /**
     * Keeps the listener's play log ([PlayLog]) from the player itself, so a song played with
     * no window open counts too. Built once, with the player.
     */
    private fun startCounting(
        app: Context,
        backend: PlaybackBackend,
    ) {
        val log = playLog(app)
        val counter =
            PlayCounter { track ->
                scope.launch(Dispatchers.IO) { runCatching { log.played(track, System.currentTimeMillis()) } }
            }
        scope.launch {
            facadeOver(backend).state.collect { now ->
                counter.observe(now.currentTrack, now.positionMs, now.transport == Transport.Playing)
            }
        }
    }

    /** The listener's play log, one for the whole process. */
    fun playLog(context: Context): PlayLog = synchronized(this) { log ?: PlayLog(context.applicationContext).also { log = it } }

    @Volatile
    private var log: PlayLog? = null

    /**
     * Restores shuffle and repeat. Done here, where the player is built, because a press
     * on the home screen widget builds a player with no window.
     */
    private fun resume(
        app: Context,
        player: PlaybackBackend,
    ) {
        val left = TransportStore(app).load()
        val facade = PlayerFacade(player)
        facade.setShuffle(left.shuffle)
        facade.setRepeat(left.repeat)
    }

    /**
     * The one playlist over every source this phone has.
     *
     * The phone's lane is first, so it is built at once and the rack and the audio tap
     * are read from it; see [SourceLanes.phone]. Every other source's lane is added when
     * the source is found and removed when it goes, and its player is built the first
     * time one of its rows is reached. While nobody is signed in there is no player and
     * its rows are skipped.
     */
    private fun mixed(
        app: Context,
        restored: PlaylistCodec.Saved,
    ): MixedQueueBackend {
        val phone = SourceLanes.phone { Media3PlaybackHost.backend(app, emptyList()) }
        val player = MixedQueueBackend(listOf(phone), restored.tracks, restored.currentIndex, scope)
        lanes =
            SourceLanes(
                player,
            ) { extra -> extra.backend(app, scope) }.also { it.follow(scope) { BuiltinSourceRegistry.allExtras() } }
        return player
    }

    /**
     * A source's account is signing out: its player is released. Its rows stay in the
     * playlist and are skipped until somebody signs in again.
     */
    fun signedOut(source: MusicSource) {
        lanes?.signedOut(source)
    }

    /**
     * Starts the home screen widget's mirror of the player. It is owned here and not by
     * the view model, so it follows the player when no window exists. A mock backend
     * injected into the view model does not come through here.
     *
     * Built once, with the player; after a stop it is started again by [backend] and
     * [facade].
     */
    private fun startMirroring(
        app: Context,
        backend: PlaybackBackend,
    ) {
        mirror = WidgetOps(app, facadeOver(backend), scope).also { it.start() }
    }

    /**
     * Gives the widget's mirror the window state it draws from (which way the clock
     * counts). It is pushed because the mirror is built before any window exists.
     */
    fun follow(state: nl.mattix.alpaca.state.WinampState) {
        mirror?.follow(state)
    }

    /**
     * Stops the widget's mirror when the player is being put away. The handle is kept,
     * and the next call to [backend] or [facade] starts it again.
     */
    fun stopMirroring() {
        mirror?.stop()
    }

    /**
     * A facade over the same player, for callers with no view model (the widget). It goes
     * through [backend] every time, which also restarts the mirror.
     */
    fun facade(context: Context): PlayerFacade = facadeOver(backend(context))

    private fun facadeOver(backend: PlaybackBackend): PlayerFacade =
        synchronized(this) { made ?: PlayerFacade(backend).also { made = it } }

    @Volatile
    private var made: PlayerFacade? = null

    /** The player this process built; one per process. */
    @Volatile
    private var built: PlaybackBackend? = null

    /** The extra sources' lanes in [built], kept so a sign-out can release that source's player. */
    private var lanes: SourceLanes? = null

    private var mirror: WidgetOps? = null

    /** Set once [WinampViewModel]'s [PersistenceOps] is collecting the shared backend. */
    @Volatile
    internal var persistenceAttached: Boolean = false

    /** Outlives every window, because the player does. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
}

/**
 * Persists the current queue and track index when playback runs headless (started from
 * the widget, media notification, headset or Android Auto without opening an activity).
 * Once [WinampViewModel] attaches [PersistenceOps], that writer takes over.
 */
private fun persistHeadless(
    app: Context,
    facade: PlayerFacade,
    scope: CoroutineScope,
    viewModelAttached: () -> Boolean,
) {
    val store = PlaylistStore(app)
    scope.launch {
        facade.state
            .map { it.queue to it.currentIndex }
            .distinctUntilChanged()
            .drop(1)
            .collect { (queue, index) ->
                if (!viewModelAttached() && facade.capabilities.canEditQueue) {
                    withContext(Dispatchers.IO) { store.save(queue, index) }
                }
            }
    }
}
