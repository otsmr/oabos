package de.oabos.app

import android.app.Application
import android.graphics.Bitmap
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.Image
import androidx.compose.foundation.focusable
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import coil.compose.AsyncImage
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class TvViewModel(application: Application) : AndroidViewModel(application) {
    init {
        val settings = application.getSharedPreferences("playback-settings", Application.MODE_PRIVATE)
        if (!settings.contains("sponsor-block")) SponsorBlock.setEnabled(application, true)
    }
    val app = AppController(application, viewModelScope)
    private val sessions = SessionStore(application)
    private var pairingJob: Job? = null
    private var pollingJob: Job? = null
    private var visible = false
    val account get() = app.account
    val feed get() = app.feed
    val queue get() = app.feed?.tvQueue.orEmpty()
    var code by mutableStateOf("")
        private set
    var verificationUrl by mutableStateOf("")
        private set
    var server by mutableStateOf("")
        private set
    private var loading by mutableStateOf(true)
    val busy get() = loading || app.busy
    var issue by mutableStateOf("")
        private set

    init {
        viewModelScope.launch {
            try {
                app.restore()
                server = account?.server.orEmpty()
                pollIfVisible()
            } finally { loading = false }
        }
    }

    fun pair(value: String) {
        pairingJob?.cancel()
        pairingJob = viewModelScope.launch {
            loading = true
            code = ""
            issue = ""
            try {
                val client = OabosClient(value)
                server = client.url
                val request = withContext(Dispatchers.IO) { client.startTvPairing() }
                code = request.getString("user_code")
                verificationUrl = client.pairingUrl(code)
                val secret = request.getString("device_code")
                val expires = System.currentTimeMillis() + request.getLong("expires_in") * 1000
                loading = false
                while (System.currentTimeMillis() < expires) {
                    delay(request.optLong("interval", 5).coerceAtLeast(5) * 1000)
                    val result = try {
                        withContext(Dispatchers.IO) { client.pollTvPairing(code, secret) }
                    } catch (error: ApiHttpException) {
                        if (error.status == 429) continue else throw error
                    }
                    if (result.optString("status") == "approved") {
                        loading = true
                        val user = result.getJSONObject("user")
                        val saved = Account(client.url, user.getString("id"), user.getString("username"), client.sessionCookies())
                        check(saved.cookies.isNotEmpty()) { "The server did not return a TV session." }
                        withContext(Dispatchers.IO) { sessions.save(saved) }
                        code = ""
                        app.restore()
                        pollIfVisible()
                        return@launch
                    }
                }
                code = ""
                issue = "This code expired. Request a new code."
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                code = ""
                handle(error)
            } finally { loading = false }
        }
    }

    fun refresh() { app.refresh() }
    fun startPolling() { visible = true; pollIfVisible() }
    private fun pollIfVisible() {
        if (!visible || account == null || pollingJob?.isActive == true) return
        pollingJob = viewModelScope.launch {
            while (visible && account != null) {
                delay(10_000)
                try { app.refreshTvQueue(); app.updateLocal(); issue = "" }
                catch (error: CancellationException) { throw error }
                catch (error: Exception) { handle(error) }
            }
        }
    }
    fun stopPolling() { visible = false; pollingJob?.cancel(); pollingJob = null }
    fun remove(video: Video) {
        val saved = account ?: return
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { saved.client().api("tv_queue_remove", mapOf("id" to video.id)) }
                app.refreshTvQueue()
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) { handle(error) }
        }
    }
    fun signOut() { pollingJob?.cancel(); pollingJob = null; app.signOut() }
    private fun handle(error: Exception) {
        if (error is SessionExpired) app.signOut()
        issue = error.message?.take(220) ?: "The server is unavailable. Try again."
    }
}

class TvActivity : ComponentActivity() {
    private val model by viewModels<TvViewModel>()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { OabosTheme { AppUpdateHost(allowPrompt = model.app.playing == null) { TvScreen(model) } } }
    }
    override fun onStart() { super.onStart(); model.startPolling() }
    override fun onStop() { model.stopPolling(); super.onStop() }
}

@Composable
private fun TvScreen(model: TvViewModel) {
    val context = LocalContext.current
    var server by rememberSaveable { mutableStateOf("") }
    var tab by rememberSaveable { mutableStateOf("TV watch list") }
    var settings by rememberSaveable { mutableStateOf(false) }
    var website by remember { mutableStateOf<String?>(null) }
    var profileIndex by rememberSaveable { mutableStateOf<Int?>(null) }
    var discoveryChannel by remember { mutableStateOf<Channel?>(null) }
    var filter by rememberSaveable { mutableStateOf("") }
    val app = model.app
    LaunchedEffect(model.server) { if (model.server.isNotBlank()) server = model.server }
    BackHandler(app.playing != null || settings || discoveryChannel != null || profileIndex != null || tab != "TV watch list") {
        when {
            app.playing != null -> app.closePlayer()
            settings -> settings = false
            discoveryChannel != null -> discoveryChannel = null
            profileIndex != null -> profileIndex = null
            else -> tab = "TV watch list"
        }
    }
    if (app.playing != null) {
        key(app.playing!!.storageId) { TvPlayerScreen(model, app.playing!!) }
        return
    }
    if (settings && model.account != null) {
        Column(Modifier.fillMaxSize().padding(24.dp)) {
            TvButton("Back") { settings = false }
            Settings(app, model.account!!, !model.busy && !app.expired, { website = it }, { settings = false })
        }
        website?.let { url ->
            AlertDialog(onDismissRequest = { website = null }, title = { Text("Open on your phone") },
                text = { Column { QrImage(url, 220.dp); Text(url) } },
                confirmButton = { TvButton("Close") { website = null } })
        }
        return
    }
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 28.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("OAbos TV", style = MaterialTheme.typography.headlineLarge)
            if (model.issue.isNotBlank()) Text(model.issue, color = MaterialTheme.colorScheme.error)
            if (app.issue.isNotBlank()) Text(app.issue, color = MaterialTheme.colorScheme.error)
            if (model.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (model.account == null) {
                if (model.code.isBlank()) {
                    Text("Connect to your OAbos server. You’ll approve this TV on your phone.")
                    OutlinedTextField(server, { server = it }, label = { Text("HTTPS server address") }, singleLine = true,
                        modifier = Modifier.widthIn(max = 600.dp).fillMaxWidth())
                    TvButton("Show pairing code", enabled = !model.busy && server.isNotBlank()) { model.pair(server) }
                    TvButton("App updates") { context.startActivity(android.content.Intent(context, AppUpdateActivity::class.java)) }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(40.dp), verticalAlignment = Alignment.CenterVertically) {
                        QrImage(model.verificationUrl, 220.dp)
                        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            Text(model.code, style = MaterialTheme.typography.displayMedium)
                            Text("Scan the QR code, or enter this code in:\nOAbos app → Settings → Connect a TV\nWebsite → Settings → TV verbinden")
                            Text("Code expires after 10 minutes. Waiting for approval…")
                        }
                    }
                }
            } else {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    items(listOf("TV watch list", "Feed", "Explore", "Favorites", "Autoplay", "History", "Downloads")) { label ->
                        TvButton(label) {
                            tab = label
                            if (label == "Explore" && app.profiles == null && !model.busy) app.explore()
                        }
                    }
                    item { TvButton("Refresh", !model.busy) { model.refresh() } }
                    item { TvButton("Settings") { settings = true } }
                    item { TvButton("Sign out", !model.busy) { model.signOut() } }
                }
                Text("${model.account?.username} · $tab", style = MaterialTheme.typography.titleLarge)
                if (tab == "Explore") {
                    Box(Modifier.weight(1f)) {
                        Explore(app, profileIndex?.let { app.profiles?.optJSONObject(it) }, discoveryChannel,
                            !model.busy && !app.expired, { profileIndex = it },
                            { discoveryChannel = it; app.explore(it) },
                            { if (discoveryChannel != null) discoveryChannel = null else profileIndex = null },
                            { app.playFrom(it, app.exploreVideos) }, { app.queueDownloads(listOf(it)) {} })
                    }
                } else if (tab == "Downloads") {
                    Box(Modifier.weight(1f)) { DownloadScreen(app, model.account!!, !model.busy && !app.expired) { app.queueDownloads(listOf(it)) {} } }
                } else {
                if (tab == "Feed") LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item { TvButton("All channels") { filter = "" } }
                    items(model.feed?.groups.orEmpty(), key = { "group:${it.id}" }) { group ->
                        TvButton(group.name) { filter = "group:${group.id}" }
                    }
                    items(model.feed?.channels.orEmpty(), key = { "channel:${it.id}" }) { channel ->
                        TvButton(channel.name) { filter = "channel:${channel.id}" }
                    }
                }
                val videos = when (tab) {
                    "Feed" -> {
                        val group = model.feed?.groups?.firstOrNull { filter == "group:${it.id}" }
                        model.feed?.videos.orEmpty().filter { video -> when {
                            group != null -> video.channelId in group.channels
                            filter.startsWith("channel:") -> video.channelId == filter.removePrefix("channel:")
                            else -> true
                        } }
                    }
                    "Favorites" -> model.feed?.favorites.orEmpty()
                    "Autoplay" -> model.feed?.queue.orEmpty()
                    "History" -> app.history.values.sortedByDescending { it.local?.timestamp }.mapNotNull { it.video }
                    "Downloads" -> app.items.filter { app.downloads.media(model.account!!.key, it) != null }.map { it.video }.distinctBy(Video::id)
                    else -> model.queue
                }
                if (videos.isEmpty()) Text(if (tab == "TV watch list")
                    "Use Watch on TV in the phone app or the TV button on the website. Your list updates automatically."
                    else "No videos yet. Refresh your subscriptions in the phone app or on the website.")
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(videos, key = Video::storageId) { video ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            AsyncImage(video.thumbnail, null, Modifier.width(144.dp).height(81.dp))
                            Column(Modifier.weight(1f)) {
                                Text(video.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                                Text(video.channel, style = MaterialTheme.typography.bodyMedium)
                            }
                            TvButton("Play") {
                                when (tab) {
                                    "TV watch list" -> app.playOnTv(video)
                                    "Downloads" -> app.downloadedVideo(video)?.let(app::playDownloaded)
                                    else -> app.playFrom(video, videos)
                                }
                            }
                            if (tab == "TV watch list") TvButton("Remove") { model.remove(video) }
                        }
                    }
                    if (tab == "Feed" && model.feed?.cursor != null) item {
                        TvButton("Load more", !model.busy) { app.next() }
                    }
                }
                }
            }
        }
    }
}

@Composable
private fun TvPlayerScreen(model: TvViewModel, video: Video) {
    val app = model.app
    val context = LocalContext.current
    val account = app.account ?: return
    val download = app.playbackFile ?: app.downloadedVideo(video)
    val file = download?.let { app.downloads.media(account.key, it) }
    val online = context.getSystemService(android.net.ConnectivityManager::class.java).activeNetwork != null
    val canPlay = file != null || (!app.downloadsOnly && online)
    val segments = rememberSponsorSegments(context, account.key, video.id, app.sponsorBlockEnabled, canPlay, online)
    val focus = remember { FocusRequester() }
    var playing by remember { mutableStateOf(false) }
    var control by remember { mutableStateOf<((Boolean) -> Unit)?>(null) }
    var seek by remember { mutableStateOf<((Double) -> Unit)?>(null) }
    var position by remember { mutableStateOf(app.history[video.storageId]?.local?.resume ?: 0.0) }
    var duration by remember { mutableStateOf(0.0) }
    LaunchedEffect(video.storageId, control != null) {
        if (control != null) { withFrameNanos { }; focus.requestFocus() }
    }
    Column(Modifier.fillMaxSize().padding(20.dp).onPreviewKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown) false else when (event.key) {
            Key.MediaPlayPause -> { control?.invoke(!playing); true }
            Key.MediaPlay -> { control?.invoke(true); true }
            Key.MediaPause -> { control?.invoke(false); true }
            Key.MediaFastForward -> { seek?.invoke(10.0); true }
            Key.MediaRewind -> { seek?.invoke(-10.0); true }
            else -> false
        }
    }, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.weight(1f).fillMaxWidth().focusRequester(focus).onPreviewKeyEvent { event ->
            if (event.type != KeyEventType.KeyDown) false else when (event.key) {
                Key.DirectionLeft -> { seek?.invoke(-10.0); true }
                Key.DirectionRight -> { seek?.invoke(10.0); true }
                Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> { control?.invoke(!playing); true }
                else -> false
            }
        }.focusable().semantics { contentDescription = "Video player" }) {
            if (canPlay) VideoPlayer(
                video, file, app.history[video.storageId]?.local?.resume ?: 0.0, false, segments,
                { app.playing?.let { it.storageId != video.storageId && app.downloadedVideo(it) == null } ?: true },
                { seconds, length, sync -> position = seconds; duration = length; app.record(video, seconds, length, sync) },
                { app.ended(video) }, { playing = it }, { control = it }, Modifier.fillMaxSize(),
                onSeekControl = { seek = it }, remoteMode = true,
            ) else Text("Download this video to watch offline.", Modifier.align(Alignment.Center))
        }
        LinearProgressIndicator(progress = { if (duration > 0) (position / duration).toFloat().coerceIn(0f, 1f) else 0f },
            modifier = Modifier.fillMaxWidth())
        Text(video.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleLarge)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            item { TvButton("Back") { app.closePlayer() } }
            item { TvButton("−10 seconds", seek != null) { seek?.invoke(-10.0) } }
            item { TvButton(if (playing) "Pause" else "Play", control != null) { control?.invoke(!playing) } }
            item { TvButton("+10 seconds", seek != null) { seek?.invoke(10.0) } }
            item { TvButton("Next", app.upcoming(video).isNotEmpty()) { app.upcoming(video).firstOrNull()?.let(app::playNext) } }
            item { TvButton(if (app.sponsorBlockEnabled) "SponsorBlock on" else "SponsorBlock off") { app.updateSponsorBlock(!app.sponsorBlockEnabled) } }
            if (!video.localOnly) item {
                TvButton("Favorite", !app.busy && !app.expired) { app.favorite(video) }
            }
            if (download == null) item {
                TvButton("Download", online) { app.queueDownloads(listOf(video)) {} }
            }
        }
        Text("Left/right: seek · OK: play/pause · Down: controls", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun QrImage(url: String, size: Dp) {
    val qr = remember(url) {
        val matrix = QRCodeWriter().encode(url, BarcodeFormat.QR_CODE, 400, 400)
        val pixels = IntArray(400 * 400) { if (matrix[it % 400, it / 400]) android.graphics.Color.BLACK else android.graphics.Color.WHITE }
        Bitmap.createBitmap(pixels, 400, 400, Bitmap.Config.ARGB_8888).asImageBitmap()
    }
    Image(qr, "Scan to open on your phone", Modifier.size(size))
}

@Composable
private fun TvButton(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Button(onClick, enabled = enabled, modifier = Modifier.onFocusChanged { focused = it.isFocused }
        .border(3.dp, if (focused) MaterialTheme.colorScheme.onSurface else Color.Transparent, RoundedCornerShape(24.dp))) {
        Text(label)
    }
}
