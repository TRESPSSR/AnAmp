// SPDX-License-Identifier: GPL-3.0-or-later

package nl.mattix.alpaca.ui.window

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import nl.mattix.alpaca.skin.Skin
import nl.mattix.alpaca.R
import nl.mattix.alpaca.core.model.Transport
import kotlinx.coroutines.delay
import nl.mattix.alpaca.state.PresetImport
import nl.mattix.alpaca.state.VisPlugin
import nl.mattix.alpaca.state.WinampState
import nl.mattix.alpaca.state.WinampViewModel
import nl.mattix.alpaca.state.WindowStore
import nl.mattix.alpaca.ui.SkinCut
import nl.mattix.alpaca.ui.menu.visualMenu
import nl.mattix.alpaca.ui.widget.Widget
import nl.mattix.alpaca.ui.widget.button

/** The plug-in window's narrowest width, in virtual pixels. */
const val MILKDROP_W = 275

/** webamp's WINDOW_RESIZE_SEGMENT_WIDTH; the plug-in window uses the same one. */
const val MILKDROP_WIDTH_STEP = WidthSteps.WIDTH_STEP

/** How the plug-in window widens. */
val MILKDROP_WIDTH_STEPS = WidthSteps(MILKDROP_W, MILKDROP_WIDTH_STEP)

/** The window's width for a width index. */
fun milkdropWidth(cols: Int) = MILKDROP_WIDTH_STEPS.widthOf(cols)

/** The visual's default height; the window adds the frame's chrome. */
const val MILKDROP_CONTENT_H = 120

/**
 * The height step of a resize, in virtual pixels. The visual has no natural step; this one
 * keeps a live drag from jittering by single pixels.
 */
const val MILKDROP_STEP = 8

/** The smallest height of the visual, in steps. */
const val MILKDROP_MIN_STEPS = 5

internal const val MILKDROP_DEFAULT_STEPS = MILKDROP_CONTENT_H / MILKDROP_STEP

/** The visual's height for a remembered [steps], or the default while it is null. */
fun milkdropContentH(steps: Int?) = (steps ?: MILKDROP_DEFAULT_STEPS) * MILKDROP_STEP

/** Window height for [frame]'s chrome around a visual of [contentH]. */
fun milkdropHeight(
    frame: WindowFrame,
    contentH: Int = MILKDROP_CONTENT_H,
) = frame.chromeH + contentH

/** Place the visualizer below the filled skin at the same width as the skin. */
internal fun filledVisualizerBounds(
    screen: WindowScreen,
    stack: IntRect,
    reservedHeight: Int,
    frame: WindowFrame,
): IntRect? {
    val left = stack.left.coerceAtLeast(0)
    val right = stack.right.coerceAtMost(screen.width)
    val bottom = minOf(stack.bottom + reservedHeight, screen.safeBottom)
    if (right - left <= frame.chromeW || bottom - stack.bottom <= frame.chromeH) return null
    return IntRect(left, stack.bottom, right, bottom)
}

const val MILKDROP_TITLE = "Milkdrop"

/**
 * The window's title: the name of the plug-in running in it, or the progress or failure of
 * a preset import while there is one.
 */
fun milkdropTitle(
    state: WinampState,
    importing: PresetImport? = null,
): String =
    when {
        importing?.failed == true -> "${importing.name}: not presets"
        importing != null -> "Importing ${importing.name}... ${importing.filesWritten}"
        else -> state.visPlugin.menuLabel
    }

/** The close button, at the top right of the skin's frame. */
fun milkdropWidgets(
    vm: WinampViewModel,
    frame: WindowFrame,
    width: Int = MILKDROP_W,
): List<Widget> =
    listOf(
        button(
            "milkdrop.close",
            frame.closeX(width),
            frame.closeY(),
            GenWindow.CLOSE_W,
            GenWindow.CLOSE_W,
        ) { vm.presetOps.setWindowOpen(false) },
    )

/**
 * The visualizer plug-in window: the skin's window frame with the visualizer surface inset in
 * it. The visual is drawn by the engine's own view, not on the skin canvas.
 *
 * A tap moves to the next preset, a double tap toggles fullscreen and a long press opens the
 * plug-in's menu; see [MilkdropSurface].
 */
@Composable
@Suppress("LongParameterList") // a window: its player, its skin, its scale and its place
fun MilkdropWindow(
    vm: WinampViewModel,
    skin: Skin,
    scale: Int,
    /** Its top-left corner until it is moved; see [FloatingSkinWindow]. */
    docked: IntOffset,
    modifier: Modifier = Modifier,
    pinned: IntRect? = null,
) {
    val s = vm.state
    val density = LocalDensity.current
    val frame = frameFor(skin)
    val contentH = pinned?.let { it.height - frame.chromeH } ?: milkdropContentH(s.milkdropSteps)
    val height = milkdropHeight(frame, contentH)
    BoxWithConstraints(modifier) {
        val screen = windowScreen(scale, s)
        // the width is limited to the screen's
        val cols = MILKDROP_WIDTH_STEPS.clamp(s.milkdropCols, screen.width)
        val width = pinned?.width ?: milkdropWidth(cols)
        val widgets = remember(vm, frame, width) { milkdropWidgets(vm, frame, width) }
        FloatingSkinWindow(
            id = WindowStore.MILKDROP,
            state = s,
            scale = scale,
            width = width,
            height = height,
            offset = if (pinned == null) s.milkdropOffset else null,
            docked = pinned?.topLeft ?: docked,
            onMove = { if (pinned == null) s.milkdropOffset = it },
            onResizeRaw = if (pinned != null) null else { grab ->
                // the height is capped at what fits between this window's top edge and the
                // safe bottom
                val topAtGrab = screen.topLeftOf(grab.atOffset, IntSize(grab.atWidth, grab.atHeight)).y
                val room = screen.safeBottom - topAtGrab
                val resized =
                    WindowSizing.resize(
                        grab,
                        screen,
                        heightAxis =
                            SizeAxis(
                                furniture = frame.chromeH,
                                step = MILKDROP_STEP,
                                min = MILKDROP_MIN_STEPS,
                                max = (room - frame.chromeH) / MILKDROP_STEP,
                                current = s.milkdropSteps ?: MILKDROP_DEFAULT_STEPS,
                            ),
                        heightOf = { steps -> milkdropHeight(frame, steps * MILKDROP_STEP) },
                        widthAxis = MILKDROP_WIDTH_STEPS.axis(cols, screen.width),
                        widthOf = ::milkdropWidth,
                    )
                s.milkdropCols = resized.cols
                s.milkdropSteps = resized.steps
                s.milkdropOffset = resized.offset
            },
            titleH = frame.titleH,
            cut = SkinCut(skin),
            widgets = widgets,
            modifier = Modifier.matchParentSize(),
            overlay = {
                MilkdropSurface(
                    vm,
                    Modifier
                        .offset { IntOffset(frame.leftW * scale, frame.titleH * scale) }
                        .size(
                            with(density) { ((width - frame.chromeW) * scale).toDp() },
                            with(density) { (contentH * scale).toDp() },
                        ),
                )
            },
        ) {
            with(frame) {
                draw(skin, width, height, milkdropTitle(s, vm.presetOps.importing), s.pressedWidget == "milkdrop.close")
            }
        }
    }
}

/**
 * The bare visualizer surface, also used fullscreen without chrome.
 *
 * Which engine's view fills it follows [WinampState.visPlugin]; switching plug-ins swaps the
 * view through the `key`. The gestures are the same for every engine.
 */
@Composable
fun MilkdropSurface(
    vm: WinampViewModel,
    modifier: Modifier = Modifier,
    /**
     * In the plug-in window: tap for the next preset, double tap for fullscreen, long press for
     * the menu, and the line about a preset's problems. Off on the preset selector's preview,
     * which only takes a tap and shows those problems below itself.
     */
    inWindow: Boolean = true,
    fullscreen: Boolean = false,
) {
    val s: WinampState = vm.state
    // The player stays under the preset selector, so its window and the selector's preview
    // run an engine each. The preview leads while it is up: its engine takes the commands and
    // says what is showing, and the window's follows it to the same preset.
    if (!inWindow) {
        DisposableEffect(Unit) {
            s.visualPreviewOpen = true
            onDispose { s.visualPreviewOpen = false }
        }
    }
    val leads = !inWindow || !s.visualPreviewOpen
    var controlsVisible by remember { mutableStateOf(false) }
    LaunchedEffect(controlsVisible) {
        if (controlsVisible) {
            delay(3500)
            controlsVisible = false
        }
    }
    // Black under the engine's view: a TextureView draws nothing until its first frame,
    // and the window is translucent, so the wallpaper would show through until then.
    Box(modifier.background(Color.Black)) {
        key(s.visPlugin) {
            when (s.visPlugin) {
                VisPlugin.Avs -> AvsEngineView(vm, leads, canRest = inWindow)
                VisPlugin.Milkdrop -> MilkdropEngineView(vm, leads, canRest = inWindow)
            }
        }
        if (inWindow && !fullscreen) PresetNoticeLine(s, Modifier.align(Alignment.BottomStart))
        // The gestures are on a layer above the engine's view: a pointerInput on the
        // AndroidView itself does not receive them.
        Box(
            Modifier
                .matchParentSize()
                .pointerInput(inWindow, fullscreen) {
                    if (inWindow) {
                        detectTapGestures(
                            onTap = {
                                if (fullscreen) controlsVisible = !controlsVisible else s.visualCommands?.nextPreset()
                            },
                            onDoubleTap = { s.milkdropFullscreen = !s.milkdropFullscreen },
                            onLongPress = { s.activeMenu = visualMenu(vm) },
                        )
                    } else {
                        detectTapGestures(onTap = { s.visualCommands?.nextPreset() })
                    }
                }.pointerInput(fullscreen) {
                    if (!fullscreen) return@pointerInput
                    var x = 0f
                    var y = 0f
                    detectDragGestures(
                        onDragStart = { x = 0f; y = 0f },
                        onDragEnd = {
                            val threshold = 48.dp.toPx()
                            if (kotlin.math.abs(y) > kotlin.math.abs(x)) {
                                if (y < -threshold) s.visualCommands?.nextPreset()
                                if (y > threshold) s.visualCommands?.previousPreset()
                            } else if (x > threshold) {
                                s.milkdropFullscreen = false
                            }
                        },
                    ) { change, delta ->
                        change.consume()
                        x += delta.x
                        y += delta.y
                    }
                },
        )
        if (fullscreen && controlsVisible) {
            val playing = s.transport == Transport.Playing
            Row(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 20.dp)) {
                FilledTonalIconButton(onClick = vm::previous) {
                    Icon(Icons.Default.SkipPrevious, stringResource(R.string.anamp_previous))
                }
                FilledTonalIconButton(onClick = if (playing) vm::pause else vm::play) {
                    Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, stringResource(if (playing) R.string.anamp_pause else R.string.anamp_play))
                }
                FilledTonalIconButton(onClick = vm::next) {
                    Icon(Icons.Default.SkipNext, stringResource(R.string.anamp_next))
                }
                FilledTonalIconButton(onClick = { s.milkdropFullscreen = false }) {
                    Icon(Icons.Default.Close, stringResource(R.string.anamp_close_visualizer))
                }
            }
        }
    }
}
