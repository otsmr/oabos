package de.oabos.app

import android.app.Application
import android.graphics.Bitmap
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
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
    val app = AppController(application, viewModelScope, television = true)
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
                try {
                    app.refreshTvQueue()
                    // Playback already updates history. Avoid reloading the entire library over it.
                    if (app.playing == null) app.updateLocal()
                    issue = ""
                }
                catch (error: CancellationException) { throw error }
                catch (error: Exception) { handle(error) }
            }
        }
    }
    fun stopPolling() { visible = false; pollingJob?.cancel(); pollingJob = null }
    fun signOut() { pollingJob?.cancel(); pollingJob = null; issue = ""; app.signOut() }
    private fun handle(error: Exception) {
        if (error is SessionExpired) app.signOut()
        issue = error.message?.take(220) ?: "The server is unavailable. Try again."
    }
}

class TvActivity : ComponentActivity() {
    private val model by viewModels<TvViewModel>()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        setContent { OabosTheme { AppUpdateHost(allowPrompt = model.app.playing == null) { TvScreen(model) } } }
    }
    override fun onStart() { super.onStart(); model.startPolling() }
    override fun onStop() { model.stopPolling(); super.onStop() }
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

private enum class TvTab(val label: String) {
    FEED("Feed"), WATCH_LIST("TV watch list"), EXPLORE("Explore"), CCC("CCC"),
    FAVORITES("Favorites"), AUTOPLAY("Autoplay"), HISTORY("History"),
}

@Composable
private fun TvScreen(model: TvViewModel) {
    val app = model.app
    Surface(Modifier.fillMaxSize()) {
        val account = model.account
        when {
            account != null -> key(account.key) { TvBrowser(model, account) }
            app.restoring -> AppLoader()
            else -> TvPairing(model)
        }
    }
}

@Composable
private fun TvPairing(model: TvViewModel) {
    val context = LocalContext.current
    var server by rememberSaveable { mutableStateOf(model.server) }
    val address = remember { FocusRequester() }
    Column(Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 28.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically)) {
        BrandWordmark()
        TvStatus(model)
        if (model.code.isBlank()) {
            LaunchedEffect(Unit) { address.requestFocus() }
            Text("Connect to your OAbos server. You’ll approve this TV on your phone.")
            OutlinedTextField(server, { server = it }, label = { Text("HTTPS server address") }, singleLine = true,
                modifier = Modifier.widthIn(max = 600.dp).fillMaxWidth().focusRequester(address))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TvButton("Show pairing code", enabled = !model.busy && server.isNotBlank()) { model.pair(server) }
                TvButton("App updates") { context.startActivity(android.content.Intent(context, AppUpdateActivity::class.java)) }
            }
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
    }
}

@Composable
private fun TvStatus(model: TvViewModel, ccc: CccLibrary? = null) {
    val issue = ccc?.issue.orEmpty().ifBlank { model.issue }.ifBlank { model.app.issue }
    if (issue.isNotBlank()) Text(issue, color = MaterialTheme.colorScheme.error, maxLines = 1, overflow = TextOverflow.Ellipsis)
    if (model.busy || ccc?.loading == true) LinearProgressIndicator(Modifier.fillMaxWidth())
}

@Composable
private fun TvBrowser(model: TvViewModel, account: Account) {
    val app = model.app
    var tab by rememberSaveable { mutableStateOf(TvTab.FEED) }
    var settings by rememberSaveable { mutableStateOf(false) }
    var showProfiles by rememberSaveable { mutableStateOf(false) }
    var profileIndex by rememberSaveable { mutableStateOf<Int?>(null) }
    var discoveryChannel by remember { mutableStateOf<Channel?>(null) }
    var filter by rememberSaveable { mutableStateOf("") }
    val conference = app.ccc.conference
    var lastConference by rememberSaveable { mutableStateOf<String?>(null) }
    val conferenceScroll = key(app.ccc.allEvents) { rememberLazyGridState() }
    val grid = key(tab, filter, discoveryChannel?.youtubeId, conference?.acronym) { rememberTvGridState() }
    val activeTab = remember { FocusRequester() }
    val playing = app.playing
    if (tab == TvTab.EXPLORE) RefreshExploreOnEntry(app)
    if (playing != null) {
        LaunchedEffect(playing.storageId) { grid.selectedId.value = playing.storageId }
        key(playing.storageId) { TvPlayerScreen(app, playing) }
        return
    }

    fun goBack() {
        when {
            discoveryChannel != null -> discoveryChannel = null
            profileIndex != null -> profileIndex = null
            showProfiles -> showProfiles = false
            tab == TvTab.CCC && conference != null -> app.ccc.close()
            else -> tab = TvTab.FEED
        }
    }
    BackHandler(tab != TvTab.FEED, ::goBack)
    val feed = model.feed
    val canEdit = !model.busy && !app.expired
    Column(Modifier.fillMaxSize().padding(horizontal = 40.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            BrandMark(32.dp)
            TvTab.entries.forEach { section ->
                val active = tab == section
                TvButton(section.label, selected = active,
                    modifier = if (active) Modifier.focusRequester(activeTab) else Modifier) {
                    tab = section
                    profileIndex = null
                    discoveryChannel = null
                    showProfiles = false
                }
            }
            TvButton("Refresh", !model.busy) {
                when (tab) {
                    TvTab.EXPLORE -> app.explore()
                    TvTab.CCC -> app.ccc.refresh()
                    else -> model.refresh()
                }
            }
            TvButton("Settings") { settings = true }
        }
        TvStatus(model, app.ccc.takeIf { tab == TvTab.CCC })
        if (tab == TvTab.FEED && (!feed?.channels.isNullOrEmpty() || !feed?.groups.isNullOrEmpty())) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item { TvButton("All channels", selected = filter.isEmpty()) { filter = "" } }
                items(feed?.groups.orEmpty(), key = { "group:${it.id}" }) { group ->
                    TvButton(group.name, selected = filter == "group:${group.id}") { filter = "group:${group.id}" }
                }
                items(feed?.channels.orEmpty(), key = { "channel:${it.id}" }) { channel ->
                    TvButton(channel.name, selected = filter == "channel:${channel.id}") { filter = "channel:${channel.id}" }
                }
            }
        }
        if (tab == TvTab.CCC) {
            TvCcc(app, grid, conferenceScroll, lastConference,
                { lastConference = it.acronym; app.ccc.open(it) }, app.ccc::close)
        } else if (tab == TvTab.EXPLORE) {
            Explore(app, profileIndex?.let { app.profiles?.optJSONObject(it) }, discoveryChannel,
                canEdit, { profileIndex = it }, { discoveryChannel = it; app.explore(it) }, ::goBack,
                showProfiles, { showProfiles = it }, television = true) { videos, combined ->
                TvVideoGrid(videos, app, grid, onVideo = { app.playFrom(it, videos) },
                    footer = if (combined && app.exploreCursor != null) {
                        { TvButton("Load more", canEdit, onClick = app::moreExplore) }
                    } else null)
            }
        } else {
            val videos = when (tab) {
                TvTab.FEED -> {
                    val group = feed?.groups?.firstOrNull { filter == "group:${it.id}" }
                    feed?.videos.orEmpty().filterNot(app::isWatched).filter { video -> when {
                        group != null -> video.channelId in group.channels
                        filter.startsWith("channel:") -> video.channelId == filter.removePrefix("channel:")
                        else -> true
                    } }
                }
                TvTab.FAVORITES -> feed?.favorites.orEmpty()
                TvTab.AUTOPLAY -> feed?.queue.orEmpty()
                TvTab.HISTORY -> app.history.values.sortedByDescending { it.local?.timestamp }.mapNotNull { it.video }
                else -> model.queue
            }
            if (videos.isEmpty()) {
                LaunchedEffect(tab) { activeTab.requestFocus() }
                if (!model.busy) Text(if (tab == TvTab.WATCH_LIST)
                    "Use Watch on TV in the phone app or the TV button on the website. Your list updates automatically."
                    else "No videos here yet.")
            }
            key(tab, filter) {
                TvVideoGrid(
                    videos, app, grid, Modifier.weight(1f), highlightNew = tab == TvTab.FEED,
                    onVideo = { video ->
                        if (tab == TvTab.WATCH_LIST) app.playOnTv(video)
                        else app.playFrom(video, videos, autoplay = tab == TvTab.AUTOPLAY)
                    },
                    footer = if (tab == TvTab.FEED && feed?.cursor != null) {
                        { TvButton("Load more", canEdit) { app.next() } }
                    } else null,
                )
            }
        }
    }
    if (settings) TvSettings(model, account) { settings = false }
}

@Composable
private fun TvSettings(model: TvViewModel, account: Account, close: () -> Unit) {
    val context = LocalContext.current
    val app = model.app
    var confirmSignOut by remember { mutableStateOf(false) }
    if (confirmSignOut) {
        Confirm("Sign out?", account.username, "Sign out", { confirmSignOut = false }) {
            model.signOut()
            close()
        }
        return
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Settings") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(account.username, style = MaterialTheme.typography.titleMedium)
                Text(account.server, maxLines = 1, overflow = TextOverflow.Ellipsis)
                TvButton("SponsorBlock · ${if (app.sponsorBlockEnabled) "On" else "Off"}", modifier = Modifier.fillMaxWidth()) {
                    app.updateSponsorBlock(!app.sponsorBlockEnabled)
                }
                TvButton("App updates", modifier = Modifier.fillMaxWidth()) {
                    context.startActivity(android.content.Intent(context, AppUpdateActivity::class.java))
                }
                TvButton("Sign out", !model.busy, Modifier.fillMaxWidth()) { confirmSignOut = true }
            }
        },
        confirmButton = { TvButton("Done", onClick = close) },
    )
}

@Composable
internal fun TvButton(
    label: String, enabled: Boolean = true, modifier: Modifier = Modifier, selected: Boolean = false, onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Button(onClick, enabled = enabled, modifier = modifier.onFocusChanged { focused = it.isFocused }
        .semantics { this.selected = selected },
        shape = RoundedCornerShape(12.dp), contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
        border = BorderStroke(2.dp, if (focused) colors.onSurface else Color.Transparent),
        colors = ButtonDefaults.buttonColors(
            containerColor = when {
                focused -> colors.onSurface
                selected -> colors.primaryContainer
                else -> colors.surfaceContainer
            },
            contentColor = when {
                focused -> colors.surface
                selected -> colors.primary
                else -> colors.onSurface
            },
        )) {
        Text(label, maxLines = 1)
    }
}
