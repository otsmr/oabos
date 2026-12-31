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
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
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
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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
    val next by remember(video) { derivedStateOf { app.upcoming(video).firstOrNull() } }
    val playerFocus = remember { FocusRequester() }
    val playFocus = remember { FocusRequester() }
    var playerFocused by remember { mutableStateOf(false) }
    var focusControls by remember { mutableStateOf(false) }
    var controlsVisible by remember { mutableStateOf(false) }
    var showDetails by remember { mutableStateOf(false) }
    var interaction by remember { mutableIntStateOf(0) }
    var playing by remember { mutableStateOf(false) }
    var control by remember { mutableStateOf<((Boolean) -> Unit)?>(null) }
    var seek by remember { mutableStateOf<((Double) -> Unit)?>(null) }
    val resume = remember(video, file) { app.history[video.storageId]?.local?.resume ?: 0.0 }
    var position by remember { mutableStateOf(resume) }
    var duration by remember { mutableStateOf(video.durationSeconds.toDouble()) }

    val window = (context as? Activity)?.window
    DisposableEffect(window) {
        val keptAwake = (window?.attributes?.flags?.and(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) ?: 0) != 0
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            if (!keptAwake) window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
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

    LaunchedEffect(Unit) { playerFocus.requestFocus() }
    LaunchedEffect(controlsVisible, focusControls, control != null) {
        if (controlsVisible && focusControls && control != null) {
            withFrameNanos { }
            playFocus.requestFocus()
            focusControls = false
        }
    }
    LaunchedEffect(controlsVisible, playing, interaction, showDetails) {
        if (controlsVisible && playing && !showDetails) {
            delay(4500)
            hideControls()
        }
    }
    BackHandler {
        if (controlsVisible && canPlay) hideControls() else app.closePlayer()
    }

    if (showDetails) TvTalkDetails(video, app.detailViews ?: video.views, app.details) { showDetails = false }

    Box(Modifier.fillMaxSize().background(Color.Black).focusRequester(playerFocus)
        .onFocusChanged { playerFocused = it.isFocused }
        .onPreviewKeyEvent { event ->
            if (event.type != KeyEventType.KeyDown) false else {
                interaction++
                when (event.key) {
                    Key.MediaNext -> {
                        if (event.nativeKeyEvent.repeatCount == 0) next?.let(app::playNext)
                        true
                    }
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
        }.focusable().semantics {
            contentDescription = "Video player"
            stateDescription = video.title
        }) {
        if (canPlay && file == null && video.talk != null && app.stream == null) TalkLoading(app.streamIssue)
        else if (canPlay) VideoPlayer(
            video, file, resume, false, segments,
            { app.playing?.let { it.storageId != video.storageId && app.downloadedVideo(it) == null } ?: true },
            { seconds, length, sync -> app.record(video, seconds, length, sync) },
            { app.ended(video) }, { playing = it }, { control = it }, Modifier.fillMaxSize(),
            onSeekControl = { seek = it }, remoteMode = true,
            onProgress = { seconds, length -> position = seconds; duration = length }, stream = app.stream.takeIf { file == null },
        ) else Text("Connect to the internet to play this video.", Modifier.align(Alignment.Center), color = Color.White)

        AnimatedVisibility(controlsVisible, enter = fadeIn(), exit = fadeOut()) {
            Box(Modifier.fillMaxSize().semantics { contentDescription = "Playback controls" }) {
                Column(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .92f))))
                        .padding(start = 40.dp, end = 40.dp, top = 40.dp, bottom = 28.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (video.talk != null) {
                        Text(video.title, color = Color.White, style = MaterialTheme.typography.titleLarge,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        VideoByline(video, app.detailViews ?: video.views, MaterialTheme.typography.bodyMedium,
                            Color.White.copy(alpha = .75f))
                        TalkTags(video)
                    }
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
                        horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally)) {
                        TvPlaybackButton("Back to videos", onClick = app::closePlayer) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, null)
                        }
                        TvPlaybackButton("Rewind 10 seconds", seek != null, onClick = { seekBy(-10.0) }) { Text("−10") }
                        TvPlaybackButton(if (playing) "Pause" else "Play", control != null,
                            Modifier.focusRequester(playFocus), primary = true, onClick = ::togglePlayback) {
                            if (playing) Icon(painterResource(R.drawable.ic_pause), null, Modifier.size(32.dp))
                            else Icon(Icons.Default.PlayArrow, null, Modifier.size(32.dp))
                        }
                        TvPlaybackButton("Forward 10 seconds", seek != null, onClick = { seekBy(10.0) }) { Text("+10") }
                        TvPlaybackButton("Next video", next != null, onClick = { next?.let(app::playNext) }) {
                            Icon(painterResource(R.drawable.ic_skip_next), null)
                        }
                        if (video.talk != null) TvPlaybackButton("Description", app.details.isNotBlank(),
                            onClick = { showDetails = true }) { Icon(Icons.Default.Info, null) }
                    }
                }
            }
        }
    }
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
