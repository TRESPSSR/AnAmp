// SPDX-License-Identifier: GPL-3.0-or-later

package nl.mattix.alpaca.ui.menu

import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nl.mattix.alpaca.R
import nl.mattix.alpaca.core.model.TrackInfo
import nl.mattix.alpaca.mobile.AlpacaFileInfoDialog
import nl.mattix.alpaca.ui.AnAmpTheme
import nl.mattix.alpaca.mobile.AlpacaTrackInfoBody
import nl.mattix.alpaca.mobile.EditCapabilitiesVm
import nl.mattix.alpaca.mobile.FileInfoActions
import nl.mattix.alpaca.mobile.FileInfoSourceVm
import nl.mattix.alpaca.mobile.FileInfoVm
import nl.mattix.alpaca.mobile.asFileInfoActions
import nl.mattix.alpaca.state.Libraries
import nl.mattix.alpaca.state.MediaStoreAudio
import nl.mattix.alpaca.ui.window.AndroidMobileBridge
import java.io.File

/**
 * Winamp's Alt+3: renders the rich cross-platform [AlpacaFileInfoDialog] (tags, multi-slot
 * artwork, synced/plain lyrics, technical specs, and editing) for local filesystem paths,
 * Android `content://` URIs (SAF / MediaStore), music sources, and internet radio streams.
 */
@Composable
fun TrackInfoDialog(
    info: TrackInfo,
    onMediaAccessGranted: () -> Unit = {},
    onSaved: (FileInfoVm) -> Unit = {},
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val rawLocation = info.location?.trim().orEmpty()
    val isRadio = rawLocation.startsWith("http://") || rawLocation.startsWith("https://")
    val isLocalFile =
        rawLocation.startsWith("content://") ||
            rawLocation.startsWith("file://") ||
            (rawLocation.startsWith("/") && File(rawLocation).isFile)
    val isMusicSource = !isRadio && !isLocalFile && isSourceLocation(rawLocation)

    var reloadKey by remember(rawLocation) { mutableIntStateOf(0) }
    var autoEnterEditKey by remember(rawLocation) { mutableIntStateOf(0) }
    var readDenied by remember(rawLocation) { mutableStateOf(false) }

    val localActions =
        remember(context, rawLocation, isLocalFile) {
            if (isLocalFile) {
                AndroidTrackFileInfoActions(context) { unreadable -> readDenied = unreadable }
            } else {
                null
            }
        }
    val sourceBridge =
        remember(context, isMusicSource) {
            if (isMusicSource) {
                runCatching {
                    AndroidMobileBridge.open(
                        dataDir = context.filesDir,
                        musicDb = Libraries.musicFile(context),
                    )
                }.getOrNull()
            } else {
                null
            }
        }
    val actions: FileInfoActions? =
        remember(localActions, sourceBridge) {
            localActions ?: sourceBridge?.asFileInfoActions()
        }

    DisposableEffect(localActions, sourceBridge) {
        onDispose {
            localActions?.cleanup()
            sourceBridge?.close()
        }
    }

    val readNotice =
        rememberMediaReadNotice(
            context = context,
            rawLocation = rawLocation,
            reloadKey = reloadKey,
            readDenied = readDenied,
            onGranted = {
                readDenied = false
                reloadKey += 1
                onMediaAccessGranted()
                triggerPhoneLibraryRefresh(context)
            },
        )

    val onRequestWriteAccess =
        rememberWriteAccessRequester(
            context = context,
            rawLocation = rawLocation,
            actions = localActions,
            onGranted = {
                localActions?.refreshWritability()
                readDenied = false
                reloadKey += 1
                autoEnterEditKey += 1
            },
        )

    val onPickArtwork = rememberArtworkPicker(context)
    val onSaveArtwork = rememberArtworkSaver(context)
    val activityContext = LocalContext.current
    val onShareArtwork =
        remember(activityContext) {
            { name: String, mime: String, bytes: ByteArray ->
                shareArtwork(activityContext, name, mime, bytes)
            }
        }

    val fallback =
        remember(info, rawLocation, isRadio) {
            buildFallbackVm(info, rawLocation, isRadio)
        }

    AnAmpTheme(darkTheme = isSystemInDarkTheme()) {
        AlpacaFileInfoDialog(
            location = rawLocation,
            fallback = fallback,
            actions = actions,
            reloadKey = reloadKey,
            autoEnterEditKey = autoEnterEditKey,
            accessNotice = readNotice.message,
            accessActionLabel = readNotice.actionLabel,
            onRequestReadAccess = readNotice.onRequest,
            onRequestWriteAccess = onRequestWriteAccess,
            onPickArtwork = onPickArtwork,
            onSaveArtwork = onSaveArtwork,
            onShareArtwork = onShareArtwork,
            onSaved = onSaved,
            onDismiss = onDismiss,
        )
    }
}

/** The legacy key/value body, kept for tests that inspect [AlpacaTrackInfoBody] directly. */
@Composable
fun TrackInfoBody(
    info: TrackInfo,
    onDismiss: () -> Unit,
) {
    AnAmpTheme(darkTheme = isSystemInDarkTheme()) {
        AlpacaTrackInfoBody(
            heading = info.heading,
            lines = info.lines.map { it.label to it.value },
            closeLabel = stringResource(R.string.menu_close),
            onDismiss = onDismiss,
        )
    }
}

private data class ReadAccessNotice(
    val message: String? = null,
    val actionLabel: String? = null,
    val onRequest: (() -> Unit)? = null,
)

@Composable
private fun rememberMediaReadNotice(
    context: Context,
    rawLocation: String,
    reloadKey: Int,
    readDenied: Boolean,
    onGranted: () -> Unit,
): ReadAccessNotice {
    val permission = MediaStoreAudio.permission()
    var hasPermission by
        remember(context, rawLocation, reloadKey) {
            mutableStateOf(
                ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED,
            )
        }
    val requester: (() -> Unit)? =
        if (LocalActivityResultRegistryOwner.current != null) {
            val launcher =
                rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
                    if (granted) {
                        hasPermission = true
                        onGranted()
                    }
                }
            remember(launcher, permission) {
                {
                    runCatching { launcher.launch(permission) }
                    Unit
                }
            }
        } else {
            null
        }
    if (!rawLocation.startsWith("content://") || !readDenied) return ReadAccessNotice()
    return if (!hasPermission) {
        ReadAccessNotice(
            message = "Full tag info, cover art, and audio specs are missing because media access isn't granted yet.",
            actionLabel = if (requester != null) "Grant Media Access" else null,
            onRequest = requester,
        )
    } else {
        ReadAccessNotice(
            message = "Full tag info could not be read from this file. Re-select the file or folder to restore access.",
        )
    }
}

@Composable
private fun rememberWriteAccessRequester(
    context: Context,
    rawLocation: String,
    actions: AndroidTrackFileInfoActions?,
    onGranted: () -> Unit,
): (() -> Unit)? {
    if (actions == null || !rawLocation.startsWith("content://")) return null
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
    if (LocalActivityResultRegistryOwner.current == null) return null

    val mediaUri = remember(context, rawLocation) { resolveMediaStoreUri(context, Uri.parse(rawLocation)) }
    if (mediaUri == null) return null

    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                onGranted()
            }
        }
    return remember(context, mediaUri, launcher) {
        {
            runCatching {
                val pending = MediaStore.createWriteRequest(context.contentResolver, listOf(mediaUri))
                launcher.launch(IntentSenderRequest.Builder(pending.intentSender).build())
            }
        }
    }
}

@Composable
private fun rememberArtworkPicker(context: Context): ((onPicked: (mime: String, bytes: ByteArray) -> Unit) -> Unit)? {
    if (LocalActivityResultRegistryOwner.current == null) return null
    val scope = rememberCoroutineScope()
    var pendingCallback by remember { mutableStateOf<((String, ByteArray) -> Unit)?>(null) }
    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            val callback = pendingCallback
            pendingCallback = null
            if (uri != null && callback != null) {
                scope.launch {
                    val image = withContext(Dispatchers.IO) { readArtworkImage(context, uri) }
                    if (image != null) {
                        callback(image.first, image.second)
                    }
                }
            }
        }
    return remember(launcher) {
        { onPicked ->
            pendingCallback = onPicked
            runCatching {
                launcher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }.onFailure { pendingCallback = null }
        }
    }
}

@Composable
private fun rememberArtworkSaver(context: Context): ((suggestedName: String, mime: String, bytes: ByteArray) -> Unit)? {
    if (LocalActivityResultRegistryOwner.current == null) return null
    val scope = rememberCoroutineScope()
    var pendingBytes by remember { mutableStateOf<ByteArray?>(null) }
    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/*")) { uri ->
            val data = pendingBytes
            pendingBytes = null
            if (uri != null && data != null) {
                scope.launch(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openOutputStream(uri)?.use { out ->
                            out.write(data)
                            out.flush()
                        }
                    }
                }
            }
        }
    return remember(launcher) {
        { suggestedName, _, bytes ->
            pendingBytes = bytes
            runCatching { launcher.launch(suggestedName) }.onFailure { pendingBytes = null }
        }
    }
}

private fun buildFallbackVm(
    info: TrackInfo,
    rawLocation: String,
    isRadio: Boolean,
): FileInfoVm {
    val source =
        if (isRadio) {
            FileInfoSourceVm(kind = "radio_stream", url = rawLocation)
        } else {
            FileInfoSourceVm(kind = "local_file")
        }
    val tags =
        info.lines.associate { line ->
            canonicalKeyFor(line.label) to line.value
        }
    val capabilities =
        EditCapabilitiesVm(
            readOnlyReason = if (isRadio) "Radio streams are read-only" else "",
        )
    return FileInfoVm(
        location = rawLocation,
        displayName = info.heading,
        source = source,
        tags = tags,
        capabilities = capabilities,
    )
}

private fun isSourceLocation(location: String): Boolean {
    if (location.startsWith("source:")) return true
    val colon = location.indexOf(':')
    return colon > 1 && colon < location.lastIndex
}

private fun canonicalKeyFor(label: String): String =
    when (label.trim().lowercase()) {
        "title", "titel", "titre", "标题" -> "title"
        "artist", "artiest", "artiste", "艺术家" -> "artist"
        "album", "专辑" -> "album"
        "album artist", "albumartiest", "artiste de l'album", "专辑艺术家" -> "albumartist"
        "track", "nummer", "titelnummer", "piste", "音轨" -> "track"
        "disc", "schijf", "disque", "光盘" -> "disc"
        "year", "jaar", "jahr", "année", "年份" -> "year"
        "genre", "流派" -> "genre"
        "composer", "componist", "komponist", "compositeur", "作曲" -> "composer"
        "comment", "opmerking", "kommentar", "commentaire", "备注" -> "comment"
        else -> label.trim().lowercase()
    }
