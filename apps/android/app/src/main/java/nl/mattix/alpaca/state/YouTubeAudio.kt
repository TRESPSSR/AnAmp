// SPDX-License-Identifier: GPL-3.0-or-later
package nl.mattix.alpaca.state

import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit
import nl.mattix.alpaca.backend.media3.ResolvedStream
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.DeliveryMethod

/** Media3 calls this on its loader thread. Only the stable source id goes into saved queues. */
internal class YouTubeAudio(
    private val resolveId: (String) -> String? = PublicAudio::lookup,
    private val clock: () -> Long = System::nanoTime,
) {
    private data class Hit(val url: String, val at: Long)
    private val recent = LinkedHashMap<String, Hit>()

    fun resolve(uri: String): ResolvedStream? {
        if (!OnlineService.YOUTUBE.address.matches(uri)) return null
        val id = uri.substringAfter(':')
        synchronized(recent) {
            val hit = recent[id]
            if (hit != null && clock() - hit.at < TimeUnit.MINUTES.toNanos(5)) return ResolvedStream(hit.url)
        }
        val url = try {
            resolveId(id)
        } catch (e: Exception) {
            throw IOException("YouTube Music could not open this track", e)
        } ?: return null
        if (!isAudioUrl(url)) return null
        synchronized(recent) {
            recent[id] = Hit(url, clock())
            if (recent.size > 4) recent.remove(recent.keys.first())
        }
        return ResolvedStream(url)
    }
}

internal fun isAudioUrl(value: String) = runCatching {
    val u = URI(value)
    u.scheme == "https" && u.userInfo == null && u.port in listOf(-1, 443) &&
        u.host?.endsWith(".googlevideo.com", ignoreCase = true) == true
}.getOrDefault(false)

private object PublicAudio {
    private val client by lazy {
        OkHttpClient.Builder().callTimeout(16, TimeUnit.SECONDS).build()
    }
    private val service by lazy {
        NewPipe.init(object : Downloader() {
            override fun execute(request: Request): Response {
                val req = okhttp3.Request.Builder().url(request.url())
                for ((name, values) in request.headers()) for (value in values) req.addHeader(name, value)
                val body = request.dataToSend()?.toRequestBody()
                val call = client.newCall(req.method(request.httpMethod(), body).build())
                return call.execute().use {
                    Response(it.code, it.message, it.headers.toMultimap(), it.body.string(), it.request.url.toString())
                }
            }
        })
        ServiceList.YouTube
    }

    fun lookup(id: String): String? {
        val page = service.getStreamExtractor("https://www.youtube.com/watch?v=$id")
        page.fetchPage()
        return page.audioStreams.asSequence()
            .filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && isAudioUrl(it.content) }
            .filter { it.audioTrackType == null || it.audioTrackType == AudioTrackType.ORIGINAL }
            .maxByOrNull { it.averageBitrate }?.content
    }
}
