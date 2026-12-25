// SPDX-License-Identifier: GPL-3.0-or-later
package nl.mattix.alpaca.state

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import nl.mattix.alpaca.R
import nl.mattix.alpaca.core.model.Track
import nl.mattix.alpaca.core.model.displayName
import okhttp3.OkHttpClient
import okhttp3.Request

internal data class DownloadState(
    val pending: Set<String> = emptySet(),
    val current: String = "",
    val percent: Int = -1,
    val done: Int = 0,
    val total: Int = 0,
    val failures: List<Track> = emptyList(),
    val stopped: Boolean = false,
    val needsFolder: Boolean = false,
)

internal object YouTubeDownloads {
    val status = MutableStateFlow(DownloadState())
    private val waiting = ArrayDeque<Track>()
    private var worker: YouTubeDownloadService? = null

    // The service runs in the player process. Only the start signal crosses Binder.
    fun add(context: Context, rows: List<Track>) {
        val old = status.value
        val items = rows.filter { it.youtubeRow() && it.uri !in old.pending }.distinctBy { it.uri }
        if (items.isEmpty()) return
        val base = if (old.pending.isEmpty()) DownloadState() else old
        waiting.addAll(items)
        status.value = base.copy(pending = base.pending + items.mapNotNull { it.uri }, total = base.total + items.size)
        try {
            if (worker == null) ContextCompat.startForegroundService(context, Intent(context, YouTubeDownloadService::class.java))
        } catch (_: RuntimeException) {
            status.value = DownloadState(failures = waiting.toList(), total = waiting.size)
            waiting.clear()
        }
    }

    fun cancel() {
        waiting.clear()
        worker?.cancelDownload()
        worker = null
        status.value = status.value.copy(pending = emptySet(), current = "", stopped = true)
    }

    private fun requireFolder(song: Track? = null) {
        val old = status.value
        status.value = old.copy(needsFolder = true, pending = emptySet(), current = "",
            failures = old.failures + listOfNotNull(song) + waiting)
        waiting.clear()
    }

    suspend fun run(service: YouTubeDownloadService) {
        worker = service
        try {
            val tabs = PlaybackRoot.backend(service) as PlayerTabs
            val tree = withContext(Dispatchers.IO) { runCatching { SharedMusic.selected(service) }.getOrNull() }
            if (tree == null) {
                requireFolder()
                return
            }
            withContext(Dispatchers.IO) {
                File(service.noBackupFilesDir, "youtube-audio").listFiles()
                    ?.filter { it.extension == "part" }?.forEach { it.delete() }
            }
            while (waiting.isNotEmpty()) {
                currentCoroutineContext().ensureActive()
                val song = waiting.removeFirst()
                val id = requireNotNull(song.uri)
                status.value = status.value.copy(current = song.displayName, percent = -1)
                service.update(status.value)
                val local = try {
                    withContext(Dispatchers.IO) {
                        fetchAudio(service, tree, song, YouTubeAudio()) { percent ->
                            service.progress(percent)
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: FolderRequired) {
                    requireFolder(song)
                    return
                } catch (_: SecurityException) {
                    requireFolder(song)
                    return
                } catch (_: Exception) {
                    // A manual retry must request a fresh media URL.
                    null
                }
                currentCoroutineContext().ensureActive()
                if (local != null) tabs.downloaded(local)
                val current = status.value
                status.value = current.copy(pending = current.pending - id, current = "", done = current.done + 1,
                    failures = if (local == null) current.failures + song else current.failures)
            }
        } finally {
            if (worker === service) worker = null
        }
    }
}

private val transferHttp by lazy {
    OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .readTimeout(28, TimeUnit.SECONDS).callTimeout(12, TimeUnit.MINUTES).build()
}

internal fun copyAudio(input: InputStream, out: OutputStream, size: Long, progress: (Int) -> Unit): Long {
    val limit = 512L * 1024 * 1024
    if (size > limit || size == 0L) throw IOException()
    val buffer = ByteArray(65536)
    var written = 0L
    var percent = -1
    while (true) {
        val count = input.read(buffer)
        if (count < 0) break
        written += count
        if (written > limit || size > 0 && written > size) throw IOException()
        out.write(buffer, 0, count)
        val next = if (size > 0) (written * 100 / size).toInt() else -1
        if (percent != next) { percent = next; progress(percent) }
    }
    if (written == 0L || size > 0 && size != written) throw IOException()
    return written
}

private fun verifiedDuration(file: File): Long {
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(file.absolutePath)
        for (i in 0 until extractor.trackCount) {
            val format = extractor.getTrackFormat(i)
            if (format.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") != true) continue
            extractor.selectTrack(i)
            if (extractor.sampleTime < 0) continue
            return if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) / 1000 else 0L
        }
        throw IOException("No playable audio")
    } finally { extractor.release() }
}

private suspend fun fetchAudio(context: Context, tree: Uri, track: Track, audio: YouTubeAudio, progress: (Int) -> Unit): Track {
    val uri = requireNotNull(track.uri)
    require(track.youtubeRow())
    val id = uri.substringAfter(':')
    val folder = File(context.noBackupFilesDir, "youtube-audio").apply { mkdirs() }
    suspend fun publish(file: File, ext: String, duration: Long): Track {
        val local = track.copy(id = "offline:$id", durationMs = duration.takeIf { it > 0 } ?: track.durationMs,
            isStream = false, artworkUri = null)
        val target = SharedMusic.publish(context, tree, local, file, ext)
        return local.copy(uri = target.toString())
    }
    for (ext in listOf("webm", "m4a")) {
        val file = File(folder, "$id.$ext")
        if (file.isFile) runCatching { verifiedDuration(file) }.getOrNull()?.let { return publish(file, ext, it) }
    }
    val stream = audio.resolve(uri) ?: throw IOException()
    require(isAudioUrl(stream.url))
    val request = Request.Builder().url(stream.url).build()
    val call = transferHttp.newCall(request)
    val job = currentCoroutineContext().job
    val partial = File(folder, "$id.part")
    try {
        coroutineScope {
            val watch = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
                try { awaitCancellation() } finally { call.cancel() }
            }
            try {
                call.execute().use { response ->
                    if (response.code != 200) throw IOException()
                    val type = response.body.contentType()
                    if (type?.type != "audio" && type?.toString() != "application/octet-stream") throw IOException()
                    partial.writeFlushed { out ->
                        copyAudio(response.body.byteStream(), out, response.body.contentLength()) {
                            job.ensureActive()
                            progress(it)
                        }
                    }
                }
            } finally { watch.cancel() }
        }
        job.ensureActive()
        val duration = verifiedDuration(partial)
        val header = partial.inputStream().use { it.read() }
        return publish(partial, if (header == 0x1a) "webm" else "m4a", duration)
    } finally { partial.delete() }
}

internal class YouTubeDownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var running: Job? = null
    private var last = 0L
    private var latest = 0
    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.ytd_downloads), NotificationManager.IMPORTANCE_LOW))
    }

    private fun notification(s: DownloadState): Notification {
        val cancel = PendingIntent.getService(this, 2, Intent(this, javaClass).setAction(STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(getString(R.string.ytd_progress, (s.done + 1).coerceAtMost(s.total), s.total))
            .setContentText(s.current).setOngoing(true).setOnlyAlertOnce(true)
            .setProgress(100, s.percent.coerceAtLeast(0), s.percent < 0)
            .addAction(0, getString(R.string.action_cancel), cancel).build()
    }

    fun update(s: DownloadState) {
        last = SystemClock.elapsedRealtime()
        getSystemService(NotificationManager::class.java).notify(NOTICE, notification(s))
    }

    fun progress(percent: Int) {
        scope.launch {
            if (running?.isActive != true) return@launch
            val next = YouTubeDownloads.status.value.copy(percent = percent)
            YouTubeDownloads.status.value = next
            if (SystemClock.elapsedRealtime() - last > 750) update(next)
        }
    }

    fun cancelDownload() { running?.cancel() }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latest = startId
        if (intent?.action == STOP) {
            YouTubeDownloads.cancel()
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (running?.isActive == true) return START_NOT_STICKY
        val notice = notification(YouTubeDownloads.status.value)
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTICE, notice, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            else startForeground(NOTICE, notice)
        } catch (_: RuntimeException) {
            YouTubeDownloads.cancel()
            stopSelf(startId)
            return START_NOT_STICKY
        }
        val previous = running
        running = scope.launch(start = CoroutineStart.LAZY) {
            previous?.join()
            try { YouTubeDownloads.run(this@YouTubeDownloadService) }
            finally { if (running === coroutineContext.job) stopSelf(latest) }
        }
        running?.start()
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) { YouTubeDownloads.cancel(); stopSelf() }
    override fun onDestroy() { scope.cancel(); super.onDestroy() }

    private companion object {
        const val CHANNEL = "youtube-offline"
        const val NOTICE = 73
        const val STOP = "cancel-youtube-downloads"
    }
}
