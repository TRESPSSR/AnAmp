// SPDX-License-Identifier: GPL-3.0-or-later

package nl.mattix.alpaca.ui.menu

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import nl.mattix.alpaca.R
import nl.mattix.alpaca.mobile.AlpacaDialogCard
import nl.mattix.alpaca.ui.AnAmpTheme
import nl.mattix.alpaca.mobile.AlpacaSecondaryButton
import nl.mattix.alpaca.mobile.AlpacaTokens
import nl.mattix.alpaca.mobile.LocalAlpacaPalette
import nl.mattix.alpaca.wal.WalSurface
import nl.mattix.walkit.SkinOptions

/**
 * The options a worn modern skin lists for Winamp's Options menu, on one page: each group under a
 * heading (see [settingRows]), each option a box ticked as the skin holds it, or a radio button
 * where the skin shows one. A tap flips it, the skin's scripts hear it, and it is kept as the
 * skin's other settings are. The ticks follow the skin, so an option a script changes in answer
 * shows changed.
 */
@Composable
internal fun SkinSettingsDialog(
    look: WalSurface,
    onDismiss: () -> Unit,
) {
    AmpDialog(onDismiss) { SkinSettingsBody(look.skinOptions, look::toggleSkinOption, onDismiss) }
}

/** The dialog's contents, separate so a test can drive them. */
@Composable
fun SkinSettingsBody(
    options: SkinOptions,
    onToggle: (SkinOptions.Key) -> Unit,
    onDismiss: () -> Unit,
) {
    val (subtitle, rows) = settingRows(options)
    AnAmpTheme(darkTheme = isSystemInDarkTheme()) {
        val palette = LocalAlpacaPalette.current
        AlpacaDialogCard(
            title = stringResource(R.string.menu_skin_settings),
            actions = {
                AlpacaSecondaryButton(
                    text = stringResource(R.string.menu_close),
                    onClick = onDismiss,
                )
            },
        ) {
            subtitle?.let {
                Text(
                    text = it,
                    color = palette.dim,
                    fontSize = AlpacaTokens.Type.rowSubtitle,
                    modifier = Modifier.testTag("settings.subtitle"),
                )
            }
            LazyColumn(Modifier.heightIn(max = LIST_MAX).padding(top = GAP)) {
                itemsIndexed(rows) { i, row -> SettingLine(row, first = i == 0, onToggle) }
            }
        }
    }
}

@Composable
private fun SettingLine(
    row: SettingRow,
    first: Boolean,
    onToggle: (SkinOptions.Key) -> Unit,
) {
    when (row) {
        is SettingRow.Heading -> {
            Text(
                row.text,
                style = if (row.depth == 0) MaterialTheme.typography.titleSmall else MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier =
                    Modifier
                        .padding(start = INDENT * row.depth, top = if (first) 0.dp else HEADING_TOP, bottom = HEADING_BOTTOM)
                        .testTag("settings.heading.${row.text}"),
            )
        }

        is SettingRow.Option -> {
            val t = row.toggle
            // a radio button picked stays picked: another of its set is picked instead
            val tap =
                if (t.radio) {
                    Modifier.selectable(selected = t.checked, role = Role.RadioButton) { if (!t.checked) onToggle(t.key) }
                } else {
                    Modifier.toggleable(value = t.checked, role = Role.Checkbox) { onToggle(t.key) }
                }
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = ROW_MIN)
                    .then(tap)
                    .padding(start = INDENT * row.depth)
                    .testTag("settings.option.${t.text}"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // the row takes the tap and says what it is; the mark only shows it
                if (t.radio) {
                    RadioButton(selected = t.checked, onClick = null, modifier = Modifier.padding(end = BOX_GAP))
                } else {
                    Checkbox(checked = t.checked, onCheckedChange = null, modifier = Modifier.padding(end = BOX_GAP))
                }
                Text(t.text, style = MaterialTheme.typography.bodyMedium)
            }
        }

        SettingRow.Divider -> {
            HorizontalDivider(Modifier.padding(vertical = DIVIDER_PAD))
        }
    }
}

private val GAP = 12.dp
private val LIST_MAX = 480.dp
private val INDENT = 16.dp
private val HEADING_TOP = 16.dp
private val HEADING_BOTTOM = 4.dp
private val ROW_MIN = 44.dp
private val BOX_GAP = 12.dp
private val DIVIDER_PAD = 4.dp
