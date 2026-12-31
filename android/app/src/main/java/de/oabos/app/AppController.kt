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
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException

class AppController(
    private val context: Context, private val scope: CoroutineScope, private val television: Boolean = false,
) {
    private val sessions = SessionStore(context)
    private val store = AppStore.get(context)
    private val network = context.getSystemService(ConnectivityManager::class.java)
    private val progressWrites = Mutex()
    private var detailsJob: Job? = null
    private var channelJob: Job? = null
    private var durationJob: Job? = null
    private val queuedDurations = linkedSetOf<String>()
    private val requestedDurations = mutableSetOf<String>()
    private val inspectedMedia = mutableSetOf<File>()
    private var cachedDurations by mutableStateOf(emptyMap<String, Long>())
    private var feedSession = FeedSession()
    val downloads = Downloads(context)
    val ccc = CccLibrary(context, scope)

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
    var exploreFeed by mutableStateOf<List<Video>>(emptyList())
        private set
    var exploreCursor by mutableStateOf<Cursor?>(null)
        private set
    var exploreVideos by mutableStateOf<List<Video>>(emptyList())
        private set
    var details by mutableStateOf("")
        private set
    var detailViews by mutableStateOf<Long?>(null)
        private set
    var playing by mutableStateOf<Video?>(null)
        private set
    /** Address of the recording while a talk from media.ccc.de plays without a download. */
    var stream by mutableStateOf<String?>(null)
        private set
    var streamIssue by mutableStateOf("")
        private set
    private var playbackList by mutableStateOf<List<Video>>(emptyList())
    private enum class PlaybackQueue { AUTOPLAY, TV_WATCH_LIST, NONE }
    private var playbackQueue by mutableStateOf(PlaybackQueue.NONE)
    private val activeQueue: List<Video> get() = when (playbackQueue) {
        PlaybackQueue.AUTOPLAY -> feed?.queue.orEmpty()
        PlaybackQueue.TV_WATCH_LIST -> feed?.tvQueue.orEmpty()
        PlaybackQueue.NONE -> emptyList()
    }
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
            store.applyWatched(saved.key, fresh.watched, merged.videos + merged.favorites + merged.queue + merged.tvQueue)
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
                store.applyWatched(saved.key, fresh.watched, merged.videos + merged.favorites + merged.queue + merged.tvQueue)
                val cookies = client.sessionCookies()
                val updated = if (cookies.isNotEmpty() && cookies != saved.cookies) saved.copy(cookies = cookies) else saved
                if (updated != saved) sessions.save(updated)
                merged to updated
            }
            account = refreshed
            expired = false
            updateLocal()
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
        val found = feedSession.observe(value?.videos.orEmpty(), highlight).filterNot { history[it]?.watched == true }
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

    fun favorite(video: Video) = setFavorites(listOf(video), null)

    fun setFavorites(videos: List<Video>, add: Boolean?) = changeVideoList(
        videos, add, Feed::favorites, { current, list -> current.copy(favorites = list) },
        { client, current, video, enabled ->
            if (current.modern) client.api(if (enabled) "star" else "unstar", videoFields(video))
        },
        prepend = true, accepts = { !it.localOnly },
    )

    fun toggleQueue(video: Video) = setQueued(listOf(video), null)

    fun setQueued(videos: List<Video>, add: Boolean?) = task {
        val saved = account ?: return@task
        val current = feed ?: return@task
        val candidates = videos.filter(Video::synced).distinctBy(Video::id)
        val queued = current.queue.map(Video::id).toSet()
        val added = candidates.filter { it.id !in queued && add != false }
        val removed = candidates.filter { it.id in queued && add != true }.map(Video::id).toSet()
        if (added.isEmpty() && removed.isEmpty()) return@task
        val updated = current.queue.filterNot { it.id in removed } + added
        check(updated.size <= 500) { "Autoplay can hold up to 500 videos." }
        saveQueue(updated)
        withContext(Dispatchers.IO) { store.clearCompletedQueueItems(saved.key, added.map(Video::id).toSet()) }
    }

    fun approveTv(code: String, success: () -> Unit) = task {
        val saved = account ?: return@task
        withContext(Dispatchers.IO) { saved.client().approveTv(code) }
        success()
    }

    internal suspend fun refreshTvQueue() {
        val saved = account ?: return
        val videos = withContext(Dispatchers.IO) { saved.client().tvQueue() }
        val current = feed ?: return
        if (account?.key == saved.key && current.tvQueue != videos) setFeed(saved, current.copy(tvQueue = videos))
    }

    fun toggleTvQueue(video: Video) = setTvQueue(listOf(video), null)

    fun setTvQueue(videos: List<Video>, add: Boolean?) = changeVideoList(
        videos, add, Feed::tvQueue, { current, list -> current.copy(tvQueue = list) },
        { client, _, video, enabled ->
            client.api(if (enabled) "tv_queue_add" else "tv_queue_remove", videoFields(video))
        },
    )

    private fun changeVideoList(
        videos: List<Video>, add: Boolean?, getList: (Feed) -> List<Video>, replace: (Feed, List<Video>) -> Feed,
        send: (OabosClient, Feed, Video, Boolean) -> Unit, prepend: Boolean = false,
        accepts: (Video) -> Boolean = Video::synced,
    ) = task {
        val saved = account ?: return@task
        val current = feed ?: return@task
        val initial = getList(current)
        val existing = initial.map(Video::id).toSet()
        val client = saved.client()
        val changes = mutableListOf<Pair<Video, Boolean>>()
        try {
            for (video in videos.filter(accepts).distinctBy(Video::id)) {
                val exists = video.id in existing
                val enabled = add ?: !exists
                if (enabled == exists) continue
                withContext(Dispatchers.IO) { send(client, current, video, enabled) }
                changes += video to enabled
            }
        } finally {
            val latest = feed
            if (changes.isNotEmpty() && account?.key == saved.key && latest != null) {
                val changed = changes.map { it.first.id }.toSet()
                val keep = getList(latest).filterNot { it.id in changed }
                val additions = changes.filter { it.second }.map { it.first }
                setFeed(saved, replace(latest, if (prepend) additions.reversed() + keep else keep + additions))
            }
        }
    }

    private fun videoFields(video: Video) = mapOf(
        "id" to video.id, "title" to video.title, "channel" to video.channel,
        "channel_id" to video.channelId, "youtube_id" to video.youtubeId, "date" to video.date.toString(),
        "duration" to video.durationSeconds.toString(), "views" to video.views?.toString().orEmpty(),
    ) + video.talk?.let { mapOf("talk" to it.json().toString(), "thumbnail" to video.thumbnail) }.orEmpty()

    fun setQueue(videos: List<Video>) = task { saveQueue(videos) }

    private suspend fun saveQueue(videos: List<Video>) {
        val saved = account ?: return
        val current = feed ?: return
        if (current.modern) withContext(Dispatchers.IO) {
            saved.client().api("save_watch_later", mapOf("items" to videos.videoJson().toString()))
        }
        val latest = feed ?: current
        val completedDuringSave = current.queue.map(Video::id).toSet() - latest.queue.map(Video::id).toSet()
        setFeed(saved, latest.copy(queue = videos.filterNot { it.id in completedDuringSave }))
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

    fun explore() = loadExplore(null)

    fun moreExplore() {
        exploreCursor?.let(::loadExplore)
    }

    private fun loadExplore(before: Cursor?) = task {
        val saved = account ?: return@task
        val fields = mutableMapOf("feed" to "1")
        if (before != null) {
            fields["before_date"] = before.date.toString()
            fields["before_id"] = before.id
        }
        val previous = if (before == null) emptyList() else exploreFeed
        val (response, videos) = withContext(Dispatchers.IO) {
            val client = saved.client()
            val result = client.api("explore", fields)
            val page = client.videos(result)
            if (before == null) {
                result.optJSONArray("profiles")?.let { store.saveProfiles(saved.key, it) }
                store.saveExploreFeed(saved.key, page)
            }
            result to sortVideos(previous + page)
        }
        if (account?.key != saved.key) return@task
        if (before == null) profiles = response.optJSONArray("profiles")
        exploreFeed = videos
        exploreCursor = Cursor.read(response.optJSONObject("cursor")).takeUnless { it == before }
    }

    fun explore(channel: Channel) {
        val saved = account ?: return
        channelJob?.cancel()
        val subscribedVideos = feed?.videos.orEmpty().filter {
            (channel.id.isNotBlank() && it.channelId == channel.id) || it.youtubeId == channel.youtubeId
        }
        exploreVideos = subscribedVideos
        channelJob = scope.launch {
            val cached = withContext(Dispatchers.IO) { store.readChannel(saved.key, channel.youtubeId) }.orEmpty()
            exploreVideos = sortVideos(cached + subscribedVideos)
            if (network.activeNetwork == null || expired) return@launch
            try {
                val found = withContext(Dispatchers.IO) {
                    saved.client().channelVideos(channel).also { store.saveChannel(saved.key, channel.youtubeId, it) }
                }
                exploreVideos = sortVideos(found + subscribedVideos)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e is SessionExpired) expired = true
                issue = explanation(e)
            }
        }
    }

    fun playFrom(video: Video, videos: List<Video>, autoplay: Boolean = !television) {
        playbackQueue = if (autoplay) PlaybackQueue.AUTOPLAY else PlaybackQueue.NONE
        downloadsOnly = video.localOnly
        playbackList = videos
        playedVideos = emptySet()
        openVideo(video, null)
    }

    fun playDownloaded(item: Download) {
        playbackQueue = PlaybackQueue.AUTOPLAY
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
            if (video.synced) queueVideoDuration(video.id)
        } else if (inspectedMedia.add(file)) {
            scope.launch {
                val seconds = withContext(Dispatchers.IO) { file.videoDurationSeconds() }
                if (account?.key != saved.key) return@launch
                if (seconds != null) saveVideoDurations(saved, mapOf(video.storageId to seconds))
                else if (video.synced) queueVideoDuration(video.id)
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
        val queue = activeQueue
        return upcomingVideos(video.id, queue, playbackList).filter {
            it.id !in playedVideos && (!downloadsOnly || downloadedVideo(it) != null) &&
                (television || it in queue || !isWatched(it) || downloadsOnly)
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
        stream = null
        streamIssue = ""
        val saved = account ?: return
        if (video.talk != null) {
            openTalk(saved, video, video.talk)
            return
        }
        if (television) return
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

    private fun openTalk(saved: Account, video: Video, talk: Talk) {
        detailsJob = scope.launch {
            val cached = withContext(Dispatchers.IO) { store.videoDetails(saved.key, video.storageId) }
            details = cached?.description.orEmpty()
            detailViews = video.views ?: cached?.views
            val downloaded = downloadedVideo(video) != null
            if (downloaded && details.isNotBlank()) return@launch
            if (network.activeNetwork == null) {
                streamIssue = "Connect to the internet and open this talk again."
                return@launch
            }
            val event = withContext(Dispatchers.IO) {
                runCatching {
                    CccClient.event(video.id).also { store.saveVideoDetails(saved.key, video.storageId, it.details) }
                }.getOrNull()
            }
            ensureActive()
            if (event == null) {
                streamIssue = "media.ccc.de is unreachable. Check your connection."
                return@launch
            }
            details = event.details.description
            detailViews = event.details.views ?: detailViews
            stream = event.recordings.pick(Quality.HIGH, talk.language)?.url
            if (stream == null) streamIssue = "media.ccc.de has no playable recording of this talk."
        }
    }

    fun closePlayer() {
        detailsJob?.cancel()
        playing = null
        playbackFile = null
        playbackList = emptyList()
        playedVideos = emptySet()
        downloadsOnly = false
        playbackQueue = PlaybackQueue.NONE
        details = ""
        detailViews = null
        stream = null
        streamIssue = ""
    }

    fun ended(video: Video) {
        if (playing?.storageId != video.storageId) return
        val saved = account ?: return
        markWatched(listOf(video))
        val current = feed
        val queue = activeQueue
        val next = videosAfter(video.id, queue).firstOrNull {
            it.id !in playedVideos && (downloadedVideo(it) != null || (!downloadsOnly && network.activeNetwork != null))
        }
        if (playbackQueue == PlaybackQueue.TV_WATCH_LIST) {
            scope.launch {
                try {
                    withContext(Dispatchers.IO) { saved.client().api("tv_queue_remove", mapOf("id" to video.id)) }
                    refreshTvQueue()
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { issue = explanation(e) }
            }
        } else if (!video.localOnly && current != null && queue.any { it.id == video.id }) {
            store.completeQueueItem(saved.key, video.id)
            feed = current.copy(queue = current.queue.filterNot { it.id == video.id })
            ProgressSync.request(context)
        }
        if (next != null) playNext(next)
    }

    fun isWatched(video: Video): Boolean = history[video.storageId]?.watched == true

    fun markWatched(videos: List<Video>) {
        val saved = account ?: return
        try {
            val entries = store.markWatched(saved.key, videos)
            history = history + entries
            if (entries.values.any(WatchEntry::watchedPending)) ProgressSync.request(context)
        } catch (e: Exception) {
            issue = explanation(e)
        }
    }

    fun playOnTv(video: Video) {
        playFrom(video, emptyList())
        playbackQueue = PlaybackQueue.TV_WATCH_LIST
    }

    fun record(video: Video, seconds: Double, duration: Double, sync: Boolean) {
        val saved = account ?: return
        // Keep SQLite off the playback thread and preserve write order on pause/exit.
        scope.launch {
            progressWrites.withLock {
                val entry = withContext(Dispatchers.IO) { store.record(saved.key, video, seconds, duration) }
                if (account?.key != saved.key) return@withLock
                if (entry.revision > (history[video.storageId]?.revision ?: -1)) {
                    history = history + (video.storageId to entry)
                }
                if (sync && video.synced) ProgressSync.request(context)
            }
        }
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
        exploreFeed = emptyList()
        exploreCursor = null
        channelJob?.cancel()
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
        val profiles: JSONArray?, val exploreFeed: List<Video>, val durations: Map<String, Long>,
    ) {
        fun applyTo(app: AppController, highlight: Boolean = false): Int {
            app.history = history
            app.items = items
            app.profiles = profiles
            app.exploreFeed = exploreFeed
            app.exploreCursor = null
            app.cachedDurations = durations + app.cachedDurations
            return app.showFeed(feed, highlight)
        }
    }

    private fun loadLocal(key: String): Local {
        if (!television) downloads.recoverFailed(key)
        return Local(store.readFeed(key), store.watchHistory(key), store.downloads(key), store.readProfiles(key),
            store.readExploreFeed(key), store.videoDurations(key))
    }
}
