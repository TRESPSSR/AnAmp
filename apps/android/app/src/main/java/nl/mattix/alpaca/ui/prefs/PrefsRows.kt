// SPDX-License-Identifier: GPL-3.0-or-later

package nl.mattix.alpaca.ui.prefs

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ListItem
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import nl.mattix.alpaca.mobile.AlpacaPrefsNote
import nl.mattix.alpaca.mobile.AlpacaPrefsRadioRow
import nl.mattix.alpaca.mobile.AlpacaPrefsSection
import nl.mattix.alpaca.mobile.AlpacaPrefsStatRow
import nl.mattix.alpaca.mobile.AlpacaPrefsSwitchRow
import nl.mattix.alpaca.mobile.LocalAlpacaPalette

private val ROW_CORNER = RoundedCornerShape(4.dp)

@Composable
internal fun Section(title: String) = AlpacaPrefsSection(title)

@Composable
internal fun Note(
    text: String,
    modifier: Modifier = Modifier,
) = AlpacaPrefsNote(text, modifier)

@Composable
internal fun Group(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) = Column(
    modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(LocalAlpacaPalette.current.card),
    content = content,
)

@Composable
internal fun Modifier.prefsRow(selected: Boolean = false): Modifier {
    val palette = LocalAlpacaPalette.current
    return fillMaxWidth()
        .clip(ROW_CORNER)
        .background(if (selected) palette.accentSoft else palette.card)
}

@Composable
internal fun rowColors() = ListItemDefaults.colors(containerColor = Color.Transparent)

@Composable
internal fun NavRow(
    title: String,
    summary: String,
    tag: String,
    onClick: () -> Unit,
    icon: ImageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
    leading: ImageVector? = null,
    leadingContent: (@Composable () -> Unit)? = null,
    route: String? = null,
) {
    val palette = LocalAlpacaPalette.current
    val selected = route != null && route == LocalShowingPage.current
    val colors = MaterialTheme.colorScheme
    val (fill, foreground) = when {
        tag.startsWith("prefs.source") -> colors.tertiaryContainer to colors.onTertiaryContainer
        tag.contains("player") || tag.contains("visualizer") || tag.contains("widget") ->
            colors.secondaryContainer to colors.onSecondaryContainer
        else -> colors.primaryContainer to colors.onPrimaryContainer
    }
    ListItem(
        modifier = Modifier.fillMaxWidth().testTag(tag).semantics { this.selected = selected }.clickable(onClick = onClick),
        colors = ListItemDefaults.colors(containerColor = if (selected) palette.accentSoft else palette.card),
        headlineContent = { Text(title, style = MaterialTheme.typography.titleMedium) },
        supportingContent = {
            Text(summary, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
        },
        leadingContent = if (leading == null && leadingContent == null) null else ({
            Box(Modifier.size(42.dp).clip(CircleShape).background(fill), contentAlignment = Alignment.Center) {
                if (leadingContent != null) leadingContent()
                else if (leading != null) Icon(leading, null, tint = foreground, modifier = Modifier.size(22.dp))
            }
        }),
        trailingContent = { Icon(icon, contentDescription = null, tint = palette.dim, modifier = Modifier.size(20.dp)) },
    )
}

@Composable
internal fun SwitchRow(
    title: String,
    summary: String,
    checked: Boolean,
    tag: String,
    onChange: (Boolean) -> Unit,
    leading: ImageVector? = null,
) {
    val palette = LocalAlpacaPalette.current
    AlpacaPrefsSwitchRow(
        title = title,
        summary = summary,
        checked = checked,
        tag = tag,
        onChange = onChange,
        leading = leading?.let { { Icon(it, contentDescription = null, tint = palette.text, modifier = Modifier.size(18.dp)) } },
    )
}

@Composable
internal fun RadioRow(
    title: String,
    summary: String,
    selected: Boolean,
    tag: String,
    onSelect: () -> Unit,
    trailing: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
) = AlpacaPrefsRadioRow(
    title = title,
    summary = summary,
    selected = selected,
    tag = tag,
    onSelect = onSelect,
    trailing = trailing,
    enabled = enabled,
)

@Composable
internal fun StatRow(
    label: String,
    value: String,
) = AlpacaPrefsStatRow(label, value)
