package de.oabos.app

import android.Manifest
import android.app.Application
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.drawable.Icon as SystemIcon
import android.icu.text.CompactDecimalFormat
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.text.KeyboardOptions
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.viewModelScope
import coil.compose.AsyncImage
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class Tab(val label: String, val icon: Int) {
    FEED("Feed", R.drawable.ic_feed), EXPLORE("Explore", R.drawable.ic_explore),
    CCC("CCC", R.drawable.ic_ccc),
    DOWNLOADS("Downloads", R.drawable.ic_download), LIBRARY("Library", R.drawable.ic_library),
}

private enum class Library(val label: String) {
    FAVORITES("Favorites"), QUEUE("Autoplay"), TV_QUEUE("TV watch list"), HISTORY("History"),
}

class OabosViewModel(application: Application) : AndroidViewModel(application) {
    val controller = AppController(application, viewModelScope)
}

class MainActivity : ComponentActivity() {
    private val television by lazy { isTelevision() }
    private val model by viewModels<OabosViewModel>()
    private val backProgress = Animatable(0f)
    private var backFromRight by mutableStateOf(false)
    private var pip by mutableStateOf(false)
    private var pipPlaying = false
    private var pipPlayback: ((Boolean) -> Unit)? = null
    private val pipAction get() = "$packageName.PIP_PLAYBACK"
    private val pipReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == pipAction && isInPictureInPictureMode) {
                pipPlayback?.invoke(intent.getBooleanExtra("play", false))
            }
        }
    }
    private var fullscreen by mutableStateOf(false)
    private var orientationBeforeFullscreen = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (television) {
            startActivity(Intent(this, TvActivity::class.java))
            finish()
            return
        }
        ContextCompat.registerReceiver(this, pipReceiver, IntentFilter(pipAction), ContextCompat.RECEIVER_NOT_EXPORTED)
        if (savedInstanceState?.containsKey("orientationBeforeFullscreen") == true) {
            requestedOrientation = savedInstanceState.getInt("orientationBeforeFullscreen")
        }
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        setContent {
            OabosTheme {
                AppUpdateHost(allowPrompt = model.controller.playing == null) {
                Surface(Modifier.fillMaxSize().graphicsLayer {
                    val progress = backProgress.value
                    scaleX = 1f - .07f * progress
                    scaleY = scaleX
                    translationX = size.width * .025f * progress * (if (backFromRight) -1f else 1f)
                    alpha = 1f - .16f * progress
                }, color = MaterialTheme.colorScheme.background) {
                    App(model.controller)
                }
                }
            }
        }
    }

    override fun onDestroy() {
        if (!television) {
            if (isFinishing) model.controller.closePlayer()
            unregisterReceiver(pipReceiver)
        }
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        if (fullscreen) outState.putInt("orientationBeforeFullscreen", orientationBeforeFullscreen)
        super.onSaveInstanceState(outState)
    }

    private fun enterFullscreen() {
        if (fullscreen) return
        orientationBeforeFullscreen = requestedOrientation
        fullscreen = true
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    private fun exitFullscreen() {
        if (!fullscreen) return
        fullscreen = false
        requestedOrientation = orientationBeforeFullscreen
        WindowCompat.getInsetsController(window, window.decorView).show(WindowInsetsCompat.Type.systemBars())
    }

    override fun onPictureInPictureModeChanged(inPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(inPictureInPictureMode, newConfig)
        pip = inPictureInPictureMode
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Build.VERSION.SDK_INT < 31 && pipPlayback != null && supportsPip() && !isInPictureInPictureMode) {
            enterPip()
        }
    }

    private fun supportsPip() = packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

    private fun enterPip() {
        pip = true
        pip = runCatching {
            enterPictureInPictureMode(pipParams())
        }.getOrDefault(false)
    }

    private fun pipParams(): PictureInPictureParams {
        val play = !pipPlaying
        val label = if (play) "Play" else "Pause"
        val action = PendingIntent.getBroadcast(this, if (play) 1 else 0,
            Intent(pipAction).setPackage(packageName).putExtra("play", play), PendingIntent.FLAG_IMMUTABLE)
        val icon = SystemIcon.createWithResource(this, if (play) android.R.drawable.ic_media_play else android.R.drawable.ic_media_pause)
        val actions = if (pipPlayback == null) emptyList() else listOf(RemoteAction(icon, label, label, action))
        return PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).setActions(actions).apply {
            if (Build.VERSION.SDK_INT >= 31) setAutoEnterEnabled(pipPlayback != null)
        }.build()
    }

    private fun pipPlaybackChanged(playing: Boolean) {
        if (pipPlaying == playing) return
        pipPlaying = playing
        refreshPipParams()
    }

    private fun pipControlChanged(control: ((Boolean) -> Unit)?) {
        pipPlayback = control
        if (control == null) pipPlaying = false
        refreshPipParams()
    }

    private fun refreshPipParams() {
        if (supportsPip() && !isFinishing) setPictureInPictureParams(pipParams())
    }

    @Composable
    private fun App(app: AppController) {
        val online = online()
        val backScope = rememberCoroutineScope()
        var tab by rememberSaveable { mutableStateOf(Tab.FEED) }
        var settings by rememberSaveable { mutableStateOf(false) }
        var signingIn by rememberSaveable { mutableStateOf(false) }
        var filter by rememberSaveable { mutableStateOf("") }
        var showSubscriptions by rememberSaveable { mutableStateOf(false) }
        var showFeedDetails by remember { mutableStateOf(false) }
        var selected by remember(app.account?.key) { mutableStateOf<Map<String, Video>>(emptyMap()) }
        val selecting = selected.isNotEmpty()
        var showProfiles by rememberSaveable { mutableStateOf(false) }
        var profileIndex by rememberSaveable { mutableStateOf<Int?>(null) }
        var discoveryChannel by remember { mutableStateOf<Channel?>(null) }
        var avatarChannelOrigin by remember { mutableStateOf<Tab?>(null) }
        var library by rememberSaveable { mutableStateOf(Library.FAVORITES) }
        val feedScroll = rememberLazyGridState()
        val exploreScroll = rememberLazyGridState()
        val conferenceScroll = key(app.ccc.allEvents) { rememberLazyGridState() }
        val talkScroll = key(app.ccc.conference?.acronym) { rememberLazyGridState() }
        val hapticFeedback = LocalHapticFeedback.current
        val accessibility = LocalAccessibilityManager.current
        val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }

        LaunchedEffect(app) { if (app.restoring) app.restore() }
        val completedRefresh = app.feedRefresh?.takeUnless { it.running }
        LaunchedEffect(app, completedRefresh, showFeedDetails) {
            if (completedRefresh == null || showFeedDetails) return@LaunchedEffect
            val timeout = if (completedRefresh.failed > 0) 4000L else 2500L
            delay(accessibility?.calculateRecommendedTimeoutMillis(timeout, containsText = true, containsControls = true) ?: timeout)
            if (app.feedRefresh === completedRefresh) app.dismissFeedRefresh()
        }
        LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
            if (app.account != null) ProgressSync.request(applicationContext)
        }
        LaunchedEffect(online, app.account?.key) {
            if (online && app.account != null) ProgressSync.request(applicationContext)
        }
        LaunchedEffect(online, app.account?.key, app.feed?.modern, app.expired) {
            if (online) app.loadQueuedVideoDurations()
        }
        LaunchedEffect(app.account?.key) {
            if (app.account != null) {
                while (true) {
                    app.updateLocal()
                    delay(if (tab == Tab.DOWNLOADS) 1000 else 3000)
                }
            }
        }

        val account = app.account
        val current = app.feed
        val playing = app.playing
        val openingPlayer = remember(playing != null) { Animatable(if (playing == null || pip) 1f else 0f) }
        LaunchedEffect(openingPlayer) {
            if (playing != null) openingPlayer.animateTo(1f, tween(260, easing = FastOutSlowInEasing))
        }
        LaunchedEffect(playing == null) {
            if (playing == null) exitFullscreen()
        }
        val canEdit = online && !app.expired && !app.busy
        if (tab == Tab.EXPLORE && account != null && online && avatarChannelOrigin == null) RefreshExploreOnEntry(app)
        val loaded = remember(current) { current?.videos.orEmpty().associateBy(Video::id) }
        val desiredFeed = remember(current?.videos, current?.groups, filter, app.history) {
            val group = current?.groups?.find { "group:${it.id}" == filter }
            when {
                group != null -> current.videos.filter { it.channelId in group.channels }
                filter.startsWith("channel:") -> current?.videos.orEmpty().filter { it.channelId == filter.removePrefix("channel:") }
                else -> current?.videos.orEmpty()
            }.filterNot(app::isWatched)
        }
        var displayedFeed by remember(account?.key) { mutableStateOf(desiredFeed) }
        LaunchedEffect(desiredFeed) {
            val head = desiredFeed.firstOrNull()?.id
            val follow = head != null && head in app.newVideoIds && displayedFeed.none { it.id == head } &&
                feedScroll.firstVisibleItemIndex == 0 && feedScroll.firstVisibleItemScrollOffset == 0 && !feedScroll.isScrollInProgress
            displayedFeed = desiredFeed
            if (follow) feedScroll.requestScrollToItem(0)
        }

        fun switchTab(next: Tab) {
            if (avatarChannelOrigin != null && next != Tab.EXPLORE) {
                avatarChannelOrigin = null
                discoveryChannel = null
            }
            if (next == Tab.CCC && tab == Tab.CCC && !settings && app.ccc.conference != null) app.ccc.close()
            tab = next
            settings = false
            selected = emptyMap()
            if (next == Tab.EXPLORE) {
                showProfiles = false
                profileIndex = null
                discoveryChannel = null
                avatarChannelOrigin = null
            }
        }

        fun browseOrSelect(video: Video, source: List<Video>) {
            if (selecting) {
                selected = if (video.id in selected) selected - video.id else selected + (video.id to video)
            } else app.playFrom(video, source)
        }

        fun queueDownloads(videos: List<Video>) {
            app.queueDownloads(videos) { count ->
                val message = when (count) {
                    0 -> "Already queued or downloaded"
                    1 -> "Download queued"
                    else -> "$count downloads queued"
                }
                Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show()
            }
            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        fun downloadVideo(video: Video) = queueDownloads(listOf(video))

        fun changeFilter(next: String) {
            if (filter != next) {
                filter = next
                feedScroll.requestScrollToItem(0)
            }
        }

        fun openChannel(channel: Channel) {
            app.closePlayer()
            if (channel.youtubeId.isBlank()) {
                switchTab(Tab.FEED)
                changeFilter("channel:${channel.id}")
            } else {
                if (tab == Tab.EXPLORE && discoveryChannel?.youtubeId == channel.youtubeId) return
                if (tab != Tab.EXPLORE) avatarChannelOrigin = tab
                tab = Tab.EXPLORE
                profileIndex = null
                selected = emptyMap()
                discoveryChannel = channel
                app.explore(channel)
            }
        }

        LaunchedEffect(current?.channels, current?.groups, filter) {
            if (current != null && (filter.startsWith("channel:") && current.channels.none { "channel:${it.id}" == filter } ||
                    filter.startsWith("group:") && current.groups.none { "group:${it.id}" == filter })) {
                changeFilter("")
            }
        }

        fun back() {
            when {
                fullscreen -> exitFullscreen()
                playing != null -> app.closePlayer()
                settings -> settings = false
                signingIn -> signingIn = false
                selecting -> selected = emptyMap()
                discoveryChannel != null -> {
                    discoveryChannel = null
                    avatarChannelOrigin?.let(::switchTab)
                }
                profileIndex != null -> profileIndex = null
                tab == Tab.CCC && app.ccc.conference != null -> app.ccc.close()
                tab == Tab.EXPLORE && showProfiles -> showProfiles = false
                tab != Tab.FEED -> switchTab(Tab.FEED)
            }
        }

        PredictiveBackHandler(playing != null || settings || (signingIn && account != null) || selecting ||
            discoveryChannel != null || profileIndex != null || tab != Tab.FEED) { gesture ->
            try {
                gesture.collect { event ->
                    backFromRight = event.swipeEdge == BackEventCompat.EDGE_RIGHT
                    backProgress.snapTo(event.progress)
                }
                backProgress.snapTo(0f)
                back()
            } catch (e: CancellationException) {
                backScope.launch { backProgress.animateTo(0f, tween(160)) }
                throw e
            }
        }

        if (playing != null && account != null) {
            key(playing.storageId) {
                val downloadedMedia = remember(account.key) {
                    val selected = app.playbackFile?.takeIf { app.downloads.media(account.key, it) != null }
                        ?: app.downloadedVideo(playing)
                    selected?.let { item -> app.downloads.media(account.key, item)?.let { file -> item to file } }
                }
                PlayerScreen(
                    app, playing, downloadedMedia?.second, downloadedMedia?.first, online, canEdit, Modifier.graphicsLayer {
                        val progress = if (pip || fullscreen) 1f else openingPlayer.value
                        alpha = progress
                        translationY = 18.dp.toPx() * (1f - progress)
                    },
                    onChannel = ::openChannel,
                    onDownload = { downloadVideo(playing) },
                )
            }
        } else if (account == null || signingIn) {
            if (account == null && app.restoring) {
                AppLoader()
            } else {
                SignIn(app, account, online, { signingIn = false }, ::openUrl)
            }
        } else {
            Column(Modifier.fillMaxSize().imePadding()) {
                val contentSides = WindowInsetsSides.Horizontal +
                    if (settings) WindowInsetsSides.Vertical else WindowInsetsSides.Top
                Column(Modifier.weight(1f).fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(contentSides))) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = 16.dp, end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        if (settings) {
                            ToolButton(onClick = { settings = false }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                            Text("Settings", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                        } else {
                            BrandWordmark(Modifier.weight(1f))
                        }
                        val feedShowsProgress = tab == Tab.FEED && !settings && !selecting && app.feedRefresh?.running == true
                        if (app.busy && !feedShowsProgress) {
                            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                                LoadingPulse(MaterialTheme.colorScheme.primary)
                            }
                        }
                        if (!settings) {
                            if (tab == Tab.CCC) ToolButton(enabled = online && !app.ccc.loading, onClick = app.ccc::refresh) {
                                Icon(Icons.Default.Refresh, "Refresh")
                            } else if (!app.busy) ToolButton(enabled = canEdit, onClick = {
                                if (tab == Tab.EXPLORE) app.explore() else app.refresh(force = tab == Tab.FEED)
                            }) { Icon(Icons.Default.Refresh, "Refresh") }
                            ToolButton(onClick = { showSubscriptions = true }) { Icon(Icons.Default.Menu, "Subscriptions") }
                            ToolButton(onClick = { settings = true }) { Icon(Icons.Default.Settings, "Settings") }
                        }
                    }
                    AnimatedVisibility(!online || app.expired, enter = fadeIn(tween(150)), exit = fadeOut(tween(150))) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(if (app.expired) "Sign in to reconnect" else "Offline",
                                color = MaterialTheme.colorScheme.tertiary, modifier = Modifier.weight(1f))
                            if (app.expired) ActionButton(onClick = { signingIn = true }) { Text("Sign in") }
                        }
                    }
                    if (app.issue.isNotEmpty()) {
                        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(app.issue, Modifier.weight(1f), color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall)
                            ToolButton(onClick = app::dismissIssue) { Icon(Icons.Default.Close, "Dismiss message") }
                        }
                    }

                    AnimatedContent(
                        targetState = if (settings) null else tab,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        transitionSpec = {
                            val direction = if ((targetState?.ordinal ?: 0) >= (initialState?.ordinal ?: 0)) 1 else -1
                            (fadeIn(tween(240)) + slideInHorizontally(tween(270)) { direction * it / 9 }) togetherWith
                                (fadeOut(tween(170)) + slideOutHorizontally(tween(200)) { -direction * it / 13 })
                        },
                        label = "Current screen",
                    ) { page ->
                        when (page) {
                            null -> Settings(app, account, canEdit, ::openUrl) {
                                settings = false
                                changeFilter("")
                                switchTab(Tab.FEED)
                            }
                            Tab.FEED -> Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
                                FeedChips(
                                    current, filter, ::changeFilter,
                                    openQueue = { library = Library.QUEUE; switchTab(Tab.LIBRARY) },
                                    openFavorites = { library = Library.FAVORITES; switchTab(Tab.LIBRARY) },
                                    openExplore = { switchTab(Tab.EXPLORE) },
                                )
                                Spacer(Modifier.height(10.dp))
                                val refresh = app.feedRefresh
                                Box(Modifier.weight(1f)) {
                                    VideoList(displayedFeed, app, selecting, selected, canEdit, { browseOrSelect(it, displayedFeed) },
                                        ::downloadVideo, state = feedScroll, highlightNew = true,
                                        bottomPadding = if (refresh == null || selecting) 20.dp else 100.dp,
                                        onChannel = ::openChannel,
                                        onSelect = if (selecting) null else { video ->
                                            hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
                                            selected = mapOf(video.id to video)
                                        },
                                    ) {
                                        if (current?.cursor != null) ActionButton(enabled = canEdit, onClick = app::next) { Text("Load more") }
                                    }
                                    if (refresh != null && !selecting) {
                                        FeedRefreshBanner(refresh, account.server, showFeedDetails, { showFeedDetails = it }, app::dismissFeedRefresh,
                                            Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp))
                                    }
                                }
                            }
                            Tab.EXPLORE -> Column(Modifier.fillMaxSize()) {
                                val profile = profileIndex?.let { app.profiles?.optJSONObject(it) }
                                Explore(app, profile, discoveryChannel, canEdit,
                                    onProfile = { profileIndex = it },
                                    onChannel = { discoveryChannel = it; app.explore(it) },
                                    onBack = ::back,
                                    showProfiles = showProfiles,
                                    onShowProfiles = { showProfiles = it; selected = emptyMap() },
                                ) { videos, combined ->
                                    VideoList(videos, app, selecting, selected, canEdit,
                                        { browseOrSelect(it, videos) }, ::downloadVideo,
                                        state = if (combined) exploreScroll else rememberLazyGridState(),
                                        onChannel = if (combined) ::openChannel else null,
                                        onSelect = if (selecting) null else { video ->
                                            hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
                                            selected = mapOf(video.id to video)
                                        },
                                    ) {
                                        if (combined && app.exploreCursor != null) {
                                            ActionButton(enabled = canEdit, onClick = app::moreExplore) { Text("Load more") }
                                        }
                                    }
                                }
                            }
                            Tab.CCC -> CccScreen(app.ccc, conferenceScroll, app.ccc::open, ::back) { talks ->
                                VideoList(talks, app, selecting, selected, canEdit, { browseOrSelect(it, talks) },
                                    ::downloadVideo, state = talkScroll,
                                    onSelect = if (selecting) null else { video ->
                                        hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
                                        selected = mapOf(video.id to video)
                                    })
                            }
                            Tab.DOWNLOADS -> DownloadScreen(app, account, canEdit, ::downloadVideo)
                            Tab.LIBRARY -> Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
                                Row(Modifier.horizontalScroll(rememberScrollState()).padding(bottom = 12.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Library.entries.forEach { page ->
                                        ChoiceChip(library == page, { library = page }, page.label)
                                    }
                                }
                                val videos = when (library) {
                                    Library.FAVORITES -> current?.favorites.orEmpty()
                                    Library.QUEUE -> current?.queue.orEmpty()
                                    Library.TV_QUEUE -> current?.tvQueue.orEmpty()
                                    Library.HISTORY -> app.history.entries.sortedByDescending { it.value.local?.timestamp }
                                        .mapNotNull { (id, entry) -> entry.video ?: loaded[id] }
                                }
                                VideoList(videos, app, false, emptyMap(), canEdit, { app.playFrom(it, videos) }, ::downloadVideo,
                                    onChannel = ::openChannel,
                                    reorder = if (library == Library.QUEUE && canEdit) { video, direction ->
                                        val index = videos.indexOf(video)
                                        val target = index + direction
                                        if (target in videos.indices) app.setQueue(videos.toMutableList().apply {
                                            add(target, removeAt(index))
                                        })
                                    } else null)
                            }
                        }
                    }
                    AnimatedVisibility(selecting && (tab == Tab.FEED || tab == Tab.EXPLORE || tab == Tab.CCC) && !settings) {
                        BatchVideoActions(selected.values.toList(), app, canEdit, ::queueDownloads) { selected = emptyMap() }
                    }
                }
                if (!settings) BottomNavigation(tab, ::switchTab)
            }
            if (showSubscriptions) {
                SubscriptionSheet(app, account.server, filter, canEdit, { showSubscriptions = false }) {
                    changeFilter(it)
                    switchTab(Tab.FEED)
                    showSubscriptions = false
                }
            }
        }

    }

    @Composable
    private fun BottomNavigation(tab: Tab, onNavigate: (Tab) -> Unit) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .55f))
        NavigationBar(
            modifier = Modifier.fillMaxWidth(),
            containerColor = MaterialTheme.colorScheme.surface,
        ) {
            Tab.entries.forEach { page ->
                val source = remember { MutableInteractionSource() }
                NavigationBarItem(
                    selected = tab == page, onClick = { onNavigate(page) },
                    modifier = Modifier.pressScale(source), interactionSource = source,
                    icon = { Icon(painterResource(page.icon), null) },
                    label = { Text(page.label) },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = MaterialTheme.colorScheme.primary,
                        indicatorColor = MaterialTheme.colorScheme.primary.copy(alpha = .14f),
                    ),
                )
            }
        }
    }

    @Composable
    private fun PlayerScreen(
        app: AppController, video: Video, file: File?, download: Download?, online: Boolean, canEdit: Boolean,
        modifier: Modifier, onChannel: (Channel) -> Unit, onDownload: () -> Unit,
    ) {
        val canPlay = file != null || (!app.downloadsOnly && online)
        val accountKey = app.account?.key
        val sponsorSegments = rememberSponsorSegments(applicationContext, accountKey, video.id,
            app.sponsorBlockEnabled, canPlay, online)
        val expanded = fullscreen || pip
        val layout = if (pip) modifier.fillMaxSize() else if (fullscreen) {
            modifier.fillMaxSize().background(Color.Black).windowInsetsPadding(WindowInsets.displayCutout)
        } else {
            modifier.fillMaxSize().safeDrawingPadding()
        }

        Column(layout) {
            if (!expanded) {
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    ToolButton(onClick = app::closePlayer) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                    Text(if (file == null) "Now playing" else "Playing download", Modifier.weight(1f),
                        style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (canPlay && supportsPip()) {
                        ActionButton(onClick = ::enterPip) { Text("Picture-in-picture") }
                    }
                    if (canPlay) ToolButton(onClick = ::enterFullscreen) {
                        Icon(painterResource(R.drawable.ic_fullscreen), "Enter fullscreen")
                    }
                }
            }

            // Keep a single player mounted while the window resizes or enters fullscreen or PiP.
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val sideBySide = !expanded && maxWidth >= 520.dp && maxWidth > maxHeight
                val videoWidth = if (sideBySide) maxWidth * .62f else maxWidth
                val videoHeight = if (expanded || sideBySide) maxHeight else minOf(videoWidth * 9 / 16, maxHeight)
                Box(Modifier.width(videoWidth).height(videoHeight).background(Color.Black)) {
                    if (canPlay && file == null && video.talk != null && app.stream == null) {
                        TalkLoading(app.streamIssue)
                    } else if (canPlay) {
                        VideoPlayer(video, file, app.history[video.storageId]?.local?.resume ?: 0.0, pip, sponsorSegments,
                            { app.playing?.let { it.storageId != video.storageId && app.downloadedVideo(it) == null } ?: true },
                            { seconds, duration, sync -> app.record(video, seconds, duration, sync) },
                            { app.ended(video) }, ::pipPlaybackChanged, ::pipControlChanged, Modifier.fillMaxSize(),
                            stream = app.stream.takeIf { file == null })
                    } else {
                        Text("Download this video to watch offline.", Modifier.align(Alignment.Center).padding(16.dp),
                            color = Color.White)
                    }
                }

                if (!expanded) {
                    val detailsModifier = if (sideBySide) {
                        Modifier.align(Alignment.TopEnd).width(maxWidth - videoWidth).fillMaxHeight()
                    } else {
                        Modifier.fillMaxSize().padding(top = videoHeight)
                    }
                    PlayerDetails(app, video, download, online, canEdit, detailsModifier, onChannel, onDownload)
                }
            }
        }
    }

    @Composable
    private fun PlayerDetails(
        app: AppController, video: Video, download: Download?, online: Boolean, canEdit: Boolean,
        modifier: Modifier, onChannel: (Channel) -> Unit, onDownload: () -> Unit,
    ) {
        var confirmDelete by rememberSaveable { mutableStateOf(false) }
        val autoplayIds = app.feed?.queue.orEmpty().map(Video::id).toSet()
        val (autoplay, upcoming) = app.upcoming(video).partition { it.id in autoplayIds }
        LazyColumn(modifier, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(video.title, style = MaterialTheme.typography.headlineSmall)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        VideoChannelAvatar(video, app, onChannel)
                        VideoByline(video, app.detailViews ?: video.views)
                    }
                    VideoActions(video, app, canEdit,
                        onDownload = onDownload.takeIf { download == null && app.downloadedVideo(video) == null },
                        onDelete = download?.let { { confirmDelete = true } },
                        onWebsite = if (download == null && !app.downloadsOnly) {
                            { openUrl(video.talk?.link ?: "https://www.youtube.com/watch?v=${video.id}") }
                        } else null)
                    TalkTags(video, maxLines = 3)
                    if (app.details.isNotBlank()) VideoDescription(app.details)
                }
            }
            for ((title, videos) in listOf("Autoplay" to autoplay, "Up next" to upcoming)) {
                if (videos.isEmpty()) continue
                item {
                    HorizontalDivider(Modifier.padding(bottom = 12.dp))
                    Text(title, style = MaterialTheme.typography.titleLarge)
                }
                items(videos, key = Video::storageId) { next ->
                    NextVideoRow(next, app, canEdit, (!app.downloadsOnly && !next.localOnly && online) || app.downloadedVideo(next) != null)
                }
            }
        }
        if (confirmDelete && download != null) {
            Confirm("Delete download?", "${video.title} · ${download.quality.label}", "Delete", { confirmDelete = false }) {
                confirmDelete = false
                if (app.playing?.storageId == video.storageId) app.closePlayer()
                app.removeDownload(download)
            }
        }
    }

    private fun openUrl(value: String) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(value))) }
    }
}

@Composable
private fun VideoDescription(description: String) {
    var expanded by rememberSaveable(description) { mutableStateOf(false) }
    var clipped by remember(description) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        Text(description, maxLines = if (expanded) Int.MAX_VALUE else 3, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodyMedium,
            onTextLayout = { if (!expanded) clipped = it.hasVisualOverflow })
        if (expanded || clipped) {
            Text(if (expanded) "Show less" else "Show more", Modifier.align(Alignment.End)
                .oabosClickable { expanded = !expanded },
                color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
        }
    }
}

internal fun videosAfter(current: String, source: List<Video>): List<Video> {
    val videos = source.distinctBy(Video::id)
    val index = videos.indexOfFirst { it.id == current }
    return if (index < 0) videos else videos.drop(index + 1) + videos.take(index)
}

internal fun upcomingVideos(current: String, queue: List<Video>, playlist: List<Video>): List<Video> {
    val index = playlist.indexOfFirst { it.id == current }
    val later = if (index < 0) emptyList() else playlist.drop(index + 1)
    return (videosAfter(current, queue) + later).filterNot { it.id == current }.distinctBy(Video::id)
}

@Composable
private fun NextVideoRow(video: Video, app: AppController, canEdit: Boolean, playable: Boolean) {
    val queued = app.feed?.queue?.any { it.id == video.id } == true
    Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surface) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).oabosClickable(enabled = playable) { app.playNext(video) }.padding(10.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(Modifier.width(108.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp))) {
                    AsyncImage(video.thumbnail, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    VideoDurationBadge(video, app, 4.dp)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(video.title, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleMedium)
                    VideoByline(video)
                }
            }
            if (video.synced) ToolButton(enabled = canEdit, onClick = { app.toggleQueue(video) }) {
                Icon(painterResource(R.drawable.ic_library),
                    if (queued) "Remove from autoplay" else "Add to autoplay",
                    tint = if (queued) MaterialTheme.colorScheme.primary else LocalContentColor.current)
            }
        }
    }
}

@Composable
private fun online(): Boolean {
    val context = LocalContext.current
    val network = remember { context.getSystemService(ConnectivityManager::class.java) }
    var connected by remember { mutableStateOf(network.activeNetwork != null) }
    DisposableEffect(network) {
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(current: Network) { handler.post { connected = true } }
            override fun onLost(current: Network) { handler.post { connected = network.activeNetwork != null } }
        }
        network.registerDefaultNetworkCallback(callback)
        onDispose { network.unregisterNetworkCallback(callback) }
    }
    return connected
}

@Composable
private fun SignIn(app: AppController, account: Account?, online: Boolean, onBack: () -> Unit, openUrl: (String) -> Unit) {
    val context = LocalContext.current
    var server by rememberSaveable(account?.server) { mutableStateOf(account?.server ?: "https://oabos.de") }
    var username by rememberSaveable(account?.username) { mutableStateOf(account?.username.orEmpty()) }
    var password by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var invite by remember { mutableStateOf("") }
    var registering by rememberSaveable { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
        contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 440.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                BrandMark(66.dp)
                Text(stringResource(R.string.app_name), style = MaterialTheme.typography.displaySmall)
            }
            OutlinedCard(shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(if (registering) "Create an account" else "Sign in to your feed",
                        style = MaterialTheme.typography.headlineSmall)
                    if (app.issue.isNotBlank()) Text(app.issue, color = MaterialTheme.colorScheme.error)
                    OutlinedTextField(server, { server = it }, Modifier.fillMaxWidth(), label = { Text("Server URL") },
                        singleLine = true, shape = RoundedCornerShape(12.dp),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next))
                    OutlinedTextField(username, { username = it }, Modifier.fillMaxWidth(), label = { Text("Username") },
                        singleLine = true, shape = RoundedCornerShape(12.dp),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next))
                    PasswordField(password, { password = it }, "Password")
                    AnimatedVisibility(registering, enter = fadeIn(tween(150)), exit = fadeOut(tween(90))) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            PasswordField(confirm, { confirm = it }, "Confirm password")
                            OutlinedTextField(invite, { invite = it }, Modifier.fillMaxWidth(),
                                label = { Text("Invitation token") }, singleLine = true, shape = RoundedCornerShape(12.dp))
                        }
                    }
                    PrimaryButton(
                        enabled = online && !app.busy && username.isNotBlank() && password.isNotEmpty() &&
                            (!registering || (password == confirm && invite.isNotBlank())),
                        onClick = {
                            val fields = if (registering) mapOf("auth_action" to "register", "password" to password,
                                "confirm_password" to confirm, "invite_token" to invite)
                            else mapOf("auth_action" to "login", "password" to password)
                            app.authenticate(server, username, fields) {
                                password = ""
                                confirm = ""
                                onBack()
                            }
                        },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
                    ) {
                        if (app.busy) {
                            LoadingPulse(MaterialTheme.colorScheme.primary, Modifier.padding(end = 10.dp))
                            Text(if (registering) "Creating account" else "Signing in")
                        } else {
                            Text(if (registering) "Create account" else "Sign in")
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                        ActionButton(onClick = { registering = !registering; app.dismissIssue() }) {
                            Text(if (registering) "Back to sign in" else "Create account")
                        }
                    }
                }
            }
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                ActionButton(onClick = { runCatching { OabosClient(server).url }.getOrNull()?.let(openUrl) }) {
                    Text("Open OAbos website")
                }
                if (account != null) ActionButton(onClick = onBack) { Text("Back to library") }
                ActionButton(onClick = { context.startActivity(Intent(context, AppUpdateActivity::class.java)) }) { Text("App updates") }
            }
        }
    }
}

@Composable
internal fun PasswordField(value: String, update: (String) -> Unit, label: String) {
    OutlinedTextField(value, update, Modifier.fillMaxWidth(), label = { Text(label) },
        visualTransformation = PasswordVisualTransformation(), singleLine = true, shape = RoundedCornerShape(12.dp),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
}

@Composable
internal fun ChoiceChip(selected: Boolean, onClick: () -> Unit, label: String) {
    val source = remember { MutableInteractionSource() }
    FilterChip(
        selected = selected, onClick = onClick,
        label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        modifier = Modifier.widthIn(max = 220.dp).pressScale(source, .94f),
        shape = RoundedCornerShape(50), border = null, interactionSource = source,
        colors = FilterChipDefaults.filterChipColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            labelColor = MaterialTheme.colorScheme.onSurface,
            selectedContainerColor = MaterialTheme.colorScheme.primary,
            selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
        ),
    )
}

@Composable
private fun FeedChips(
    feed: Feed?, value: String, onFilter: (String) -> Unit,
    openQueue: () -> Unit, openFavorites: () -> Unit, openExplore: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ChoiceChip(value.isEmpty(), { onFilter("") }, "All")
        ChoiceChip(false, openQueue, "Autoplay")
        ChoiceChip(false, openFavorites, "Favorites")
        ChoiceChip(false, openExplore, "Explore")
        feed?.groups.orEmpty().forEach { group ->
            val id = "group:${group.id}"
            ChoiceChip(value == id, { onFilter(id) }, group.name)
        }
        feed?.channels.orEmpty().sortedBy { it.name.lowercase() }.forEach { channel ->
            val id = "channel:${channel.id}"
            ChoiceChip(value == id, { onFilter(id) }, channel.name)
        }
    }
}

@Composable
internal fun VideoList(
    videos: List<Video>, app: AppController, selecting: Boolean, selected: Map<String, Video>,
    canEdit: Boolean, onVideo: (Video) -> Unit, onDownload: (Video) -> Unit,
    reorder: ((Video, Int) -> Unit)? = null,
    state: LazyGridState = rememberLazyGridState(),
    onSelect: ((Video) -> Unit)? = null,
    highlightNew: Boolean = false,
    bottomPadding: Dp = 20.dp,
    onChannel: ((Channel) -> Unit)? = null,
    footer: (@Composable () -> Unit)? = null,
) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(278.dp), modifier = Modifier.fillMaxSize(),
        state = state,
        contentPadding = PaddingValues(bottom = bottomPadding),
        horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        if (videos.isEmpty() && !app.busy) item(span = { GridItemSpan(maxLineSpan) }) {
            EmptyState(R.drawable.ic_feed, "No videos")
        }
        items(videos, key = Video::storageId) { video ->
            Column(if (highlightNew) Modifier.animateItem() else Modifier) {
                VideoCard(video, app, selecting, video.id in selected, canEdit, { onVideo(video) }, { onDownload(video) },
                    onSelect?.let { select -> { select(video) } }, highlightNew && video.id in app.newVideoIds, onChannel)
                if (reorder != null) Row {
                    ActionButton(onClick = { reorder(video, -1) }) { Text("Up") }
                    ActionButton(onClick = { reorder(video, 1) }) { Text("Down") }
                }
            }
        }
        if (footer != null) item(span = { GridItemSpan(maxLineSpan) }) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { footer() }
        }
    }
}

@Composable
private fun VideoCard(
    video: Video, app: AppController, selecting: Boolean, selected: Boolean,
    canEdit: Boolean, play: () -> Unit, download: () -> Unit, select: (() -> Unit)?, isNew: Boolean,
    onChannel: ((Channel) -> Unit)?,
) {
    val progress = app.history[video.storageId]?.local?.fraction ?: 0f
    val downloaded = app.downloadedVideo(video) != null
    val imageAction = when {
        !selecting -> "Play"
        selected -> "Deselect"
        else -> "Select"
    }
    Column {
        VideoArtwork(video, app, video.thumbnail, progress, "$imageAction ${video.title}", play, select, isNew) {
            if (selecting) {
                Checkbox(selected, { play() },
                    Modifier.background(Color.Black.copy(alpha = .70f), RoundedCornerShape(50)))
            } else {
                VideoQuickActions(video, app, canEdit)
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (onChannel != null) VideoChannelAvatar(video, app, onChannel.takeUnless { selecting })
            Column(Modifier.weight(1f).oabosClickable(onLongClick = select, onClick = play)
                .padding(top = 10.dp, bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(video.title, style = MaterialTheme.typography.titleMedium,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                VideoByline(video)
                TalkTags(video)
            }
            if (!selecting && !downloaded) ToolButton(onClick = download) {
                Icon(painterResource(R.drawable.ic_download), "Download", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
internal fun VideoArtwork(
    video: Video, app: AppController, artwork: Any?, watchProgress: Float, actionDescription: String?,
    play: (() -> Unit)?, onLongPress: (() -> Unit)? = null, isNew: Boolean = false, actions: @Composable () -> Unit = {},
) {
    val progress by animateFloatAsState(watchProgress, tween(150), label = "Watch progress")
    Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(12.dp))
        .background(MaterialTheme.colorScheme.surfaceContainer)) {
        val imageModifier = Modifier.fillMaxSize()
        AsyncImage(artwork, actionDescription,
            if (play == null) imageModifier else imageModifier.oabosClickable(onLongClick = onLongPress, onClick = play),
            contentScale = ContentScale.Crop)
        if (isNew) Text("New", Modifier.align(Alignment.TopStart).padding(8.dp)
            .background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp), color = MaterialTheme.colorScheme.onPrimaryContainer,
            style = MaterialTheme.typography.labelMedium)
        VideoDurationBadge(video, app, 8.dp)
        if (progress > 0f) {
            LinearProgressIndicator(progress = { progress },
                modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(3.dp),
                trackColor = Color.White.copy(alpha = .25f))
        }
        Row(Modifier.align(Alignment.TopEnd).padding(4.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            actions()
        }
    }
}

@Composable
private fun BoxScope.VideoDurationBadge(video: Video, app: AppController, inset: Dp) {
    val label = app.videoDurationLabel(video)
    if (label.isBlank()) {
        val download = app.downloadedVideo(video)
        LaunchedEffect(app, app.account?.key, video.storageId, download?.job) { app.requestVideoDuration(video, download) }
    } else {
        Text(label, Modifier.align(AbsoluteAlignment.BottomRight).padding(inset)
            .background(Color.Black.copy(alpha = .8f), RoundedCornerShape(4.dp))
            .padding(horizontal = 5.dp, vertical = 2.dp), color = Color.White, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
internal fun VideoByline(
    video: Video, views: Long? = video.views,
    style: TextStyle = MaterialTheme.typography.bodySmall,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    val count = remember(views) {
        views?.let {
            val format = CompactDecimalFormat.getInstance(Locale.getDefault(), CompactDecimalFormat.CompactStyle.SHORT)
            format.maximumFractionDigits = 1
            "${format.format(it)} ${if (it == 1L) "view" else "views"}"
        }
    }
    val byline = listOfNotNull(video.channel.takeIf(String::isNotBlank), count).joinToString(" · ")
    if (byline.isNotBlank()) Text(byline, maxLines = 1, overflow = TextOverflow.Ellipsis,
        style = style, color = color)
}

@Composable
private fun VideoChannelAvatar(video: Video, app: AppController, onChannel: ((Channel) -> Unit)?) {
    if (video.channel.isBlank() && video.channelId.isBlank() && video.youtubeId.isBlank()) return
    val subscribed = app.feed?.channels.orEmpty().firstOrNull {
        (video.channelId.isNotBlank() && it.id == video.channelId) ||
            (video.youtubeId.isNotBlank() && it.youtubeId == video.youtubeId)
    }
    val youtubeId = video.youtubeId.ifBlank { subscribed?.youtubeId.orEmpty() }
    val channel = Channel(
        subscribed?.id ?: video.channelId,
        subscribed?.name ?: video.channel,
        youtubeId,
        subscribed?.avatar.orEmpty().ifBlank { if (youtubeId.isBlank()) "" else "/img/avatar.php?id=$youtubeId" },
    )
    val modifier = Modifier.size(48.dp).clip(CircleShape)
    Box(
        if (onChannel != null && (subscribed != null || youtubeId.isNotBlank())) {
            modifier.semantics { contentDescription = "Open channel ${channel.name}" }
                .oabosClickable { onChannel(channel) }
        } else modifier,
        contentAlignment = Alignment.Center,
    ) {
        ChannelPicture(channel.name, channel.avatar, app.account?.server.orEmpty(), 34.dp)
    }
}

@Composable
internal fun VideoQuickActions(video: Video, app: AppController, canEdit: Boolean) {
    if (video.localOnly) return
    val current = app.feed
    val favorite = current?.favorites?.any { it.id == video.id } == true
    val queued = current?.queue?.any { it.id == video.id } == true
    val editable = current != null && (canEdit || (!current.modern && !app.busy))
    ThumbnailAction(favorite, editable, { app.favorite(video) }) {
        Icon(Icons.Default.Favorite, if (favorite) "Remove favorite" else "Add to favorites", Modifier.size(19.dp))
    }
    val watched = app.isWatched(video)
    ThumbnailAction(watched, !watched, { app.markWatched(listOf(video)) }) {
        Icon(Icons.Default.Check, if (watched) "Watched" else "Mark as watched", Modifier.size(19.dp))
    }
    if (!video.synced) return
    ThumbnailAction(queued, editable, { app.toggleQueue(video) }) {
        Icon(painterResource(R.drawable.ic_library), if (queued) "Remove from autoplay" else "Add to autoplay",
            Modifier.size(20.dp))
    }
    ThumbnailAction(current?.tvQueue?.any { it.id == video.id } == true, canEdit, { app.toggleTvQueue(video) }) {
        Icon(painterResource(R.drawable.ic_tv), "TV watch list", Modifier.size(20.dp))
    }
}

@Composable
private fun ThumbnailAction(active: Boolean, enabled: Boolean, onClick: () -> Unit, icon: @Composable () -> Unit) {
    val color = if (active) MaterialTheme.colorScheme.primary else Color.Black.copy(alpha = .72f)
    ToolButton(onClick = onClick, enabled = enabled) {
        Surface(Modifier.size(34.dp), shape = RoundedCornerShape(50), color = color,
            contentColor = if (active) MaterialTheme.colorScheme.onPrimary else Color.White) {
            Box(contentAlignment = Alignment.Center) { icon() }
        }
    }
}

@Composable
internal fun EmptyState(icon: Int, message: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 36.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Surface(Modifier.size(52.dp), shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.primary.copy(alpha = .12f), contentColor = MaterialTheme.colorScheme.primary) {
            Box(contentAlignment = Alignment.Center) { Icon(painterResource(icon), null) }
        }
        Text(message, style = MaterialTheme.typography.titleMedium)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VideoActions(video: Video, app: AppController, canEdit: Boolean,
    onDownload: (() -> Unit)?, onDelete: (() -> Unit)?, onWebsite: (() -> Unit)?,
) {
    val current = app.feed
    val favorite = current?.favorites?.any { it.id == video.id } == true
    val queued = current?.queue?.any { it.id == video.id } == true
    val editable = current != null && (canEdit || (!current.modern && !app.busy))
    val onTv = current?.tvQueue?.any { it.id == video.id } == true
    val watched = app.isWatched(video)
    val activeColor = MaterialTheme.colorScheme.primary
    FlowRow {
        if (!video.localOnly) {
            if (video.synced) ToolButton(onClick = { app.toggleTvQueue(video) }, enabled = canEdit) {
                Icon(painterResource(R.drawable.ic_tv), if (onTv) "Remove from TV watch list" else "Watch on TV",
                    tint = if (onTv) activeColor else LocalContentColor.current)
            }
            ToolButton(onClick = { app.favorite(video) }, enabled = editable) {
                Icon(Icons.Default.Favorite, if (favorite) "Remove favorite" else "Add to favorites",
                    tint = if (favorite) activeColor else LocalContentColor.current)
            }
        }
        ToolButton(onClick = { app.markWatched(listOf(video)) }, enabled = !watched) {
            Icon(Icons.Default.Check, if (watched) "Watched" else "Mark as watched",
                tint = if (watched) activeColor else LocalContentColor.current)
        }
        if (video.synced) ToolButton(onClick = { app.toggleQueue(video) }, enabled = editable) {
            Icon(painterResource(R.drawable.ic_library), if (queued) "Remove from autoplay" else "Add to autoplay",
                tint = if (queued) activeColor else LocalContentColor.current)
        }
        if (onDownload != null) ToolButton(onClick = onDownload) {
            Icon(painterResource(R.drawable.ic_download), "Download")
        }
        if (onDelete != null) ToolButton(onClick = onDelete) {
            Icon(Icons.Default.Delete, "Delete download", tint = MaterialTheme.colorScheme.error)
        }
        if (onWebsite != null) ToolButton(onClick = onWebsite) {
            Icon(Icons.Default.PlayArrow, if (video.talk != null) "Open on media.ccc.de" else "Open in YouTube")
        }
    }
}

@Composable
private fun BatchVideoActions(
    videos: List<Video>, app: AppController, canEdit: Boolean, download: (List<Video>) -> Unit, done: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val feed = app.feed
    val editable = feed != null && (canEdit || (!feed.modern && !app.busy))
    Surface(color = MaterialTheme.colorScheme.surface) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("${videos.size} selected", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            ActionButton(onClick = done) { Text("Done") }
            Box {
                PrimaryButton(onClick = { expanded = true }, enabled = videos.isNotEmpty()) { Text("Actions") }
                DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                    fun run(action: () -> Unit) {
                        expanded = false
                        action()
                    }
                    val downloadable = videos.filter { app.downloadedVideo(it) == null }
                    DropdownMenuItem(text = { Text("Download") }, enabled = downloadable.isNotEmpty(),
                        onClick = { run { download(downloadable) } })
                    DropdownMenuItem(text = { Text("Mark as watched") }, enabled = videos.any { !app.isWatched(it) },
                        onClick = { run { app.markWatched(videos); done() } })
                    val lists = listOf(
                        Triple("favorites", feed?.favorites.orEmpty(), app::setFavorites),
                        Triple("autoplay", feed?.queue.orEmpty(), app::setQueued),
                        Triple("TV watch list", feed?.tvQueue.orEmpty(), app::setTvQueue),
                    )
                    val talksOnly = videos.none(Video::synced)
                    for ((name, list, change) in lists) {
                        if (talksOnly && name != "favorites") continue
                        val ids = list.map(Video::id).toSet()
                        val allowed = if (name == "TV watch list") canEdit else editable
                        if (videos.any { it.id !in ids }) DropdownMenuItem(
                            text = { Text("Add to $name") }, enabled = allowed,
                            onClick = { run { change(videos, true) } },
                        )
                        if (videos.any { it.id in ids }) DropdownMenuItem(
                            text = { Text("Remove from $name") }, enabled = allowed,
                            onClick = { run { change(videos, false) } },
                        )
                    }
                }
            }
        }
    }
}
