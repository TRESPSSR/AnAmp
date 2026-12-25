// SPDX-License-Identifier: GPL-3.0-or-later
package nl.mattix.alpaca.state

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.File
import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import nl.mattix.alpaca.core.model.Track
import org.acoustixaudio.eva.importer.ImportStore
import org.acoustixaudio.eva.importer.ImportTrack

internal class FolderRequired : IOException()

/** Use the same persisted tree as Add Music, including removable storage. All calls run on IO. */
internal object SharedMusic {
    private const val KEY = "library.tree"

    fun selected(context: Context): Uri? {
        if (!context.getDatabasePath(ImportStore.DB).exists()) return null
        val saved = ImportStore(context).use { it.setting(KEY, "") }
        return context.contentResolver.persistedUriPermissions.firstOrNull {
            it.isReadPermission && it.isWritePermission && it.uri.toString() == saved
        }?.uri
    }

    fun choose(context: Context, tree: Uri) {
        require(DocumentsContract.isTreeUri(tree))
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        context.contentResolver.takePersistableUriPermission(tree, flags)
        check(context.contentResolver.persistedUriPermissions.any {
            it.uri == tree && it.isReadPermission && it.isWritePermission
        })
        ImportStore(context).use {
            it.putSetting(KEY, tree.toString())
            it.putSetting("library.skip", "false")
        }
    }

    internal fun filename(track: Track, ext: String): String {
        val name = listOf(track.artist, track.title).filter { it.isNotBlank() }.joinToString(" - ")
            .map { if (it in "/\\:*?\"<>|" || it.isISOControl()) '_' else it }.joinToString("")
            .trim(' ', '.').ifBlank { "YouTube" }
        // Leave space for a provider's collision suffix on filesystems with a 255-byte limit.
        var end = minOf(name.length, 210)
        while (name.substring(0, end).toByteArray().size > 210 || name[end - 1].isHighSurrogate()) end--
        return name.take(end).trimEnd(' ', '.') + "." + ext
    }

    private data class Entry(val id: String, val name: String, val directory: Boolean)

    private fun children(context: Context, tree: Uri, parent: String): List<Entry> {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent)
        val fields = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE)
        return context.contentResolver.query(uri, fields, null, null, null)?.use { c ->
            buildList {
                while (c.moveToNext()) add(Entry(c.getString(0), c.getString(1).orEmpty(), c.getString(2) == Document.MIME_TYPE_DIR))
            }
        } ?: throw FolderRequired()
    }

    suspend fun publish(context: Context, tree: Uri, track: Track, source: File, ext: String): Uri {
        val job = currentCoroutineContext()
        job.ensureActive()
        val resolver = context.contentResolver
        val root = DocumentsContract.getTreeDocumentId(tree)
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, root)
        val existing = children(context, tree, root).firstOrNull { it.directory && it.name.equals("YouTube", true) }
        val folder = if (existing != null) DocumentsContract.buildDocumentUriUsingTree(tree, existing.id)
            else DocumentsContract.createDocument(resolver, parent, Document.MIME_TYPE_DIR, "YouTube") ?: throw FolderRequired()
        val files = children(context, tree, DocumentsContract.getDocumentId(folder))
        val names = files.mapTo(hashSetOf()) { it.name.lowercase() }
        val base = filename(track, ext).removeSuffix(".$ext")
        var name = "$base.$ext"
        var number = 2
        while (name.lowercase() in names) name = "$base (${number++}).$ext"
        val mime = if (ext == "webm") "audio/webm" else "audio/mp4"
        val target = DocumentsContract.createDocument(resolver, folder, mime, name) ?: throw FolderRequired()
        if (files.any { it.id == DocumentsContract.getDocumentId(target) }) throw IOException("Existing document")
        try {
            source.inputStream().use { input ->
                (resolver.openOutputStream(target, "w") ?: throw FolderRequired()).use { output ->
                    copyAudio(input, output, source.length()) { job.ensureActive() }
                }
            }
            resolver.openAssetFileDescriptor(target, "r")?.use { fd ->
                if (fd.length >= 0 && fd.length != source.length()) throw IOException("Incomplete audio")
            } ?: throw IOException("Unreadable document")
            job.ensureActive()
            val row = ImportTrack(track.title, track.artist, track.durationMs).apply {
                uri = target.toString()
                state = "local"
            }
            ImportStore(context).use { it.cache(row, tree.toString(), source.length(), 0L, "download") }
            return target
        } catch (e: Exception) {
            runCatching { DocumentsContract.deleteDocument(resolver, target) }
            throw e
        }
    }
}
