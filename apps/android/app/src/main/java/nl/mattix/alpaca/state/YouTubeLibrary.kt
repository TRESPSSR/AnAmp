// SPDX-License-Identifier: GPL-3.0-or-later
package nl.mattix.alpaca.state

import android.accounts.Account
import android.accounts.AccountManager
import android.content.Context
import android.net.Uri
import android.util.AtomicFile
import java.io.File
import java.security.MessageDigest
import nl.mattix.alpaca.core.model.Track
import org.json.JSONArray
import org.json.JSONObject

internal const val MICROG_TYPE = "app.revanced"
internal const val MICROG_PACKAGE = "app.revanced.android.gms"

internal fun hasMicroG(context: Context) = AccountManager.get(context).authenticatorTypes.any {
    it.type == MICROG_TYPE && it.packageName == MICROG_PACKAGE
}

internal fun microGPicker() = AccountManager.newChooseAccountIntent(
    null, null, arrayOf(MICROG_TYPE), null, null, null, null,
)

internal fun microGChoice(name: String?, type: String?, available: Boolean): Account? =
    if (available && type == MICROG_TYPE && !name.isNullOrBlank() && '\n' !in name && '\r' !in name)
        Account(name, MICROG_TYPE) else null

internal data class LibraryList(val id: String, val title: String, val count: Int, val image: String)
internal data class MusicLibrary(val playlists: List<LibraryList> = emptyList(), val likes: List<Track> = emptyList()) {
    val likedUris by lazy { likes.mapNotNull { it.uri }.toSet() }

    fun toggle(track: Track): MusicLibrary {
        val uri = track.uri ?: return this
        if (!OnlineService.YOUTUBE.address.matches(uri)) return this
        return copy(likes = if (uri in likedUris) likes.filterNot { it.uri == uri } else listOf(track) + likes)
    }

    fun toggle(list: LibraryList): MusicLibrary {
        if (playlistLink(list.id) != list.id) return this
        return copy(playlists = if (playlists.any { it.id == list.id }) playlists.filterNot { it.id == list.id }
            else listOf(list) + playlists)
    }
}

// Save only a public catalog identifier. Discard tracking parameters, timestamps and share codes.
internal fun playlistLink(input: String): String? {
    if (!OnlineService.YOUTUBE.acceptsLink(input)) return null
    val uri = Uri.parse(input)
    val browse = uri.path?.takeIf { it.startsWith("/browse/") }?.removePrefix("/browse/")
    if (browse != null && browse.matches(Regex("MPREb_[A-Za-z0-9_-]{1,120}")))
        return "https://music.youtube.com/browse/$browse"
    val id = browse?.takeIf { it.startsWith("VL") }?.drop(2) ?: uri.getQueryParameter("list") ?: return null
    if (!id.matches(Regex("[A-Za-z0-9_-]{8,120}")) || (id.startsWith("RD") && !id.startsWith("RDCLAK"))) return null
    return "https://music.youtube.com/playlist?list=$id"
}

/** Account selection chooses an on-device collection. Never request credentials or contact a provider for music. */
internal class YouTubeLibrary(context: Context) {
    private val root = context.noBackupFilesDir
    private val choice = File(root, "yt-library-account")

    private fun key(account: Account?): String {
        if (account == null) return "guest"
        require(account.type == MICROG_TYPE)
        return MessageDigest.getInstance("SHA-256").digest(account.name.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    fun restore(visible: List<Account>): Account? {
        if (!choice.isFile) return null
        val saved = choice.readText()
        val selected = visible.firstOrNull {
            it.type == MICROG_TYPE && (saved == key(it) || saved == "$MICROG_TYPE\n${it.name}")
        }
        if (selected == null || saved != key(selected)) select(selected)
        return selected
    }

    fun select(account: Account?) {
        if (account == null) {
            if (choice.exists() && !choice.delete()) throw java.io.IOException()
        } else choice.writeText(key(account))
    }

    private fun file(account: Account?) = AtomicFile(File(root, "yt-saved-${key(account)}.json"))

    fun save(account: Account?, data: MusicLibrary) {
        val likes = JSONArray()
        for (song in data.likes) {
            if (OnlineService.YOUTUBE.address.matches(song.uri.orEmpty()))
                likes.put(JSONObject().put("uri", song.uri).put("title", song.title)
                    .put("artist", song.artist).put("ms", song.durationMs))
        }
        val lists = JSONArray()
        for (list in data.playlists) {
            if (playlistLink(list.id) == list.id)
                lists.put(JSONObject().put("link", list.id).put("title", list.title).put("count", list.count).put("image", list.image))
        }
        val bytes = JSONObject().put("likes", likes).put("lists", lists).toString().toByteArray()
        val target = file(account)
        val out = target.startWrite()
        try {
            out.write(bytes)
            target.finishWrite(out)
        } catch (e: Exception) {
            target.failWrite(out)
            throw e
        }
    }

    fun load(account: Account?): MusicLibrary {
        val target = file(account)
        val text = try {
            target.openRead().bufferedReader().use { it.readText() }
        } catch (_: java.io.FileNotFoundException) { return MusicLibrary() }
        val data = JSONObject(text)
        val songs = data.getJSONArray("likes")
        val lists = data.getJSONArray("lists")
        val likes = List(songs.length()) { songs.getJSONObject(it) }.mapNotNull {
            val uri = it.optString("uri")
            if (!OnlineService.YOUTUBE.address.matches(uri)) return@mapNotNull null
            Track(uri, it.optString("artist"), it.optString("title"), it.optLong("ms"), uri = uri)
        }
        val playlists = List(lists.length()) { lists.getJSONObject(it) }.mapNotNull {
            val link = playlistLink(it.optString("link")) ?: return@mapNotNull null
            LibraryList(link, it.optString("title"), it.optInt("count"),
                it.optString("image").takeIf { url -> url.startsWith("https://i.ytimg.com/vi/") }.orEmpty())
        }
        return MusicLibrary(playlists, likes)
    }
}
