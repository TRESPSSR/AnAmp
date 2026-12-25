// SPDX-License-Identifier: GPL-3.0-or-later

package nl.mattix.alpaca.ui.menu

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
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
import androidx.compose.ui.text.font.FontWeight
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
import nl.mattix.alpaca.state.PresetEntry
import nl.mattix.alpaca.state.PresetPicker
import nl.mattix.alpaca.ui.rememberWords

/**
 * Winamp's preset dialogs (Load Preset, Delete Preset, etc.) rendered with shared `AlpacaTokens`
 * dialog components (`mobile/shared-ui`).
 */
@Composable
fun PresetPickerDialog(
    picker: PresetPicker,
    onDismiss: () -> Unit,
) {
    AmpDialog(onDismiss) { PresetPickerSheet(picker, onDismiss) }
}

/**
 * The dialog's contents, without the window around them, separate so a test can drive them.
 */
@Composable
fun PresetPickerSheet(
    picker: PresetPicker,
    onDismiss: () -> Unit,
) {
    AnAmpTheme(darkTheme = isSystemInDarkTheme()) {
        val palette = LocalAlpacaPalette.current
        var query by remember(picker) { mutableStateOf("") }
        var selected by remember(picker) { mutableStateOf(setOf<String>()) }
        val words = rememberWords()
        val rows = picker.matching(query)

        AlpacaDialogCard(
            title = picker.title,
            modifier = Modifier.testTag(TAG),
            actions = {
                picker.extra?.let { extra ->
                    AlpacaSecondaryButton(
                        text = extra.label,
                        enabled = selected.isNotEmpty(),
                        onClick = { extra.onPick(picker.entries.map { it.key }.filter { it in selected }) },
                        modifier = Modifier.testTag("$TAG.extra"),
                    )
                    Spacer(Modifier.weight(1f))
                }
                AlpacaSecondaryButton(
                    text = stringResource(R.string.menu_cancel),
                    onClick = onDismiss,
                )
                Spacer(Modifier.width(8.dp))
                AlpacaPrimaryButton(
                    text = picker.confirmLabelFor(selected.size, words),
                    enabled = selected.isNotEmpty(),
                    onClick = {
                        picker.onConfirm(picker.entries.map { it.key }.filter { it in selected })
                        onDismiss()
                    },
                    modifier = Modifier.testTag("$TAG.confirm"),
                )
            },
        ) {
            if (picker.entries.isNotEmpty()) {
                Text(
                    text = picker.countLabel(selected.size, words),
                    color = palette.dim,
                    fontSize = AlpacaTokens.Type.rowSubtitle,
                    lineHeight = 18.sp,
                    modifier = Modifier.padding(bottom = GAP.dp),
                )
            }
            if (picker.searchable) {
                AlpacaTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = "",
                    placeholder = stringResource(R.string.menu_search),
                    inputTag = "$TAG.search",
                    modifier = Modifier.padding(bottom = GAP.dp),
                )
            }
            if (rows.isEmpty()) {
                Text(
                    text =
                        if (picker.entries.isEmpty()) {
                            picker.emptyMessage ?: stringResource(R.string.picker_nothing_saved_yet)
                        } else {
                            stringResource(R.string.menu_nothing_matches, query.trim())
                        },
                    color = palette.dim,
                    fontSize = AlpacaTokens.Type.rowSubtitle,
                    lineHeight = 19.sp,
                    modifier = Modifier.padding(vertical = GAP.dp),
                )
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(ROW_GAP.dp),
                    modifier = Modifier.heightIn(max = LIST_MAX.dp),
                ) {
                    items(rows, key = { it.key }) { entry ->
                        PresetRow(
                            entry = entry,
                            picked = entry.key in selected,
                            multiSelect = picker.multiSelect,
                        ) { picked ->
                            selected =
                                when {
                                    !picker.multiSelect -> if (picked) setOf(entry.key) else emptySet()
                                    picked -> selected + entry.key
                                    else -> selected - entry.key
                                }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PresetRow(
    entry: PresetEntry,
    picked: Boolean,
    multiSelect: Boolean,
    onPicked: (Boolean) -> Unit,
) {
    val palette = LocalAlpacaPalette.current
    val shape = RoundedCornerShape(AlpacaTokens.Radius.row)
    val container by animateColorAsState(
        targetValue = if (picked) palette.accentSoft else palette.control,
        animationSpec = AlpacaTokens.Motion.chipSpring(),
        label = "row",
    )
    val borderColor = if (picked) palette.accent.copy(alpha = 0.65f) else palette.edge.copy(alpha = 0.6f)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(container)
                .border(1.dp, borderColor, shape)
                .toggleable(value = picked, onValueChange = onPicked)
                .padding(horizontal = ROW_PADDING.dp, vertical = ROW_PADDING_V.dp)
                .testTag("$TAG.row.${entry.key}"),
    ) {
        Box(Modifier.padding(end = ROW_GAP.dp)) {
            if (multiSelect) {
                Checkbox(checked = picked, onCheckedChange = null)
            } else {
                RadioButton(selected = picked, onClick = null)
            }
        }
        Column(Modifier.fillMaxWidth()) {
            Text(
                text = entry.label,
                color = if (picked) palette.accent else palette.text,
                fontSize = AlpacaTokens.Type.rowTitle,
                lineHeight = 20.sp,
                fontWeight = if (picked) FontWeight.SemiBold else FontWeight.Medium,
            )
            entry.detail?.let {
                Text(
                    text = it,
                    color = palette.dim,
                    fontSize = AlpacaTokens.Type.rowSubtitle,
                    lineHeight = 18.sp,
                )
            }
        }
    }
}

/** So tests and the modal host name the same thing. */
const val PRESET_PICKER_TAG = "presetpicker"

private const val TAG = PRESET_PICKER_TAG
private const val GAP = 12
private const val ROW_GAP = 8
private const val ROW_PADDING = 14
private const val ROW_PADDING_V = 11
private const val LIST_MAX = 360
