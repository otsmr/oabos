package de.oabos.app

import android.app.Activity
import android.net.ConnectivityManager
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.delay

@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun TvPlayerScreen(app: AppController, video: Video) {
    val context = LocalContext.current
    val account = app.account ?: return
    val download = app.playbackFile ?: app.downloadedVideo(video)
    val file = download?.let { app.downloads.media(account.key, it) }
    val online = context.getSystemService(ConnectivityManager::class.java).activeNetwork != null
    val canPlay = file != null || (!app.downloadsOnly && online)
    val segments = rememberSponsorSegments(context, account.key, video.id, app.sponsorBlockEnabled, canPlay, online)
    val playerFocus = remember { FocusRequester() }
    val playFocus = remember { FocusRequester() }
    var playerFocused by remember { mutableStateOf(false) }
    var focusControls by remember { mutableStateOf(false) }
    var controlsVisible by remember { mutableStateOf(true) }
    var settings by remember { mutableStateOf(false) }
    var interaction by remember { mutableIntStateOf(0) }
    var playing by remember { mutableStateOf(false) }
    var control by remember { mutableStateOf<((Boolean) -> Unit)?>(null) }
    var seek by remember { mutableStateOf<((Double) -> Unit)?>(null) }
    var position by remember { mutableStateOf(app.history[video.storageId]?.local?.resume ?: 0.0) }
    var duration by remember { mutableStateOf(video.durationSeconds.toDouble()) }

    val window = (context as? Activity)?.window
    DisposableEffect(window) {
        val keptAwake = (window?.attributes?.flags?.and(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) ?: 0) != 0
        if (window != null) {
            WindowCompat.setDecorFitsSystemWindows(window, false)
            WindowCompat.getInsetsController(window, window.decorView).apply {
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsetsCompat.Type.systemBars())
            }
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            if (window != null) {
                if (!keptAwake) window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                WindowCompat.setDecorFitsSystemWindows(window, true)
                WindowCompat.getInsetsController(window, window.decorView).show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    fun showControls(focus: Boolean = false) {
        controlsVisible = true
        interaction++
        if (focus) focusControls = true
    }
    fun hideControls() {
        focusControls = false
        controlsVisible = false
        playerFocus.requestFocus()
    }
    fun seekBy(seconds: Double) {
        seek?.invoke(seconds)
        showControls()
    }
    fun togglePlayback() {
        control?.invoke(!playing)
        showControls()
    }

    LaunchedEffect(control != null) {
        if (control != null) { withFrameNanos { }; playerFocus.requestFocus() }
    }
    LaunchedEffect(controlsVisible, focusControls, control != null) {
        if (controlsVisible && focusControls && control != null) {
            withFrameNanos { }
            playFocus.requestFocus()
            focusControls = false
        }
    }
    LaunchedEffect(playing) { if (!playing) controlsVisible = true }
    LaunchedEffect(controlsVisible, playing, interaction, settings) {
        if (controlsVisible && playing && !settings) {
            delay(4500)
            hideControls()
        }
    }
    BackHandler {
        if (controlsVisible) hideControls() else app.closePlayer()
    }

    Box(Modifier.fillMaxSize().background(Color.Black).focusRequester(playerFocus)
        .onFocusChanged { playerFocused = it.isFocused }
        .onPreviewKeyEvent { event ->
            if (event.type != KeyEventType.KeyDown) false else {
                interaction++
                when (event.key) {
                    Key.MediaPlayPause -> { togglePlayback(); true }
                    Key.MediaPlay -> { control?.invoke(true); showControls(); true }
                    Key.MediaPause -> { control?.invoke(false); showControls(); true }
                    Key.MediaFastForward -> { seekBy(10.0); true }
                    Key.MediaRewind -> { seekBy(-10.0); true }
                    else -> if (!playerFocused) false else when (event.key) {
                        Key.DirectionLeft -> { seekBy(-10.0); true }
                        Key.DirectionRight -> { seekBy(10.0); true }
                        Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> { togglePlayback(); true }
                        Key.DirectionDown, Key.DirectionUp -> { showControls(focus = true); true }
                        else -> false
                    }
                }
            }
        }.focusable().semantics { contentDescription = "Video player" }) {
        if (canPlay) VideoPlayer(
            video, file, app.history[video.storageId]?.local?.resume ?: 0.0, false, segments,
            { app.playing?.let { it.storageId != video.storageId && app.downloadedVideo(it) == null } ?: true },
            { seconds, length, sync -> app.record(video, seconds, length, sync) },
            { app.ended(video) }, { playing = it }, { control = it }, Modifier.fillMaxSize(),
            onSeekControl = { seek = it }, remoteMode = true,
            onProgress = { seconds, length -> position = seconds; duration = length },
        ) else Text("Download this video to watch offline.", Modifier.align(Alignment.Center), color = Color.White)

        AnimatedVisibility(controlsVisible, enter = fadeIn(), exit = fadeOut()) {
            Box(Modifier.fillMaxSize().semantics { contentDescription = "Playback controls" }) {
                Row(
                    Modifier.align(Alignment.TopCenter).fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = .85f), Color.Transparent)))
                        .padding(horizontal = 32.dp, vertical = 24.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp),
                ) {
                    TvPlaybackButton("Back to videos", onClick = app::closePlayer) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, null)
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("NOW PLAYING", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        Text(video.title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.headlineSmall, color = Color.White)
                        Text(video.channel, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = .75f))
                    }
                }
                Column(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .92f))))
                        .padding(start = 40.dp, end = 40.dp, top = 40.dp, bottom = 28.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(playbackTime(position), color = Color.White, style = MaterialTheme.typography.labelLarge)
                        Text(if (duration > 0) playbackTime(duration) else app.videoDurationLabel(video).ifBlank { "–:–" },
                            color = Color.White.copy(alpha = .75f), style = MaterialTheme.typography.labelLarge)
                    }
                    var timelineFocused by remember { mutableStateOf(false) }
                    val fraction = if (duration > 0) (position / duration).toFloat().coerceIn(0f, 1f) else 0f
                    Slider(
                        value = fraction,
                        onValueChange = { fraction -> seekBy(fraction * duration - position) },
                        enabled = seek != null && duration > 0,
                        modifier = Modifier.fillMaxWidth().height(28.dp)
                            .onFocusChanged { timelineFocused = it.isFocused }
                            .onPreviewKeyEvent { event ->
                                when (event.key) {
                                    Key.DirectionLeft, Key.DirectionRight -> {
                                        if (event.type == KeyEventType.KeyDown) seekBy(if (event.key == Key.DirectionLeft) -10.0 else 10.0)
                                        true
                                    }
                                    else -> false
                                }
                            }.semantics { contentDescription = "Playback position" },
                        colors = SliderDefaults.colors(
                            thumbColor = if (timelineFocused) MaterialTheme.colorScheme.primary else Color.White,
                            activeTrackColor = MaterialTheme.colorScheme.primary,
                            inactiveTrackColor = Color.White.copy(alpha = .25f),
                        ),
                        thumb = {
                            Box(Modifier.size(if (timelineFocused) 18.dp else 12.dp)
                                .background(if (timelineFocused) MaterialTheme.colorScheme.primary else Color.White, CircleShape))
                        },
                        track = {
                            Box(Modifier.fillMaxWidth().height(4.dp).background(Color.White.copy(alpha = .25f), CircleShape)) {
                                Box(Modifier.fillMaxHeight().fillMaxWidth(fraction).background(MaterialTheme.colorScheme.primary, CircleShape))
                            }
                        },
                    )
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        TvPlaybackButton("Rewind 10 seconds", seek != null, onClick = { seekBy(-10.0) }) { Text("−10") }
                        TvPlaybackButton(if (playing) "Pause" else "Play", control != null,
                            Modifier.focusRequester(playFocus), primary = true, onClick = ::togglePlayback) {
                            if (playing) Icon(painterResource(R.drawable.ic_pause), null, Modifier.size(32.dp))
                            else Icon(Icons.Default.PlayArrow, null, Modifier.size(32.dp))
                        }
                        TvPlaybackButton("Forward 10 seconds", seek != null, onClick = { seekBy(10.0) }) { Text("+10") }
                        val next = app.upcoming(video).firstOrNull()
                        TvPlaybackButton("Next video", next != null, onClick = { next?.let(app::playNext) }) {
                            Icon(painterResource(R.drawable.ic_skip_next), null)
                        }
                        Spacer(Modifier.weight(1f))
                        if (!video.localOnly) {
                            val favorite = app.feed?.favorites?.any { it.id == video.id } == true
                            TvPlaybackButton(if (favorite) "Remove favorite" else "Add to favorites",
                                online && !app.busy && !app.expired, onClick = { app.favorite(video); showControls() }) {
                                Icon(Icons.Default.Favorite, null,
                                    tint = if (favorite) MaterialTheme.colorScheme.primary else Color.White)
                            }
                        }
                        val watched = app.isWatched(video)
                        TvPlaybackButton(if (watched) "Watched" else "Mark as watched", !watched,
                            onClick = { app.markWatched(listOf(video)); showControls() }) {
                            Icon(Icons.Default.Check, null,
                                tint = if (watched) MaterialTheme.colorScheme.primary else Color.White)
                        }
                        if (download == null) TvPlaybackButton("Download", online, onClick = {
                            app.queueDownloads(listOf(video)) {}; showControls()
                        }) { Icon(painterResource(R.drawable.ic_download), null) }
                        TvPlaybackButton("Playback settings", onClick = { settings = true; showControls() }) {
                            Icon(Icons.Default.Settings, null)
                        }
                    }
                }
            }
        }
    }
    if (settings) AlertDialog(
        onDismissRequest = { settings = false; showControls(); playerFocus.requestFocus() },
        title = { Text("Playback settings") },
        text = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                Text("Skip sponsors with SponsorBlock", Modifier.weight(1f))
                Switch(app.sponsorBlockEnabled, { app.updateSponsorBlock(it) },
                    Modifier.semantics { contentDescription = "SponsorBlock" })
            }
        },
        confirmButton = {
            TextButton(onClick = { settings = false; showControls(); playerFocus.requestFocus() }) { Text("Done") }
        },
    )
}

private fun playbackTime(seconds: Double) = formatVideoDuration(seconds.toLong().coerceAtLeast(0)).ifBlank { "0:00" }

@Composable
private fun TvPlaybackButton(
    label: String, enabled: Boolean = true, modifier: Modifier = Modifier, primary: Boolean = false,
    onClick: () -> Unit, content: @Composable () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    FilledIconButton(
        onClick = onClick, enabled = enabled,
        modifier = modifier.size(if (primary) 64.dp else 48.dp).onFocusChanged { focused = it.isFocused }
            .border(2.dp, if (focused) Color.White else Color.Transparent, CircleShape)
            .semantics { contentDescription = label },
        colors = IconButtonDefaults.filledIconButtonColors(
            containerColor = when {
                primary -> MaterialTheme.colorScheme.primary
                focused -> Color.White.copy(alpha = .3f)
                else -> Color.White.copy(alpha = .12f)
            },
            contentColor = if (primary) MaterialTheme.colorScheme.onPrimary else Color.White,
            disabledContainerColor = Color.White.copy(alpha = .05f),
            disabledContentColor = Color.White.copy(alpha = .3f),
        ),
        content = content,
    )
}
