// SPDX-License-Identifier: GPL-3.0-or-later

package nl.mattix.alpaca.ui.menu

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.selection.selectable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import nl.mattix.alpaca.mobile.AlpacaAlertCard
import nl.mattix.alpaca.ui.AnAmpTheme

/**
 * A modal that works on both of the app's surfaces.
 *
 * The floating player is a view handed to the window manager and has no window token. Compose's
 * [Dialog] is an `android.app.Dialog` underneath and throws `BadTokenException` without one. So
 * this is a real dialog when there is an activity, and otherwise a scrim over the whole surface
 * with the content centered, drawn inside the composition.
 */
@Composable
fun AmpDialog(
    /**
     * What closing it does, or null for a modal that closes only through its own buttons: no press
     * outside and no back gesture.
     */
    onDismiss: (() -> Unit)?,
    content: @Composable () -> Unit,
) {
    val themed: @Composable () -> Unit = {
        AnAmpTheme(darkTheme = isSystemInDarkTheme()) { content() }
    }
    if (LocalContext.current.hostActivity() != null) {
        Dialog(
            onDismissRequest = { onDismiss?.invoke() },
            properties =
                DialogProperties(
                    dismissOnBackPress = onDismiss != null,
                    dismissOnClickOutside = onDismiss != null,
                ),
        ) { themed() }
        return
    }
    Box(
        Modifier
            .fillMaxSize()
            // above the windows: each carries a zIndex of its own, so a later sibling without one
            // would draw underneath
            .zIndex(ABOVE_EVERY_WINDOW)
            .background(SCRIM)
            // a press on the scrim closes it, the way tapping outside a dialog does; `selectable`
            // so it is not announced as a button
            .then(
                if (onDismiss == null) {
                    Modifier
                } else {
                    Modifier.selectable(
                        selected = false,
                        interactionSource = remembering(),
                        indication = null,
                        onClick = onDismiss,
                    )
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        // a click of its own that does nothing, so a press on the card does not fall through to the
        // scrim and close it
        Box(
            Modifier.selectable(
                selected = false,
                interactionSource = remembering(),
                indication = null,
                onClick = {},
            ),
        ) { themed() }
    }
}

/**
 * The card Material's `AlertDialog` makes, laid out by hand. `AlertDialog` is a [Dialog] inside;
 * this goes through [AmpDialog], so it also works on the floating player.
 */
@Composable
fun AmpAlert(
    title: String,
    onDismiss: () -> Unit,
    confirmLabel: String,
    onConfirm: () -> Unit,
    /** The button that closes it without doing anything, or null for a card that only tells. */
    dismissLabel: String?,
    confirmEnabled: Boolean = true,
    confirmTag: String? = null,
    body: @Composable () -> Unit,
) {
    AmpDialog(onDismiss) {
        AlpacaAlertCard(
            title = title,
            confirmLabel = confirmLabel,
            onConfirm = onConfirm,
            dismissLabel = dismissLabel,
            onDismiss = onDismiss,
            confirmEnabled = confirmEnabled,
            confirmTag = confirmTag,
        ) { body() }
    }
}

/**
 * The activity this composition is drawn in, or null when there is none, as on the floating player.
 * A context is a chain of wrappers and the activity may be several links up.
 */
fun Context.hostActivity(): Activity? {
    var here: Context? = this
    while (here is ContextWrapper) {
        if (here is Activity) return here
        here = here.baseContext
    }
    return null
}

@Composable
private fun remembering() = remember { MutableInteractionSource() }

/** Higher than any window's own stacking index. */
private const val ABOVE_EVERY_WINDOW = 1000f

/** The scrim behind a modal drawn inside the composition. */
private val SCRIM = Color.Black.copy(alpha = 0.6f)
