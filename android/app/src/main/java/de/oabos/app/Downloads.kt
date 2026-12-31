package de.oabos.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.util.AtomicFile
import androidx.core.app.NotificationCompat
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File
import java.net.Inet4Address
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

enum class Quality(val label: String, val height: Int) {
    STANDARD("Up to 720p", 720), HIGH("Up to 1080p", 1080), AUDIO("Audio only", 0),
}

enum class DownloadState { QUEUED, RUNNING, READY, FAILED, CANCELED }

internal val parallelDownloadRange = 1..4

internal val DownloadState.active: Boolean get() = this == DownloadState.QUEUED || this == DownloadState.RUNNING

data class Download(
    val video: Video,
    val quality: Quality,
    val job: String,
    val state: DownloadState,
    val created: Long,
    val progress: Int = 0,
    val error: String = "",
    val file: String = "",
    val thumbnail: String = "",
    val transfer: TransferProgress? = null,
) {
    val id: String get() = "${video.storageId}-${quality.name}"

    fun json() = JSONObject().put("video", video.json()).put("quality", quality.name).put("job", job)
        .put("state", state.name).put("created", created).put("progress", progress)
        .put("error", error).put("file", file).put("thumbnail", thumbnail).put("transfer", transfer?.json())

    companion object {
        fun read(value: JSONObject) = Download(
            Video.read(value.getJSONObject("video")), Quality.valueOf(value.getString("quality")),
            value.getString("job"), DownloadState.valueOf(value.getString("state")), value.getLong("created"),
            value.optInt("progress"), value.optString("error"), value.optString("file"), value.optString("thumbnail"),
            value.optJSONObject("transfer")?.let(TransferProgress::read),
        )
    }
}

class Downloads(private val context: Context) {
    private val store = AppStore.get(context)
    private val manager = WorkManager.getInstance(context)

    private val settings = context.getSharedPreferences("download-settings", Context.MODE_PRIVATE)
    val parallelDownloads: Int get() = settings.getInt("parallel", 1).coerceIn(parallelDownloadRange)
    val downloadQuality: Quality
        get() {
            val saved = settings.getString("quality", null)
            return Quality.entries.firstOrNull { it.name == saved } ?: Quality.STANDARD
        }

    fun saveDownloadQuality(quality: Quality) {
        settings.edit().putString("quality", quality.name).apply()
    }

    fun setParallelDownloads(value: Int) = synchronized(Downloads::class.java) {
        val limit = value.coerceIn(parallelDownloadRange)
        settings.edit().putInt("parallel", limit).apply()
        slots().setLimit(limit)
    }

    internal fun slots(): DownloadSlots = synchronized(Downloads::class.java) {
        sharedSlots ?: DownloadSlots(parallelDownloads).also { sharedSlots = it }
    }

    fun queue(account: String, videos: List<Video>, quality: Quality) = synchronized(store) {
        var queued = 0
        for (video in videos.distinctBy(Video::storageId)) {
            val item = Download(video, quality, UUID.randomUUID().toString(), DownloadState.QUEUED,
                System.currentTimeMillis())
            val previous = store.download(account, item.id)
            if (previous == null || previous.state == DownloadState.FAILED || previous.state == DownloadState.CANCELED) {
                schedule(account, item, previous)
                queued++
            }
        }
        queued
    }

    fun recoverFailed(account: String) = synchronized(store) {
        store.downloads(account).filter { it.state == DownloadState.FAILED }.forEach { item ->
            runCatching { schedule(account, item.copy(state = DownloadState.QUEUED, error = ""), item) }
        }
    }

    fun retryNow(account: String, item: Download) = synchronized(store) {
        val current = store.download(account, item.id)?.takeIf { it.job == item.job } ?: return@synchronized
        if (media(account, current) != null) return@synchronized
        val next = Download(current.video, current.quality, UUID.randomUUID().toString(),
            DownloadState.QUEUED, current.created)
        schedule(account, next, current)
    }

    private fun schedule(account: String, item: Download, previous: Download?) {
        store.saveDownload(account, item)
        val request = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setConstraints(downloadConstraints())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .setInputData(workDataOf("account" to account, "item" to item.id, "job" to item.job))
            .build()
        try {
            manager.enqueueUniqueWork(workName(account, item.id), ExistingWorkPolicy.REPLACE, request).result.get()
        } catch (e: Exception) {
            store.saveDownload(account, previous ?: item.copy(
                state = DownloadState.FAILED, error = "Could not schedule this download.",
            ))
            throw e
        }
        previous?.takeIf { it.job != item.job }?.let { directory(account, it).deleteRecursively() }
    }

    fun cancel(account: String, item: Download) = synchronized(store) {
        val current = store.download(account, item.id)
            ?.takeIf { it.job == item.job && it.state.active } ?: return@synchronized
        store.saveDownload(account, Download(current.video, current.quality, UUID.randomUUID().toString(),
            DownloadState.CANCELED, current.created))
        manager.cancelUniqueWork(workName(account, item.id))
        directory(account, current).deleteRecursively()
    }

    fun remove(account: String, item: Download) = synchronized(store) {
        val current = store.download(account, item.id)?.takeIf { it.job == item.job } ?: return@synchronized
        store.removeDownload(account, item.id)
        manager.cancelUniqueWork(workName(account, item.id))
        directory(account, current).deleteRecursively()
    }

    fun media(account: String, item: Download): File? = File(directory(account, item), item.file)
        .takeIf { item.state == DownloadState.READY && item.file.isNotBlank() && it.isFile }

    fun preview(account: String, item: Download): File? = File(directory(account, item), item.thumbnail)
        .takeIf { item.thumbnail.isNotBlank() && it.isFile }

    fun directory(account: String, item: Download) =
        File(context.filesDir, "downloads/$account/${item.job}")

    private fun workName(account: String, id: String) = "oabos-download-$account-$id"

    companion object {
        private var sharedSlots: DownloadSlots? = null
    }
}

class DownloadWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    private val store = AppStore.get(context)
    private val downloads = Downloads(context)
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val account = inputData.getString("account") ?: return@withContext Result.failure()
        val itemId = inputData.getString("item") ?: return@withContext Result.failure()
        val job = inputData.getString("job") ?: return@withContext Result.failure()
        val requested = store.download(account, itemId)?.takeIf { it.job == job && it.state.active }
            ?: return@withContext Result.success()
        if (requested.state == DownloadState.RUNNING && !update(account, requested) {
                it.copy(state = DownloadState.QUEUED, progress = 0, transfer = null)
            }) return@withContext Result.success()
        downloads.slots().use {
            val item = store.download(account, itemId)?.takeIf { it.job == job && it.state.active }
                ?: return@use Result.success()
            val dir = downloads.directory(account, item)
            try {
                connectivity.onWifi { wifi ->
                    setForeground(foreground(item, null))
                    if (!update(account, item) {
                            it.copy(state = DownloadState.RUNNING, progress = 0, error = "",
                                transfer = TransferProgress(TransferStage.PREPARING))
                        }) return@onWifi Result.success()
                    val file = download(account, item, dir, wifi)
                    val preview = runInterruptible { fetchThumbnail(item.video, dir, wifi) }
                    val metadataFile = File(dir, "metadata.json")
                    val metadata = if (item.video.localOnly) runCatching { JSONObject(metadataFile.readText()) }.getOrNull() else null
                    val video = metadata?.let(item.video::withDownloadMetadata) ?: item.video
                    metadataFile.delete()
                    currentCoroutineContext().ensureActive()
                    if (metadata != null) runCatching {
                        store.saveVideoDetails(account, video.storageId, VideoDetails.read(metadata))
                    }
                    val saved = update(account, item) {
                        it.copy(video = video, state = DownloadState.READY, progress = 100, file = file.name,
                            thumbnail = preview?.name.orEmpty(), transfer = null)
                    }
                    if (saved) {
                        if (video.synced) {
                            val details = runInterruptible { cacheVideoDetails(account, video) }
                            if (details?.views != null) update(account, item) { it.copy(video = it.video.copy(views = details.views)) }
                        }
                        if (video.talk == null && SponsorBlock.enabled(applicationContext)) {
                            val cached = runInterruptible { SponsorBlock.cacheDownload(store, account, item.video.id) }
                            if (!cached) SponsorBlockDownloadSync.request(applicationContext, account)
                        }
                    } else {
                        dir.deleteRecursively()
                    }
                    Result.success()
                }
            } catch (_: WifiUnavailable) {
                retry(account, item, dir, "")
            } catch (e: CancellationException) {
                retry(account, item, dir, "")
                throw e
            } catch (e: Exception) {
                val error = e.message.orEmpty().lineSequence().firstOrNull { it.startsWith("ERROR:") }
                    ?.removePrefix("ERROR:")?.trim()?.take(220)
                retry(account, item, dir, error ?: "The last download attempt failed.")
            }
        }
    }

    private fun retry(account: String, item: Download, dir: File, error: String): Result {
        val current = synchronized(store) {
            store.download(account, item.id)?.takeIf { it.job == item.job }?.also {
                if (it.state.active) {
                    store.saveDownload(account, it.copy(state = DownloadState.QUEUED, error = error, transfer = null))
                }
            }
        }
        if (current == null) dir.deleteRecursively()
        return if (current?.state?.active == true) Result.retry() else Result.success()
    }

    private suspend fun download(account: String, item: Download, dir: File, wifi: Network): File = runInterruptible {
        val engine = YoutubeDL.getInstance()
        check(dir.mkdirs() || dir.isDirectory) { "Could not create download storage." }
        prepareExtractor(applicationContext, engine)
        val addresses = connectivity.getLinkProperties(wifi)?.linkAddresses.orEmpty()
            .map { it.address }.filterNot { it.isLinkLocalAddress || it.isLoopbackAddress }
        val sourceAddress = (addresses.firstOrNull { it is Inet4Address } ?: addresses.firstOrNull())?.hostAddress
            ?: throw WifiUnavailable()
        val recording = item.video.talk?.let { talk ->
            val event = CccClient.event(item.video.id, client(wifi))
            store.saveVideoDetails(account, item.video.storageId, event.details)
            event.recordings.pick(item.quality, talk.language) ?: error("ERROR: media.ccc.de has no recording of this talk.")
        }
        val request = YoutubeDLRequest(recording?.url ?: "https://www.youtube.com/watch?v=${item.video.id}")
            .addOption("--no-playlist")
            .addOption("--continue")
            .addOption("--source-address", sourceAddress)
            .addOption("--newline")
            .addOption("--progress")
            .addOption("--progress-delta", 0.75)
            .addOption("--progress-template", TransferProgress.TEMPLATE)
            .addOption("--progress-template", TransferProgress.POSTPROCESS_TEMPLATE)
            .addOption("--socket-timeout", 25)
            .addOption("--retries", 3)
            .addOption("--fragment-retries", 3)
            .addOption("-o", File(dir, "media.%(ext)s").absolutePath)
        if (item.video.localOnly) {
            val metadata = File(dir, "metadata.json")
            metadata.delete()
            request.addCommands(listOf("--print-to-file", downloadMetadataTemplate, metadata.absolutePath))
                .addOption("--no-simulate")
        }
        if (item.quality == Quality.AUDIO && recording?.audio != true) {
            request.addOption("-x").addOption("--audio-format", "m4a")
        } else if (recording == null) {
            val height = item.quality.height
            request.addOption("-f", "bv[height<=$height][vcodec^=avc1]+ba[ext=m4a]/b[height<=$height][ext=mp4]/b[height<=$height]")
                .addOption("--merge-output-format", "mp4")
        }
        var last: TransferProgress? = null
        if (connectivity.activeWifi() != wifi) throw WifiUnavailable()
        engine.execute(request, processId = item.job, redirectErrorStream = false) { _, _, line ->
            val transfer = TransferProgress.parse(line)
            if (transfer != null && transfer != last && !isStopped) {
                last = transfer
                if (update(account, item) { it.copy(progress = transfer.percent ?: 0, transfer = transfer) }) {
                    notifications.notify(notificationId(item), foreground(item, transfer.percent).notification)
                }
            }
        }
        dir.listFiles()?.singleOrNull {
            it.nameWithoutExtension == "media" && it.extension in mediaExtensions && it.length() > 0
        } ?: error("The download finished without a playable file.")
    }

    private fun update(account: String, item: Download, change: (Download) -> Download): Boolean =
        store.updateDownload(account, item.id) { if (it.job == item.job) change(it) else it }?.job == item.job

    private fun foreground(item: Download, progress: Int?): ForegroundInfo {
        notifications.createNotificationChannel(NotificationChannel(
            "oabos-downloads", "Video downloads", NotificationManager.IMPORTANCE_LOW,
        ))
        val notification = NotificationCompat.Builder(applicationContext, "oabos-downloads")
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(item.video.title)
            .setContentText("Downloading in OAbos")
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setProgress(100, progress ?: 0, progress == null)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(notificationId(item), notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(notificationId(item), notification)
        }
    }

    private fun notificationId(item: Download) = item.job.hashCode() and Int.MAX_VALUE

    private fun cacheVideoDetails(account: String, video: Video): VideoDetails? {
        if (video.channelId.isBlank() && video.youtubeId.isBlank()) return null
        val session = SessionStore(applicationContext).load()?.takeIf { it.key == account } ?: return null
        return runCatching { session.client().videoDetails(video) }.getOrNull()?.let {
            store.saveVideoDetails(account, video.id, it)
        }
    }

    private fun client(wifi: Network) = http.newBuilder().socketFactory(wifi.socketFactory).dns(object : Dns {
        override fun lookup(hostname: String) = wifi.getAllByName(hostname).toList()
    }).build()

    private fun fetchThumbnail(video: Video, dir: File, wifi: Network): File? = runCatching {
        val url = if (video.talk != null) video.thumbnail else "https://i.ytimg.com/vi/${video.id}/hqdefault.jpg"
        val file = File(dir, "thumbnail.jpg")
        client(wifi).newCall(Request.Builder().url(url).build()).execute().use { response ->
            if (!response.isSuccessful) return null
            val body = response.body ?: return null
            if (body.contentLength() !in 1..2_000_000) return null
            body.byteStream().use { input -> file.outputStream().use { input.copyTo(it) } }
        }
        file
    }.getOrNull().also { if (it == null) File(dir, "thumbnail.jpg").delete() }

    companion object {
        private val mediaExtensions = setOf("mp4", "m4a", "webm", "mkv", "mp3", "opus", "ogg", "oga", "ogv")
        private val http = OkHttpClient()
        private var extractorReady = false

        @Synchronized
        private fun prepareExtractor(context: Context, engine: YoutubeDL) {
            if (extractorReady) return
            val dir = File(context.noBackupFilesDir, "${YoutubeDL.baseName}/${YoutubeDL.ytdlpDirName}")
            check(dir.mkdirs() || dir.isDirectory) { "Could not initialize the download engine." }
            val target = File(dir, YoutubeDL.ytdlpBin)
            val payload = context.resources.openRawResource(R.raw.ytdlp).use { it.readBytes() }
            val digest = MessageDigest.getInstance("SHA-256")
            if (!target.isFile || !digest.digest(payload).contentEquals(digest.digest(target.readBytes()))) {
                val atomic = AtomicFile(target)
                val output = atomic.startWrite()
                try {
                    output.write(payload)
                    atomic.finishWrite(output)
                } catch (e: Exception) {
                    atomic.failWrite(output)
                    throw e
                }
            }
            engine.init(context)
            FFmpeg.getInstance().init(context)
            extractorReady = true
        }
    }
}
