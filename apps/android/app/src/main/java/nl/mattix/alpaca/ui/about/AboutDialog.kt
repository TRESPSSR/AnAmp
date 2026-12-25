// SPDX-License-Identifier: GPL-3.0-or-later

package nl.mattix.alpaca.ui.about

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import nl.mattix.alpaca.BuildConfig
import nl.mattix.alpaca.R
import nl.mattix.alpaca.mobile.AlpacaAboutBody
import nl.mattix.alpaca.ui.AnAmpTheme
import nl.mattix.alpaca.ui.menu.AmpDialog

/**
 * The about box, delegating to shared [AlpacaAboutBody] in `mobile/shared-ui` so Android and iOS
 * render the exact same Winamp-warped Alpaca ↔ mattix.nl logo and link stamps.
 */
@Composable
fun AboutDialog(onClose: () -> Unit) {
    AmpDialog(onClose) { AboutBody(onClose) }
}

/** The dialog's contents, separate so a test can drive them. */
@Composable
fun AboutBody(onClose: () -> Unit) {
    val context = LocalContext.current
    AnAmpTheme(darkTheme = isSystemInDarkTheme()) {
        AlpacaAboutBody(
            appName = stringResource(R.string.app_name),
            versionLine = stringResource(R.string.about_version, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE),
            blurb = stringResource(R.string.about_blurb),
            closeLabel = stringResource(R.string.about_close),
            onClose = onClose,
            onOpenUrl = { url ->
                val view = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { context.startActivity(view) }.recoverCatching { error ->
                    if (error !is ActivityNotFoundException) throw error
                }
            },
        )
    }
}
