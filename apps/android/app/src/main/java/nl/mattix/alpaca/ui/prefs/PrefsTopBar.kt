// SPDX-License-Identifier: GPL-3.0-or-later

package nl.mattix.alpaca.ui.prefs

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import nl.mattix.alpaca.R
import nl.mattix.alpaca.mobile.AlpacaPrefsTopBar

/**
 * Thin Android adapter delegating Preferences' top bar to `mobile/shared-ui`'s [AlpacaPrefsTopBar]
 * so Preferences matches the 120 Hz Media Library identically on Android and iOS.
 */
@Composable
internal fun PrefsTopBar(
    title: String,
    deeper: Boolean,
    onBack: () -> Unit,
    onClose: () -> Unit,
) {
    val density = LocalDensity.current
    val topPadding = with(density) { WindowInsets.safeDrawing.getTop(density).toDp() }
    val backTo = stringResource(if (deeper) R.string.prefs_top_back else R.string.prefs_back_to_player)
    Box(Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
        AlpacaPrefsTopBar(
            title = title,
            deeper = deeper,
            backDescription = backTo,
            topPadding = topPadding,
            onBack = onBack,
            onClose = onClose,
        )
    }
}
