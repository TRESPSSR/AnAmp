// SPDX-License-Identifier: GPL-3.0-or-later

package nl.mattix.alpaca.state

import nl.mattix.alpaca.core.model.Track
import java.io.File

/**
 * The saved playlists a listener can browse: one .m3u per list in an app-owned folder,
 * written by LIST > SAVE LIST and read by the library window's LISTS tab. Lists saved
 * through the document picker are not here, because the app cannot enumerate them.
 *
 * Plain JVM (File + [PlaylistCodec]), so tests run against a temp directory.
 */
class PlaylistLibrary(
    private val dir: File,
) {
    /** One saved list on the shelf: its name and how much it holds. */
    data class Entry(
        val name: String,
        val trackCount: Int,
    )

    internal fun names(): List<String> = dir.listFiles().orEmpty()
        .filter { it.isFile && it.extension == EXTENSION }.map { it.nameWithoutExtension }.sortedBy { it.lowercase() }

    internal fun exists(name: String) = fileFor(name).exists()

    /** Every saved list, by name; unreadable files are skipped. */
    fun list(): List<Entry> =
        dir
            .listFiles { f: File -> f.isFile && f.extension == EXTENSION }
            .orEmpty()
            .mapNotNull { file ->
                runCatching {
                    Entry(file.nameWithoutExtension, PlaylistCodec.decode(file.readText()).tracks.size)
                }.getOrNull()
            }.sortedBy { it.name.lowercase() }

    /** Saves (or overwrites) [name], atomically. */
    fun save(
        name: String,
        tracks: List<Track>,
    ): Boolean = runCatching { fileFor(name).writeAtomically(PlaylistCodec.encode(PlaylistCodec.Saved(tracks, 0))) }.isSuccess

    /** A save from the collection screen must never silently replace an existing playlist. */
    @Synchronized
    fun saveNew(name: String, tracks: List<Track>): Boolean {
        val title = name.trim()
        if (tracks.isEmpty() || title.isEmpty() || title.length > 80 ||
            title.any { it in UNSAFE || it.isISOControl() } || fileFor(title).exists()
        ) return false
        return save(title, tracks)
    }

    @Synchronized
    internal fun appendLocal(name: String, track: Track): List<Track>? {
        val file = fileFor(name)
        if (!file.isFile || track.youtubeRow() || track.uri == null) return null
        val text = file.readText()
        val saved = PlaylistCodec.decode(text)
        if (saved.tracks.any { it.youtubeRow() } || saved.tracks.isEmpty() && !text.startsWith(PlaylistCodec.HEADER)) return null
        if (saved.tracks.any { it.uri == track.uri }) return saved.tracks
        val next = saved.copy(tracks = saved.tracks + track)
        file.writeAtomically(PlaylistCodec.encode(next))
        return next.tracks
    }

    fun load(name: String): List<Track>? =
        runCatching { PlaylistCodec.decode(fileFor(name).readText()).tracks }
            .getOrNull()
            ?.takeIf { it.isNotEmpty() }

    /**
     * Every uri the saved lists name, so the access those tracks need is not given up while
     * a list still plays them. Null when the folder or a list in it could not be read: what
     * is named is then unknown, which is not the same as nothing being named.
     */
    fun uris(): Set<String>? {
        val files =
            dir.listFiles { f: File -> f.isFile && f.extension == EXTENSION }
                ?: return if (dir.exists()) null else emptySet()
        val named = mutableSetOf<String>()
        for (file in files) {
            val tracks =
                file.readOrNull()?.let { text -> runCatching { PlaylistCodec.decode(text).tracks }.getOrNull() }
                    ?: return null
            tracks.mapNotNullTo(named) { it.uri }
        }
        return named
    }

    /**
     * Renames [from] to [to]. False when there is no [from], another list is already called
     * [to], or the file could not be moved. Two names that make the same file name are one
     * list, and renaming between them changes nothing.
     */
    fun rename(
        from: String,
        to: String,
    ): Boolean {
        val source = fileFor(from)
        val target = fileFor(to)
        return when {
            !source.isFile -> false
            target == source -> true
            target.exists() -> false
            else -> runCatching { source.renameTo(target) }.getOrDefault(false)
        }
    }

    /** Deletes [name]; false when it was not there or could not be deleted. */
    fun delete(name: String): Boolean = runCatching { fileFor(name).delete() }.getOrDefault(false)

    /** A list's name as a file name: path characters become spaces. */
    private fun fileFor(name: String): File {
        val safe =
            name
                .map { c -> if (c in UNSAFE || c.isISOControl()) ' ' else c }
                .joinToString("")
                .trim()
                .ifEmpty { "Playlist" }
        return File(dir, "$safe.$EXTENSION")
    }

    private companion object {
        const val EXTENSION = "m3u"
        val UNSAFE = setOf('/', '\\')
    }
}
