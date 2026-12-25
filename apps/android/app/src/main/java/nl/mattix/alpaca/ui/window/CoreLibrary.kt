// SPDX-License-Identifier: GPL-3.0-or-later

package nl.mattix.alpaca.ui.window

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import nl.mattix.alpaca.core.model.Transport
import nl.mattix.alpaca.core.shared.ScreenTrack
import nl.mattix.alpaca.mobile.AlpacaLibraryScreen
import nl.mattix.alpaca.mobile.LocalAlpacaPalette
import nl.mattix.alpaca.ui.AnAmpTheme
import nl.mattix.alpaca.mobile.AlpacaLocale
import nl.mattix.alpaca.mobile.LocalAlpacaStrings
import nl.mattix.alpaca.mobile.MobileAction
import nl.mattix.alpaca.mobile.MobileEffect
import nl.mattix.alpaca.mobile.alpacaStringsFor
import nl.mattix.alpaca.mobile.systemLocaleTag
import nl.mattix.alpaca.state.BuiltinSourceRegistry
import nl.mattix.alpaca.state.Libraries
import nl.mattix.alpaca.state.LibraryAccess
import nl.mattix.alpaca.state.WinampViewModel
import nl.mattix.alpaca.ui.LibraryAccessHandle

/**
 * Thin Android shell mounting the shared 120 Hz Compose Multiplatform [AlpacaLibraryScreen]
 * backed by `core/mobile` (`AlpacaMobileSession` via UniFFI).
 */
@Composable
fun CoreLibrary(
    vm: WinampViewModel,
    access: LibraryAccessHandle,
    modifier: Modifier = Modifier,
) {
    val app = LocalContext.current.applicationContext
    val phone = remember { Libraries.phone(app) }

    LaunchedEffect(Unit) { if (access.status != LibraryAccess.GRANTED) access.ask {} }
    LaunchedEffect(access.status) {
        if (access.status == LibraryAccess.GRANTED) {
            try {
                phone.refresh()
            } catch (_: SecurityException) {
                // taken away while it was read: the library shows what the index had
            }
        }
    }

    val bridge =
        remember {
            AndroidMobileBridge.open(
                dataDir = app.filesDir,
                musicDb = Libraries.musicFile(app),
            )
        }
    DisposableEffect(bridge) { onDispose { bridge.close() } }
    val coverLoader = remember(bridge) { androidCoverLoader(app, bridge) }

    var revision by remember { mutableIntStateOf(0) }
    LaunchedEffect(phone) {
        phone.revision.collect { revision++ }
    }

    val addedSources = BuiltinSourceRegistry.added
    val sourceKey = addedSources.map { Triple(it.descriptor.id, it.account, it.looksSignedIn(app)) }
    LaunchedEffect(sourceKey) {
        val wantedIds = addedSources.map { it.descriptor.id }.toSet()
        runCatching {
            val currentIds =
                bridge
                    .sourcesVm()
                    .added
                    .map { it.id }
                    .toSet()
            for (id in wantedIds - currentIds) {
                bridge.dispatch(MobileAction.AddSource(id))
            }
            for (id in currentIds - wantedIds) {
                bridge.dispatch(MobileAction.RemoveSource(id))
            }
            bridge.dispatch(MobileAction.PollShelves)
        }
        if (addedSources.isNotEmpty()) {
            phone.markDirty()
            runCatching { phone.refresh() }
            revision++
        }
    }

    var backTrigger by remember { mutableIntStateOf(0) }
    BackHandler(enabled = !vm.state.skinManagerOpen) { backTrigger++ }

    val density = LocalDensity.current
    val topPadding = with(density) { WindowInsets.safeDrawing.getTop(density).toDp() }
    val imeBottom = WindowInsets.ime.getBottom(density)
    val navBottom = WindowInsets.navigationBars.getBottom(density)
    val bottomPadding = with(density) { (if (imeBottom > 0) imeBottom else navBottom).toDp() }

    val strings = remember(systemLocaleTag()) { alpacaStringsFor(AlpacaLocale.fromTag(systemLocaleTag())) }
    AnAmpTheme {
        CompositionLocalProvider(LocalAlpacaStrings provides strings) {
            AlpacaLibraryScreen(
                bridge = bridge,
                coverLoader = coverLoader,
                darkTheme = isSystemInDarkTheme(),
                palette = LocalAlpacaPalette.current,
                revision = revision,
                playingLocation = vm.state.currentTrack?.uri,
                playingActive = vm.state.transport == Transport.Playing,
                topPadding = topPadding,
                bottomPadding = bottomPadding,
                backTrigger = backTrigger,
                onEffect = { effect ->
                    when (effect) {
                        is MobileEffect.PlayTracks -> {
                            val tracks =
                                effect.tracks.map {
                                    ScreenTrack(
                                        location = it.location,
                                        title = it.title,
                                        artist = it.artist,
                                        lengthMs = it.lengthMs,
                                    )
                                }
                            vm.coreLibraryPlay.play(tracks, effect.from)
                        }

                        is MobileEffect.EnqueueTracks -> {
                            val tracks =
                                effect.tracks.map {
                                    ScreenTrack(
                                        location = it.location,
                                        title = it.title,
                                        artist = it.artist,
                                        lengthMs = it.lengthMs,
                                    )
                                }
                            vm.coreLibraryPlay.enqueue(tracks)
                        }

                        MobileEffect.SyncPhoneMedia -> {
                            phone.markDirty()
                        }

                        MobileEffect.CloseLibrary -> {
                            vm.state.libraryOpen = false
                        }
                    }
                },
                modifier = modifier,
            )
        }
    }
}
