package de.oabos.app

import android.app.Application
import android.graphics.Bitmap
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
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
    val gridState = rememberLazyGridState()
    val app = model.app
    val online = context.getSystemService(android.net.ConnectivityManager::class.java).activeNetwork != null
    LaunchedEffect(tab, filter) { gridState.scrollToItem(0) }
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
        key(app.playing!!.storageId) { TvPlayerScreen(app, app.playing!!) }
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
                        model.feed?.videos.orEmpty().filterNot(app::isWatched).filter { video -> when {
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
                TvVideoGrid(
                    videos, app, online && !model.busy && !app.expired,
                    Modifier.weight(1f), state = gridState, highlightNew = tab == "Feed",
                    onVideo = { video ->
                        if (tab == "TV watch list") app.playOnTv(video) else app.playFrom(video, videos)
                    },
                    onRemove = if (tab == "TV watch list") model::remove else null,
                    footer = if (tab == "Feed" && model.feed?.cursor != null) {
                        { TvButton("Load more", !model.busy && !app.expired) { app.next() } }
                    } else null,
                )
                }
            }
        }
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
