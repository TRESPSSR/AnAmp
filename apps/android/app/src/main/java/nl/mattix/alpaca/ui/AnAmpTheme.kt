// SPDX-License-Identifier: GPL-3.0-or-later
package nl.mattix.alpaca.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.runtime.remember
import nl.mattix.alpaca.mobile.AlpacaPalette
import nl.mattix.alpaca.mobile.LocalAlpacaPalette

/** Map shared preference controls and native Compose components to the same Android roles. */
@Composable
internal fun AnAmpTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val context = LocalContext.current
    // Android delivers wallpaper palette changes as a resource configuration update.
    val configuration = LocalConfiguration.current
    val colors = remember(context, configuration, darkTheme) {
        when {
            Build.VERSION.SDK_INT >= 31 && darkTheme -> dynamicDarkColorScheme(context)
            Build.VERSION.SDK_INT >= 31 -> dynamicLightColorScheme(context)
            darkTheme -> darkColorScheme()
            else -> lightColorScheme()
        }
    }
    val palette = with(colors) {
        AlpacaPalette(
            window = surface,
            card = surfaceContainer,
            control = surfaceContainerHighest,
            controlLit = surfaceBright,
            edge = outlineVariant,
            text = onSurface,
            dim = onSurfaceVariant,
            accent = primary,
            accentSoft = secondaryContainer,
            onAccent = onPrimary,
            playingTint = primaryContainer,
        )
    }
    CompositionLocalProvider(LocalAlpacaPalette provides palette) {
        MaterialTheme(colorScheme = colors, content = content)
    }
}
