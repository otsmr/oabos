package de.oabos.app

import android.content.Context
import android.net.ConnectivityManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.IOException
import java.io.File
import kotlin.math.roundToLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException

class AppController(private val context: Context, private val scope: CoroutineScope) {
    private val sessions = SessionStore(context)
    private val store = AppStore.get(context)
    private val network = context.getSystemService(ConnectivityManager::class.java)
    private var detailsJob: Job? = null
    private var durationJob: Job? = null
    private val queuedDurations = linkedSetOf<String>()
    private val requestedDurations = mutableSetOf<String>()
    private val inspectedMedia = mutableSetOf<File>()
    private var cachedDurations by mutableStateOf(emptyMap<String, Long>())
    private var feedSession = FeedSession()
    val downloads = Downloads(context)

    var account by mutableStateOf<Account?>(null)
        private set
    var feed by mutableStateOf<Feed?>(null)
        private set
    internal var feedRefresh by mutableStateOf<FeedRefresh?>(null)
        private set
    var newVideoIds by mutableStateOf(emptySet<String>())
        private set
    var history by mutableStateOf<Map<String, WatchEntry>>(emptyMap())
        private set
    var items by mutableStateOf<List<Download>>(emptyList())
        private set
    var profiles by mutableStateOf<JSONArray?>(null)
        private set
    var exploreVideos by mutableStateOf<List<Video>>(emptyList())
        private set
    var details by mutableStateOf("")
        private set
    var detailViews by mutableStateOf<Long?>(null)
        private set
    var playing by mutableStateOf<Video?>(null)
        private set
    private var playbackList by mutableStateOf<List<Video>>(emptyList())
    private var tvPlayback by mutableStateOf(false)
    private var playedVideos by mutableStateOf(emptySet<String>())
    var playbackFile by mutableStateOf<Download?>(null)
        private set
    var downloadsOnly by mutableStateOf(false)
        private set
    var restoring by mutableStateOf(true)
        private set
    var busy by mutableStateOf(true)
        private set
    var issue by mutableStateOf("")
        private set
    var expired by mutableStateOf(false)
        private set
    var parallelDownloads by mutableStateOf(downloads.parallelDownloads)
        private set
    var downloadQuality by mutableStateOf(downloads.downloadQuality)
        private set
    var sponsorBlockEnabled by mutableStateOf(SponsorBlock.enabled(context))
        private set

    suspend fun restore() {
        try {
            val saved = withContext(Dispatchers.IO) { sessions.load() }
            if (saved != null) {
                account = saved
                withContext(Dispatchers.IO) { loadLocal(saved.key) }.applyTo(this)
                ProgressSync.startPeriodic(context)
                SponsorBlockDownloadSync.request(context, saved.key)
                try {
                    refreshAccount(saved)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: SessionExpired) {
                    expired = true
                } catch (e: Exception) {
                    issue = if (feed == null) explanation(e) else "Showing your offline library."
                }
            }
        } finally {
            restoring = false
            busy = false
        }
    }

    fun authenticate(server: String, username: String, fields: Map<String, String>, success: () -> Unit) = task {
        val previous = account
        val (saved, fresh) = withContext(Dispatchers.IO) {
            val client = OabosClient(server)
            client.authenticate(fields + ("username" to username))
            val fresh = client.feed()
            val saved = Account(client.url, fresh.userId, username.trim(), client.sessionCookies())
            check(saved.cookies.isNotEmpty()) { "The server did not return a session cookie." }
            if (previous?.key != saved.key) {
                ProgressSync.stop(context)
                previous?.let { SponsorBlockDownloadSync.stop(context, it.key) }
            }
            val merged = merge(saved, fresh)
            store.saveFeed(saved.key, merged)
            store.applyProgress(saved.key, fresh.progress, merged.videos + merged.favorites + merged.queue)
            sessions.save(saved)
            saved to merged
        }
        if (previous?.key != saved.key) resetFeedSession()
        account = saved
        expired = false
        details = ""
        closePlayer()
        val added = withContext(Dispatchers.IO) { loadLocal(saved.key) }.applyTo(this, highlight = previous?.key == saved.key)
        ProgressSync.startPeriodic(context)
        ProgressSync.request(context)
        SponsorBlockDownloadSync.request(context, saved.key)
        success()
        refreshChannels(saved, fresh.staleChannels, false, added)
    }

    fun refresh(force: Boolean = false) = task {
        val saved = account ?: return@task
        refreshAccount(saved, force)
    }

    private suspend fun refreshAccount(saved: Account, force: Boolean = false) {
        feedRefresh = FeedRefresh()
        try {
            val (fresh, refreshed) = withContext(Dispatchers.IO) {
                val client = saved.client()
                val fresh = client.feed()
                if (fresh.userId != saved.userId) throw SessionExpired()
                val merged = merge(saved, fresh)
                store.saveFeed(saved.key, merged)
                val cookies = client.sessionCookies()
                val updated = if (cookies.isNotEmpty() && cookies != saved.cookies) saved.copy(cookies = cookies) else saved
                if (updated != saved) sessions.save(updated)
                merged to updated
            }
            account = refreshed
            expired = false
            val added = showFeed(fresh, highlight = feed != null)
            ProgressSync.request(context)
            refreshChannels(refreshed, if (force) fresh.channels.map(Channel::id) else fresh.staleChannels, force, added)
        } finally {
            if (feedRefresh?.running == true) feedRefresh = null
        }
    }

    private fun merge(account: Account, fresh: Feed): Feed {
        val cached = store.readFeed(account.key)
        val channels = fresh.channels.map(Channel::id).toSet()
        val older = cached?.videos.orEmpty().filter { it.channelId in channels || !fresh.modern }
        val completed = store.completedQueueItems(account.key)
        return fresh.copy(videos = sortVideos(fresh.videos + older),
            favorites = if (fresh.modern) fresh.favorites else cached?.favorites.orEmpty(),
            queue = (if (fresh.modern) fresh.queue else cached?.queue.orEmpty()).filterNot { it.id in completed })
    }

    private fun sortVideos(videos: List<Video>) = videos.distinctBy(Video::id)
        .sortedWith(compareByDescending<Video> { it.date }.thenByDescending { it.id })

    private suspend fun refreshChannels(saved: Account, ids: List<String>, force: Boolean, added: Int) {
        val current = feed ?: return
        val byId = current.channels.associateBy(Channel::id)
        val targets = if (current.modern) {
            ids.filter(String::isNotBlank).distinct().map { byId[it] ?: Channel(it, it) }
        } else emptyList()
        var progress = FeedRefresh(targets.map { ChannelRefresh(it) }, newVideos = added)
        feedRefresh = progress
        try {
            val pending = ArrayDeque(targets)
            val client = saved.client()
            coroutineScope {
                repeat(minOf(4, targets.size)) {
                    launch {
                        while (pending.isNotEmpty()) {
                            val channel = pending.removeFirst()
                            progress = progress.update(channel.id, ChannelRefreshState.UPDATING)
                            feedRefresh = progress
                            val (success, videos) = withContext(Dispatchers.IO) {
                                try {
                                    val fields = mapOf("id" to channel.id) + if (force) mapOf("force" to "1") else emptyMap()
                                    val result = client.api("channel_feed", fields)
                                    !result.optBoolean("failed") to client.videos(result)
                                } catch (e: SessionExpired) {
                                    throw e
                                } catch (_: IOException) {
                                    false to emptyList()
                                } catch (_: JSONException) {
                                    false to emptyList()
                                }
                            }
                            val latest = feed
                            val found = if (latest != null && videos.isNotEmpty()) {
                                showFeed(latest.copy(videos = sortVideos(videos + latest.videos)), highlight = true)
                            } else 0
                            val state = if (success) ChannelRefreshState.UPDATED else ChannelRefreshState.FAILED
                            progress = progress.update(channel.id, state, found)
                            feedRefresh = progress
                        }
                    }
                }
            }
            val latest = feed
            if (latest != current && latest != null) withContext(Dispatchers.IO) { store.saveFeed(saved.key, latest) }
            feedRefresh = progress.copy(running = false)
        } finally {
            if (feedRefresh?.running == true) feedRefresh = null
        }
    }

    internal fun dismissFeedRefresh() {
        if (feedRefresh?.running == false) feedRefresh = null
    }

    private fun showFeed(value: Feed?, highlight: Boolean): Int {
        val found = feedSession.observe(value?.videos.orEmpty(), highlight)
        if (found.isNotEmpty()) newVideoIds = newVideoIds + found
        feed = value
        return found.size
    }

    private fun resetFeedSession() {
        feedSession = FeedSession()
        newVideoIds = emptySet()
        feedRefresh = null
        durationJob?.cancel()
        durationJob = null
        queuedDurations.clear()
        requestedDurations.clear()
        inspectedMedia.clear()
        cachedDurations = emptyMap()
    }

    fun next() = task {
        val saved = account ?: return@task
        val current = feed ?: return@task
        val cursor = current.cursor ?: return@task
        val (videos, next) = withContext(Dispatchers.IO) { saved.client().next(current.channels, cursor) }
        setFeed(saved, current.copy(videos = sortVideos(current.videos + videos), cursor = next.takeUnless { it == cursor }))
    }

    fun favorite(video: Video) = task {
        if (video.localOnly) return@task
        val saved = account ?: return@task
        val current = feed ?: return@task
        val exists = current.favorites.any { it.id == video.id }
        if (current.modern) withContext(Dispatchers.IO) {
            val client = saved.client()
            if (exists) client.api("unstar", mapOf("id" to video.id))
            else client.api("star", mapOf(
                "id" to video.id, "title" to video.title, "channel" to video.channel,
                "channel_id" to video.channelId, "youtube_id" to video.youtubeId, "date" to video.date.toString(),
                "duration" to video.durationSeconds.takeIf { it > 0 }?.toString().orEmpty(),
                "views" to video.views?.toString().orEmpty(),
            ))
        }
        setFeed(saved, current.copy(favorites = if (exists) current.favorites.filterNot { it.id == video.id }
            else listOf(video) + current.favorites))
    }

    fun toggleQueue(video: Video) {
        if (video.localOnly) return
        val current = feed ?: return
        val list = if (current.queue.any { it.id == video.id }) current.queue.filterNot { it.id == video.id }
            else current.queue + video
        task {
            saveQueue(list)
            val saved = account ?: return@task
            withContext(Dispatchers.IO) { store.clearCompletedQueueItems(saved.key, setOf(video.id)) }
        }
    }

    fun approveTv(code: String, success: () -> Unit) = task {
        val saved = account ?: return@task
        withContext(Dispatchers.IO) { saved.client().approveTv(code) }
        success()
    }

    internal suspend fun refreshTvQueue() {
        val saved = account ?: return
        val videos = withContext(Dispatchers.IO) { saved.client().tvQueue() }
        if (account?.key == saved.key) feed?.let { setFeed(saved, it.copy(tvQueue = videos)) }
    }

    fun toggleTvQueue(video: Video) = task {
        if (video.localOnly) return@task
        val saved = account ?: return@task
        val current = feed ?: return@task
        val exists = current.tvQueue.any { it.id == video.id }
        withContext(Dispatchers.IO) {
            saved.client().api(if (exists) "tv_queue_remove" else "tv_queue_add", mapOf(
                "id" to video.id, "title" to video.title, "channel" to video.channel,
                "channel_id" to video.channelId, "youtube_id" to video.youtubeId,
                "date" to video.date.toString(), "duration" to video.durationSeconds.toString(),
                "views" to video.views?.toString().orEmpty(),
            ))
        }
        setFeed(saved, current.copy(tvQueue = if (exists) current.tvQueue.filterNot { it.id == video.id }
            else current.tvQueue + video))
    }

    fun setQueue(videos: List<Video>) = task { saveQueue(videos) }

    private suspend fun saveQueue(videos: List<Video>) {
        val saved = account ?: return
        val current = feed ?: return
        if (current.modern) withContext(Dispatchers.IO) {
            saved.client().api("save_watch_later", mapOf("items" to videos.videoJson().toString()))
        }
        setFeed(saved, current.copy(queue = videos))
    }

    fun subscribe(url: String) = mutate("add", mapOf("url" to url.trim()))

    fun unsubscribe(channel: Channel) = mutate("remove", mapOf("id" to channel.id))

    fun groups(groups: List<ChannelGroup>) = mutate(
        "save_groups", mapOf("groups" to JSONArray(groups.map(ChannelGroup::json)).toString()),
    )

    fun setPublic(enabled: Boolean) = task {
        val saved = account ?: return@task
        val current = feed ?: return@task
        withContext(Dispatchers.IO) {
            saved.client().api("save_settings", mapOf("public_subscriptions" to if (enabled) "1" else "0"))
        }
        setFeed(saved, current.copy(publicSubscriptions = enabled))
    }

    fun changePassword(current: String, password: String, confirm: String, success: () -> Unit) = task {
        val saved = account ?: return@task
        withContext(Dispatchers.IO) {
            saved.client().api("change_password", mapOf(
                "current_password" to current, "password" to password, "confirm_password" to confirm,
            ))
        }
        success()
    }

    fun removePasskey(passkey: AccountItem) = task {
        val saved = account ?: return@task
        val current = feed ?: return@task
        val passkeys = withContext(Dispatchers.IO) {
            saved.client().api("delete_passkey", mapOf("id" to passkey.id))
                .getJSONArray("passkeys").objects().map(AccountItem::read)
        }
        setFeed(saved, current.copy(passkeys = passkeys))
    }

    fun createResetLink(user: AccountItem, show: (String) -> Unit) = task {
        val saved = account ?: return@task
        show(withContext(Dispatchers.IO) { saved.client().createResetLink(user.id) })
    }

    private fun mutate(type: String, fields: Map<String, String>) = task {
        val saved = account ?: return@task
        withContext(Dispatchers.IO) { saved.client().api(type, fields) }
        refreshAccount(saved)
    }

    fun explore() = task {
        val saved = account ?: return@task
        profiles = withContext(Dispatchers.IO) {
            val found = saved.client().api("explore").optJSONArray("profiles") ?: JSONArray()
            store.saveProfiles(saved.key, found)
            found
        }
    }

    fun explore(channel: Channel) = task {
        val saved = account ?: return@task
        exploreVideos = withContext(Dispatchers.IO) { store.readChannel(saved.key, channel.youtubeId) }.orEmpty()
        exploreVideos = withContext(Dispatchers.IO) {
            val found = saved.client().channelVideos(channel)
            store.saveChannel(saved.key, channel.youtubeId, found)
            found
        }
    }

    fun playFrom(video: Video, videos: List<Video>) {
        tvPlayback = false
        downloadsOnly = video.localOnly
        playbackList = videos
        playedVideos = emptySet()
        openVideo(video, null)
    }

    fun playDownloaded(item: Download) {
        tvPlayback = false
        val key = account?.key ?: return
        if (downloads.media(key, item) == null) return
        val saved = items.filter { downloads.media(key, it) != null }.map(Download::video)
        playbackList = listOf(item.video) + videosAfter(item.video.id, saved)
        playedVideos = emptySet()
        downloadsOnly = true
        openVideo(item.video, item)
    }

    fun downloadedVideo(video: Video): Download? {
        val key = account?.key ?: return null
        val saved = items.filter { it.video.storageId == video.storageId && downloads.media(key, it) != null }
        return saved.firstOrNull { it.quality != Quality.AUDIO } ?: saved.firstOrNull()
    }

    internal fun videoDurationLabel(video: Video): String {
        if (video.durationSeconds > 0) return formatVideoDuration(video.durationSeconds)
        if (video.duration.isNotBlank()) return video.duration
        val position = history[video.storageId]?.let { it.local ?: it.remote }
        return formatVideoDuration(cachedDurations[video.storageId] ?: position?.duration?.roundToLong() ?: 0)
    }

    internal fun requestVideoDuration(video: Video, download: Download?) {
        if (videoDurationLabel(video).isNotBlank()) return
        val saved = account ?: return
        val file = download?.let { downloads.media(saved.key, it) }
        if (file == null) {
            if (!video.localOnly) queueVideoDuration(video.id)
        } else if (inspectedMedia.add(file)) {
            scope.launch {
                val seconds = withContext(Dispatchers.IO) { file.videoDurationSeconds() }
                if (account?.key != saved.key) return@launch
                if (seconds != null) saveVideoDurations(saved, mapOf(video.storageId to seconds))
                else if (!video.localOnly) queueVideoDuration(video.id)
            }
        }
    }

    private fun queueVideoDuration(id: String) {
        if (id in requestedDurations) return
        queuedDurations.add(id)
        loadQueuedVideoDurations()
    }

    internal fun loadQueuedVideoDurations() {
        val saved = account ?: return
        if (durationJob?.isActive == true || queuedDurations.isEmpty() || !canLoadVideoDurations()) return
        durationJob = scope.launch {
            delay(80)
            val client = saved.client()
            while (queuedDurations.isNotEmpty() && canLoadVideoDurations()) {
                val ids = queuedDurations.take(4)
                queuedDurations.removeAll(ids.toSet())
                requestedDurations.addAll(ids)
                val result = withContext(Dispatchers.IO) {
                    try {
                        client.videoDurations(ids)
                    } catch (_: IOException) {
                        emptyMap()
                    } catch (_: JSONException) {
                        emptyMap()
                    }
                }
                saveVideoDurations(saved, result)
            }
        }
    }

    private fun canLoadVideoDurations() = feed?.modern == true && !expired && network.activeNetwork != null

    private suspend fun saveVideoDurations(saved: Account, durations: Map<String, Long>) {
        if (durations.isEmpty() || account?.key != saved.key) return
        cachedDurations = cachedDurations + durations
        withContext(Dispatchers.IO) { runCatching { store.saveVideoDurations(saved.key, durations) } }
    }

    fun upcoming(video: Video): List<Video> {
        val queue = when {
            downloadsOnly -> emptyList()
            tvPlayback -> feed?.tvQueue.orEmpty()
            else -> feed?.queue.orEmpty()
        }
        return upcomingVideos(video.id, queue, playbackList).filter {
            it.id !in playedVideos && (!downloadsOnly || downloadedVideo(it) != null)
        }
    }

    fun playNext(video: Video) {
        val saved = downloadedVideo(video)
        if ((!downloadsOnly && !video.localOnly) || saved != null) openVideo(video, saved)
    }

    private fun openVideo(video: Video, file: Download?) {
        detailsJob?.cancel()
        if (video.localOnly) downloadsOnly = true
        playbackFile = file
        playing = video
        playedVideos = playedVideos + video.id
        details = ""
        detailViews = null
        val saved = account ?: return
        detailsJob = scope.launch {
            val cached = withContext(Dispatchers.IO) { store.videoDetails(saved.key, video.storageId) }
            details = cached?.description.orEmpty()
            detailViews = video.views ?: cached?.views
            if (video.localOnly || details.isNotBlank() || network.activeNetwork == null || feed?.modern != true ||
                (video.channelId.isBlank() && video.youtubeId.isBlank())) return@launch
            val fresh = withContext(Dispatchers.IO) {
                runCatching { saved.client().videoDetails(video) }.getOrNull()?.let {
                    store.saveVideoDetails(saved.key, video.id, it)
                }
            }
            if (fresh != null) {
                details = fresh.description
                detailViews = fresh.views
            }
        }
    }

    fun closePlayer() {
        detailsJob?.cancel()
        playing = null
        playbackFile = null
        playbackList = emptyList()
        playedVideos = emptySet()
        downloadsOnly = false
        tvPlayback = false
        details = ""
        detailViews = null
    }

    fun ended(video: Video) {
        if (playing?.storageId != video.storageId) return
        val saved = account ?: return
        val next = upcoming(video).firstOrNull()
        val current = feed
        if (tvPlayback) {
            scope.launch {
                try {
                    withContext(Dispatchers.IO) { saved.client().api("tv_queue_remove", mapOf("id" to video.id)) }
                    refreshTvQueue()
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { issue = explanation(e) }
            }
            if (next != null) playNext(next) else closePlayer()
            return
        }
        if (!downloadsOnly && !video.localOnly && current != null && current.queue.any { it.id == video.id }) {
            store.completeQueueItem(saved.key, video.id)
            feed = current.copy(queue = current.queue.filterNot { it.id == video.id })
            ProgressSync.request(context)
        }
        next?.let(::playNext)
    }

    fun playOnTv(video: Video) {
        playFrom(video, feed?.tvQueue.orEmpty())
        tvPlayback = true
    }

    fun record(video: Video, seconds: Double, duration: Double, sync: Boolean) {
        val saved = account ?: return
        val entry = store.record(saved.key, video, seconds, duration)
        history = history + (video.storageId to entry)
        if (sync && !video.localOnly) ProgressSync.request(context)
    }

    fun queueDownloads(videos: List<Video>, onQueued: (Int) -> Unit) {
        val quality = downloadQuality
        changeDownloads(onQueued) { downloads.queue(it, videos, quality) }
    }

    fun retryDownload(item: Download) = changeDownloads { downloads.retryNow(it, item) }

    fun cancelDownload(item: Download) = changeDownloads { downloads.cancel(it, item) }

    fun removeDownload(item: Download) = changeDownloads { downloads.remove(it, item) }

    private fun <T> changeDownloads(onSuccess: (T) -> Unit = {}, change: (String) -> T) {
        val saved = account ?: return
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) { change(saved.key) }
                if (account?.key == saved.key) onSuccess(result)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (account?.key == saved.key) issue = explanation(e)
            }
            updateLocal()
        }
    }

    fun setParallelLimit(value: Int) {
        downloads.setParallelDownloads(value)
        parallelDownloads = downloads.parallelDownloads
    }

    fun updateDownloadQuality(quality: Quality) {
        downloads.saveDownloadQuality(quality)
        downloadQuality = quality
    }

    fun updateSponsorBlock(enabled: Boolean) {
        SponsorBlock.setEnabled(context, enabled)
        sponsorBlockEnabled = enabled
        val key = account?.key ?: return
        if (enabled) SponsorBlockDownloadSync.request(context, key) else SponsorBlockDownloadSync.stop(context, key)
    }

    suspend fun updateLocal() {
        val saved = account ?: return
        val (freshHistory, freshItems) = withContext(Dispatchers.IO) {
            store.watchHistory(saved.key) to store.downloads(saved.key)
        }
        if (account?.key != saved.key) return
        history = freshHistory + history.filter { (id, entry) -> entry.revision > (freshHistory[id]?.revision ?: -1) }
        items = freshItems
    }

    fun signOut() = task {
        val saved = account ?: return@task
        withContext(Dispatchers.IO) {
            sessions.clear()
            ProgressSync.stop(context)
            SponsorBlockDownloadSync.stop(context, saved.key)
        }
        account = null
        feed = null
        resetFeedSession()
        history = emptyMap()
        items = emptyList()
        profiles = null
        exploreVideos = emptyList()
        expired = false
        closePlayer()
        scope.launch(Dispatchers.IO) { runCatching { saved.client().logout() } }
    }

    fun dismissIssue() {
        issue = ""
    }

    private suspend fun setFeed(account: Account, value: Feed) {
        withContext(Dispatchers.IO) { store.saveFeed(account.key, value) }
        showFeed(value, highlight = false)
    }

    private fun task(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        issue = ""
        scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: SessionExpired) {
                expired = account != null
                issue = e.message.orEmpty()
            } catch (e: Exception) {
                issue = explanation(e)
            } finally {
                busy = false
            }
        }
    }

    private fun explanation(e: Exception) =
        if (e is java.net.UnknownHostException || e is java.net.ConnectException || e is java.net.SocketTimeoutException) {
            "The OAbos server is unreachable. Check your connection."
        } else {
            e.message?.take(220) ?: "OAbos could not complete the request."
        }

    private data class Local(
        val feed: Feed?, val history: Map<String, WatchEntry>, val items: List<Download>,
        val profiles: JSONArray?, val durations: Map<String, Long>,
    ) {
        fun applyTo(app: AppController, highlight: Boolean = false): Int {
            app.history = history
            app.items = items
            app.profiles = profiles
            app.cachedDurations = durations + app.cachedDurations
            return app.showFeed(feed, highlight)
        }
    }

    private fun loadLocal(key: String): Local {
        downloads.recoverFailed(key)
        return Local(store.readFeed(key), store.watchHistory(key), store.downloads(key), store.readProfiles(key), store.videoDurations(key))
    }
}
