// SPDX-License-Identifier: GPL-3.0-or-later
package nl.mattix.alpaca.state

import android.content.Context
import android.content.Intent
import nl.mattix.alpaca.MainActivity
import org.acoustixaudio.eva.importer.ImportTrack
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withContext
import nl.mattix.alpaca.R
import nl.mattix.alpaca.core.model.BrowseCapabilities
import nl.mattix.alpaca.core.model.LibraryAlbum
import nl.mattix.alpaca.core.model.LibraryArtist
import nl.mattix.alpaca.core.model.Track
import nl.mattix.alpaca.core.playback.BrowseSource
import nl.mattix.alpaca.core.playback.SourceUnreachable
import org.acoustixaudio.eva.importer.ImportCatalog
import org.acoustixaudio.eva.importer.ImportExtraCatalogs
import org.acoustixaudio.eva.importer.ImportWebCatalog
import java.net.URI

internal enum class OnlineService(val label: String, val address: Regex) {
    YANDEX("Яндекс Музыка", Regex("yandex:[0-9]{1,20}:[0-9]{1,20}")),
    YOUTUBE("YouTube Music", Regex("youtube:[A-Za-z0-9_-]{11}"));

    fun acceptsLink(input: String): Boolean {
        val url = runCatching { URI(input) }.getOrNull() ?: return false
        val host = url.host?.lowercase() ?: return false
        if (url.scheme != "https" || url.userInfo != null || url.port != -1) return false
        return when (this) {
            YANDEX -> ImportExtraCatalogs.isYandexMusic(host)
            YOUTUBE -> host in setOf("music.youtube.com", "www.youtube.com", "youtube.com", "m.youtube.com", "youtu.be")
        }
    }

    fun link(uri: String): String {
        require(address.matches(uri))
        val parts = uri.split(':')
        return when (this) {
            YANDEX -> "https://music.yandex.ru/album/${parts[2]}/track/${parts[1]}"
            YOUTUBE -> "https://music.youtube.com/watch?v=${parts[1]}"
        }
    }

    suspend fun lookup(input: String, limit: Int, onTitle: (String) -> Unit = {}): List<Track> = withContext(Dispatchers.IO) {
        val query = input.trim()
        if (query.isEmpty()) return@withContext emptyList()
        val link = "://" in query
        val rows = when {
            link -> {
                require(acceptsLink(query))
                ImportCatalog.link(query).also { onTitle(it.title) }.tracks
            }
            this@OnlineService == YANDEX -> ImportExtraCatalogs.searchYandexTracks(query)
            else -> ImportWebCatalog.searchYoutubeMusic(query)
        }
        val valid = rows.asSequence().filter { address.matches(it.sourceId) }
        (if (link) valid else valid.distinctBy { it.sourceId }).take(limit).map {
            Track(it.sourceId, it.artist, it.title, it.duration, uri = it.sourceId)
        }.toList()
    }
}

// The mixed queue owns YouTube playback. Only the Yandex widget belongs to the catalog.
internal class OnlineSource(val service: OnlineService) : ExtraSource {
    override val source = MusicSource(service.name, service.label)
    override fun signedIn(context: Context) = true
    override fun accountChanges(context: Context) = flowOf(SourceStanding.READY)
    override fun backend(context: Context, scope: CoroutineScope): nl.mattix.alpaca.core.playback.PlaybackBackend =
        when (service) {
            OnlineService.YOUTUBE -> nl.mattix.alpaca.backend.media3.streamMedia3Backend(context, scope, YouTubeAudio()::resolve)
            OnlineService.YANDEX -> OnlineBackend(service)
        }
    override fun browse(context: Context) = object : BrowseSource {
        override val capabilities = BrowseCapabilities(hasArtists = false, hasAlbums = false, canSearch = true, hasCatalogue = true)
        override val available = true
        override suspend fun artists() = emptyList<LibraryArtist>()
        override suspend fun albums(artistId: String?) = emptyList<LibraryAlbum>()
        override suspend fun tracks(albumId: String) = emptyList<Track>()
        override suspend fun search(query: String, limit: Int): List<Track> =
            try {
                service.lookup(query, limit)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                throw SourceUnreachable(service.label, error)
            }
    }

    @Composable override fun Warning(signedIn: Boolean): String? = null
    @Composable override fun Page(onSignedIn: () -> Unit, onSignedOut: () -> Unit) {
        Text(stringResource(if (service == OnlineService.YOUTUBE) R.string.yt_guest else R.string.online_guest))
        if (service == OnlineService.YOUTUBE) {
            TextButton(onClick = {
                OnlineMusic.showAccount = true
                OnlineMusic.open(service)
            }) { Text(stringResource(R.string.account_title)) }
        }
        TextButton(onClick = { OnlineMusic.open(service) }) { Text(stringResource(R.string.anamp_browse, service.label)) }
    }
}

internal object OnlineMusic {
    val sources = OnlineService.entries.map(::OnlineSource)
    var catalog by mutableStateOf<OnlineService?>(null)
    var active by mutableStateOf<OnlineBackend?>(null)
    var showDownloads by mutableStateOf(false)
    var showAccount by mutableStateOf(false)
    fun open(service: OnlineService) {
        if (active?.service != service) active?.hide()
        catalog = service
    }
    @JvmStatic fun supports(id: String?): Boolean =
        id != null && OnlineService.entries.any { it.address.matches(id) }

    @JvmStatic fun canDownload(row: ImportTrack) = OnlineService.YOUTUBE.address.matches(row.sourceId)

    @JvmStatic fun downloadImported(context: Context, row: ImportTrack) {
        if (!canDownload(row)) return
        YouTubeDownloads.add(context, listOf(Track(row.sourceId, row.artist, row.title, row.duration, uri = row.sourceId)))
        showDownloads = true
        open(OnlineService.YOUTUBE)
        context.startActivity(Intent(context, MainActivity::class.java).putExtra(MainActivity.SHOW_THE_APP, true)
            .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
    }

    @JvmStatic fun openImported(context: Context, row: ImportTrack) {
        if (!supports(row.sourceId)) return
        val queue = PlaybackRoot.backend(context)
        val song = Track(row.sourceId, row.artist, row.title, row.duration, uri = row.sourceId)
        if (queue is PlayerTabs && song.youtubeRow()) queue.addStream(listOf(song), 0)
        else {
            (queue as? PlayerTabs)?.prepareLocal(false)
            val tracks = queue.state.value.queue
            val at = tracks.indexOfFirst { it.uri == row.sourceId }
            if (at < 0) queue.enqueue(listOf(song))
            queue.playAt(if (at >= 0) at else tracks.size)
        }
        context.startActivity(
            Intent(context, MainActivity::class.java)
                .putExtra(MainActivity.SHOW_THE_APP, true)
                .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
        )
    }

    fun dismiss() {
        active?.hide()
        showAccount = false
        catalog = null
    }
}
