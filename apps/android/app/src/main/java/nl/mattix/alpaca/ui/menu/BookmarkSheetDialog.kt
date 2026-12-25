// SPDX-License-Identifier: GPL-3.0-or-later

package nl.mattix.alpaca.ui.menu

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import nl.mattix.alpaca.R
import nl.mattix.alpaca.mobile.AlpacaDialogCard
import nl.mattix.alpaca.ui.AnAmpTheme
import nl.mattix.alpaca.mobile.AlpacaPrimaryButton
import nl.mattix.alpaca.mobile.AlpacaSecondaryButton
import nl.mattix.alpaca.mobile.AlpacaTextField
import nl.mattix.alpaca.mobile.AlpacaTokens
import nl.mattix.alpaca.mobile.LocalAlpacaPalette
import nl.mattix.alpaca.state.BookmarkSheet

/**
 * Winamp's Preferences > Bookmarks: the list, with Open, Enqueue, Edit and Remove. Renaming happens
 * in this same dialog, not in a second one on top of it.
 */
@Composable
fun BookmarkSheetDialog(
    sheet: BookmarkSheet,
    onDismiss: () -> Unit,
) {
    AmpDialog(onDismiss) { BookmarkSheetBody(sheet, onDismiss) }
}

/** The dialog's contents, separate so a test can drive them. */
@Composable
fun BookmarkSheetBody(
    sheet: BookmarkSheet,
    onDismiss: () -> Unit,
) {
    val rows = sheet.entries()
    var picked by remember(sheet) { mutableStateOf<String?>(null) }
    var renaming by remember(sheet) { mutableStateOf<String?>(null) }
    var typed by remember(sheet) { mutableStateOf("") }

    if (picked != null && rows.none { it.key == picked }) picked = null
    AnAmpTheme(darkTheme = isSystemInDarkTheme()) {
        val palette = LocalAlpacaPalette.current
        AlpacaDialogCard(
            title = stringResource(if (renaming == null) R.string.menu_bookmarks else R.string.menu_rename_bookmark),
            modifier = Modifier.testTag(TAG),
        ) {
            when {
                renaming != null -> {
                    AlpacaTextField(
                        value = typed,
                        onValueChange = { typed = it },
                        label = stringResource(R.string.menu_name),
                        inputTag = "$TAG.name",
                    )
                }

                rows.isEmpty() -> {
                    Text(
                        text = stringResource(R.string.menu_no_bookmarks_yet),
                        color = palette.dim,
                        fontSize = AlpacaTokens.Type.rowSubtitle,
                        lineHeight = 19.sp,
                    )
                }

                else -> {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(ROW_GAP.dp),
                        modifier = Modifier.heightIn(max = LIST_MAX.dp),
                    ) {
                        items(rows, key = { it.key }) { entry ->
                            Row(
                                label = entry.label,
                                chosen = entry.key == picked,
                                tag = "$TAG.row.${entry.key}",
                            ) { picked = entry.key }
                        }
                    }
                }
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth().padding(top = GAP.dp),
            ) {
                if (renaming != null) {
                    AlpacaSecondaryButton(
                        text = stringResource(R.string.menu_cancel),
                        onClick = { renaming = null },
                        modifier = Modifier.testTag("$TAG.rename.cancel"),
                    )
                    AlpacaPrimaryButton(
                        text = stringResource(R.string.menu_save),
                        enabled = typed.isNotBlank(),
                        onClick = {
                            renaming?.let { sheet.onRename(it, typed.trim()) }
                            renaming = null
                        },
                        modifier = Modifier.testTag("$TAG.rename.save"),
                    )
                } else {
                    AlpacaSecondaryButton(
                        text = stringResource(R.string.menu_close),
                        onClick = onDismiss,
                        modifier = Modifier.testTag("$TAG.close"),
                    )
                    Action(stringResource(R.string.menu_edit), picked, "$TAG.edit") { key ->
                        typed = sheet.nameOf(key)
                        renaming = key
                    }
                    Action(stringResource(R.string.menu_enqueue), picked, "$TAG.enqueue") {
                        sheet.onEnqueue(it)
                        onDismiss()
                    }
                    Action(stringResource(R.string.menu_open), picked, "$TAG.open") {
                        sheet.onOpen(it)
                        onDismiss()
                    }
                    AlpacaPrimaryButton(
                        text = stringResource(R.string.menu_remove),
                        enabled = picked != null,
                        onClick = {
                            picked?.let(sheet.onRemove)
                            picked = null
                        },
                        modifier = Modifier.testTag("$TAG.remove"),
                    )
                }
            }
        }
    }
}

@Composable
private fun Action(
    label: String,
    picked: String?,
    tag: String,
    onPick: (String) -> Unit,
) {
    AlpacaSecondaryButton(
        text = label,
        enabled = picked != null,
        onClick = { picked?.let(onPick) },
        modifier = Modifier.testTag(tag),
    )
}

@Composable
private fun Row(
    label: String,
    chosen: Boolean,
    tag: String,
    onChoose: () -> Unit,
) {
    val palette = LocalAlpacaPalette.current
    val shape = RoundedCornerShape(AlpacaTokens.Radius.row)
    val bg = if (chosen) palette.accentSoft else palette.control
    val borderColor = if (chosen) palette.accent.copy(alpha = 0.65f) else palette.edge.copy(alpha = 0.6f)
    androidx.compose.foundation.layout.Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(bg)
                .border(1.dp, borderColor, shape)
                .selectable(chosen, onClick = onChoose)
                .padding(horizontal = 12.dp, vertical = 10.dp)
                .testTag(tag),
    ) {
        RadioButton(selected = chosen, onClick = null)
        Text(
            text = label,
            color = if (chosen) palette.accent else palette.text,
            fontSize = AlpacaTokens.Type.rowTitle,
            lineHeight = 20.sp,
            modifier = Modifier.padding(start = 8.dp),
        )
    }
}

private const val TAG = "bookmarks"
private const val GAP = 12
private const val ROW_GAP = 8
private const val LIST_MAX = 320
