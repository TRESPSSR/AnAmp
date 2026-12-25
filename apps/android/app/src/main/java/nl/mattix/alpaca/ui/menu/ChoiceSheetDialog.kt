// SPDX-License-Identifier: GPL-3.0-or-later

package nl.mattix.alpaca.ui.menu

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import nl.mattix.alpaca.R
import nl.mattix.alpaca.mobile.AlpacaDialogCard
import nl.mattix.alpaca.ui.AnAmpTheme
import nl.mattix.alpaca.mobile.AlpacaSecondaryButton
import nl.mattix.alpaca.mobile.AlpacaTokens
import nl.mattix.alpaca.mobile.LocalAlpacaPalette
import nl.mattix.alpaca.state.ChoiceSheet

/**
 * Asks which of several places a verb applies to: a title, the places, and a line each saying what
 * the place means. Rendered with shared `AlpacaTokens` dialog components (`mobile/shared-ui`).
 */
@Composable
fun ChoiceSheetDialog(
    sheet: ChoiceSheet,
    onDismiss: () -> Unit,
) {
    AmpDialog(onDismiss) { ChoiceSheetBody(sheet, onDismiss) }
}

/** The dialog's contents, separate so a test can drive them. */
@Composable
fun ChoiceSheetBody(
    sheet: ChoiceSheet,
    onDismiss: () -> Unit,
) {
    AnAmpTheme(darkTheme = isSystemInDarkTheme()) {
        val palette = LocalAlpacaPalette.current
        val listShape = RoundedCornerShape(AlpacaTokens.Radius.row)
        AlpacaDialogCard(
            title = sheet.title,
            actions = {
                AlpacaSecondaryButton(
                    text = stringResource(R.string.menu_cancel),
                    onClick = onDismiss,
                )
            },
        ) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clip(listShape)
                        .background(palette.window)
                        .border(1.dp, palette.edge.copy(alpha = 0.7f), listShape),
            ) {
                sheet.options.forEachIndexed { idx, option ->
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clickable {
                                // the sheet closes first: picking may raise a prompt or a picker of its
                                // own
                                onDismiss()
                                option.onPick()
                            }.testTag("choice.${option.label}")
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                    ) {
                        Text(
                            text = option.label,
                            color = palette.text,
                            fontSize = AlpacaTokens.Type.rowTitle,
                            lineHeight = 20.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        if (option.detail.isNotEmpty()) {
                            Text(
                                text = option.detail,
                                color = palette.dim,
                                fontSize = AlpacaTokens.Type.rowSubtitle,
                                lineHeight = 18.sp,
                            )
                        }
                    }
                    if (idx < sheet.options.lastIndex) {
                        HorizontalDivider(color = palette.edge.copy(alpha = 0.45f))
                    }
                }
            }
        }
    }
}
