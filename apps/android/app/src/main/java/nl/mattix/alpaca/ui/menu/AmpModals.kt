// SPDX-License-Identifier: GPL-3.0-or-later

package nl.mattix.alpaca.ui.menu

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import nl.mattix.alpaca.R
import nl.mattix.alpaca.mobile.AlpacaContextMenuPopup
import nl.mattix.alpaca.mobile.AlpacaMenuNode
import nl.mattix.alpaca.ui.AnAmpTheme
import nl.mattix.alpaca.mobile.AlpacaPopupMenu
import nl.mattix.alpaca.mobile.AlpacaTokens
import nl.mattix.alpaca.mobile.AlpacaValueTextField
import nl.mattix.alpaca.state.AmpMenu
import nl.mattix.alpaca.state.AmpMenuItem
import nl.mattix.alpaca.state.AmpPrompt
import nl.mattix.alpaca.state.MenuAnchor
import nl.mattix.alpaca.state.ModernSkinOffer
import nl.mattix.alpaca.state.NamePrompt
import nl.mattix.alpaca.state.SourceMark
import nl.mattix.alpaca.state.WinampState
import nl.mattix.alpaca.ui.about.AboutDialog
import nl.mattix.alpaca.ui.window.MarkInk
import kotlin.math.roundToInt

/**
 * Renders whatever modal the state asks for (context menu, pickers, prompts) in a Material theme.
 *
 * [anchorBounds] maps a menu's [MenuAnchor] to device-pixel bounds inside the composable hosting
 * AmpModals; the popup opens from that rectangle.
 */
@Composable
@Suppress("UNUSED_PARAMETER")
fun AmpModals(
    s: WinampState,
    anchorBounds: (MenuAnchor?) -> IntRect,
    modifier: Modifier = Modifier,
    /** Kept for call-site compatibility; modals render in [AnAmpTheme]. */
    skin: nl.mattix.alpaca.skin.Skin? = null,
    /** Called after the listener took the offer to add a modern skin; see [WinampState.modernOffer]. */
    onModernOfferTaken: () -> Unit = {},
    /** Called when media read permission is granted from inside a dialog (e.g. Track Info). */
    onMediaAccessGranted: () -> Unit = {},
) {
    AnAmpTheme(darkTheme = isSystemInDarkTheme()) {
        s.activeMenu?.let { menu ->
            // clear only the menu this popup showed: another may have been put up in its place
            AmpContextMenu(menu, anchorBounds(menu.anchor), modifier) { if (s.activeMenu === menu) s.activeMenu = null }
        }
        AmpInfoDialogs(s, onMediaAccessGranted = onMediaAccessGranted)
        // a permission prompt raised from the player (the clutter bar's A) and a backend's notice
        // are drawn here
        AmpPromptHost(s)
        // the offer waits while a prompt shows
        s.modernOffer?.takeIf { s.prompt == null }?.let { offer ->
            ModernSkinOfferDialog(
                offer,
                onAccept = {
                    offer.accept()
                    onModernOfferTaken()
                },
            ) { if (s.modernOffer === offer) offer.decline() }
        }
        s.namePrompt?.let { prompt ->
            // clear only the prompt this dialog showed: an onSubmit may chain a
            // follow-up prompt (radio's url-then-name), and the dialog's own
            // dismissal must not tear that one down
            NamePromptDialog(prompt) { if (s.namePrompt === prompt) s.namePrompt = null }
        }
    }
}

/** The pickers, sheets and boxes that each show one thing of [s] and clear it when closed. */
@Composable
private fun AmpInfoDialogs(
    s: WinampState,
    onMediaAccessGranted: () -> Unit = {},
) {
    s.presetPicker?.let { picker ->
        PresetPickerDialog(picker) { if (s.presetPicker === picker) s.presetPicker = null }
    }
    s.trackInfo?.let { info ->
        TrackInfoDialog(
            info = info,
            onMediaAccessGranted = onMediaAccessGranted,
            onSaved = { updated ->
                val loc = info.location
                if (!loc.isNullOrBlank()) {
                    val newTitle = updated.tag("title").ifBlank { null }
                    val newArtist = updated.tag("artist").ifBlank { null }
                    if (newTitle != null || newArtist != null) {
                        s.playlist =
                            s.playlist.map { track ->
                                if (track.uri == loc) {
                                    track.copy(
                                        title = newTitle ?: track.title,
                                        artist = newArtist ?: track.artist,
                                    )
                                } else {
                                    track
                                }
                            }
                    }
                }
            },
        ) { if (s.trackInfo === info) s.trackInfo = null }
    }
    s.choiceSheet?.let { sheet ->
        ChoiceSheetDialog(sheet) { if (s.choiceSheet === sheet) s.choiceSheet = null }
    }
    // drawn here so it also shows on the floating window, which has no screens
    if (s.aboutOpen) AboutDialog { s.aboutOpen = false }
    s.skinSettings?.let { look ->
        SkinSettingsDialog(look) { if (s.skinSettings === look) s.skinSettings = null }
    }
    s.bookmarkSheet?.let { sheet ->
        BookmarkSheetDialog(sheet) { if (s.bookmarkSheet === sheet) s.bookmarkSheet = null }
    }
}

/**
 * [menu] as a popup from [anchor], delegating to the shared cross-platform
 * [AlpacaContextMenuPopup] in `mobile/shared-ui`.
 */
@Composable
internal fun AmpContextMenu(
    menu: AmpMenu,
    anchor: IntRect,
    modifier: Modifier = Modifier,
    onDismiss: () -> Unit,
) {
    val popup =
        remember(menu, anchor) {
            AlpacaPopupMenu(
                title = menu.title,
                items = menu.items.toSharedNodes(),
                anchorPx = IntOffset(anchor.left, anchor.top),
                anchorSize = IntSize(anchor.width, anchor.height),
            )
        }
    AlpacaContextMenuPopup(
        menu = popup,
        modifier = modifier,
        onDismiss = onDismiss,
        onCancel = { menu.onDismiss?.invoke() },
    )
}

private fun List<AmpMenuItem>.toSharedNodes(): List<AlpacaMenuNode> {
    val marks = mapNotNull { (it as? AmpMenuItem.Action)?.mark }
    return map { item ->
        when (item) {
            is AmpMenuItem.Action -> {
                val mark = item.mark
                AlpacaMenuNode.Action(
                    label = item.label,
                    enabled = item.enabled,
                    checked = item.checked,
                    leadingContent =
                        if (mark != null) {
                            { color -> MenuMark(mark, marks, color, AlpacaTokens.Type.rowTitle) }
                        } else {
                            null
                        },
                    onClick = item.onClick,
                )
            }

            is AmpMenuItem.Submenu -> {
                AlpacaMenuNode.Submenu(
                    label = item.label,
                    items = item.items.toSharedNodes(),
                    enabled = item.enabled,
                )
            }

            AmpMenuItem.Divider -> {
                AlpacaMenuNode.Divider
            }
        }
    }
}

/**
 * A titled message; see [AmpPrompt].
 *
 * Its own composable because it has two hosts: the player draws it through [AmpModals], and the
 * modern screens draw it themselves. Only one of those is on screen at a time, so the message is
 * drawn once.
 */
@Composable
fun AmpPromptHost(state: WinampState) {
    state.prompt?.let { prompt ->
        AmpPromptDialog(prompt) { if (state.prompt === prompt) state.prompt = null }
    }
}

@Composable
private fun AmpPromptDialog(
    prompt: AmpPrompt,
    onDismiss: () -> Unit,
) {
    AmpAlert(
        title = prompt.title,
        onDismiss = onDismiss,
        confirmLabel = prompt.confirmLabel,
        onConfirm = prompt.onConfirm,
        dismissLabel = prompt.dismissLabel,
        confirmTag = "prompt.confirm",
    ) { Text(prompt.body) }
}

/** Turn on and add, or Not now; Back and a tap outside count as Not now. */
@Composable
private fun ModernSkinOfferDialog(
    offer: ModernSkinOffer,
    onAccept: () -> Unit,
    onDismiss: () -> Unit,
) {
    AmpAlert(
        title = stringResource(R.string.skin_modern_offer_title),
        onDismiss = onDismiss,
        confirmLabel = stringResource(R.string.skin_modern_offer_accept),
        onConfirm = onAccept,
        dismissLabel = stringResource(R.string.prompt_not_now),
        confirmTag = "modern.offer.accept",
    ) { Text(stringResource(R.string.skin_modern_offer_body, offer.name)) }
}

@Composable
private fun NamePromptDialog(
    prompt: NamePrompt,
    onDismiss: () -> Unit,
) {
    // the suggested name is selected, so typing replaces it and a tap keeps it
    var field by remember(prompt) { mutableStateOf(TextFieldValue(prompt.initial, TextRange(0, prompt.initial.length))) }
    val text = field.text
    AmpAlert(
        title = prompt.title,
        onDismiss = onDismiss,
        confirmLabel = prompt.confirmLabel,
        onConfirm = { prompt.onSubmit(text.trim()) },
        dismissLabel = stringResource(R.string.menu_cancel),
        confirmEnabled = text.isNotBlank(),
    ) {
        // the keyboard's own key submits too: on a phone held sideways the keyboard can
        // cover the buttons under the field
        AlpacaValueTextField(
            value = field,
            onValueChange = { field = it },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { if (text.isNotBlank()) prompt.onSubmit(text.trim()) }),
        )
    }
}

/** A source's mark drawn as its rows draw it in the outline font, as tall as the menu's letters. */
@Composable
private fun MenuMark(
    mark: SourceMark,
    peers: List<SourceMark>,
    color: Color,
    fontSize: TextUnit,
) {
    val density = LocalDensity.current
    val paint =
        remember(fontSize, density) {
            android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { textSize = with(density) { fontSize.toPx() } }
        }
    paint.color = color.toArgb()
    val width = MarkInk.outlineWidth(listOf(mark), paint, peers)
    val height = paint.fontSpacing
    Canvas(
        Modifier
            .padding(end = 8.dp)
            .size(with(density) { width.toDp() }, with(density) { height.toDp() }),
    ) {
        drawIntoCanvas { MarkInk.outline(listOf(mark), 0f, 0f, height.roundToInt(), it.nativeCanvas, paint, peers) }
    }
}
