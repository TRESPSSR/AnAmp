// SPDX-License-Identifier: GPL-3.0-or-later

package nl.mattix.alpaca.ui.prefs

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import nl.mattix.alpaca.R

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PrefsTopBar(
    title: String,
    deeper: Boolean,
    onBack: () -> Unit,
    onClose: () -> Unit,
) {
    TopAppBar(
        windowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
        title = {
            Text(title, style = if (deeper) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineMedium,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        },
        navigationIcon = {
            if (deeper) IconButton(onClick = onBack, modifier = Modifier.testTag("prefs.back")) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.prefs_top_back))
            }
        },
        actions = {
            if (!deeper) IconButton(onClick = onClose, modifier = Modifier.testTag("prefs.close")) {
                Icon(Icons.Default.Close, stringResource(R.string.prefs_back_to_player))
            }
        },
    )
}
