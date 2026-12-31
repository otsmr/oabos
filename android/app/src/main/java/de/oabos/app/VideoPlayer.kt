package de.oabos.app

import android.content.ComponentName
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.SystemClock
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import java.io.File
import kotlinx.coroutines.delay
import org.json.JSONArray

private data class PlaybackSample(
    val seconds: Double, val duration: Double, val playing: Boolean, val ended: Boolean,
)

@Composable
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun VideoPlayer(
    video: Video,
    file: File?,
    resume: Double,
    inPip: Boolean,
    sponsorSegments: List<SponsorSegment>,
    stopWhenDisposed: () -> Boolean,
    onPosition: (seconds: Double, duration: Double, sync: Boolean) -> Unit,
    onEnded: () -> Unit,
    onPlaying: (Boolean) -> Unit,
    onPlaybackControl: (((Boolean) -> Unit)?) -> Unit,
    modifier: Modifier = Modifier,
    onSeekControl: (((Double) -> Unit)?) -> Unit = {},
    remoteMode: Boolean = false,
    onProgress: (seconds: Double, duration: Double) -> Unit = { _, _ -> },
    stream: String? = null,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val notifyPosition by rememberUpdatedState(onPosition)
    val notifyProgress by rememberUpdatedState(onProgress)
    val notifyEnded by rememberUpdatedState(onEnded)
    val notifyPlaying by rememberUpdatedState(onPlaying)
    val registerControl by rememberUpdatedState(onPlaybackControl)
    val registerSeek by rememberUpdatedState(onSeekControl)
    val stopPlayback by rememberUpdatedState(stopWhenDisposed)
    val activeSponsorSegments by rememberUpdatedState(sponsorSegments)
    val playbackError = if (file == null) "This video could not be played." else "This download could not be played."
    val start = remember(video.id, file, stream) { resume }
    var localPlayer by remember(video.id, file, stream) { mutableStateOf<MediaController?>(null) }
    var web by remember(video.id, file, stream) { mutableStateOf<WebView?>(null) }
    var sample by remember(video.id, file, stream) { mutableStateOf<PlaybackSample?>(null) }
    var error by remember(video.id, file, stream) { mutableStateOf("") }
    var started by remember(video.id, file, stream) { mutableStateOf(false) }
    var saved by remember(video.id, file, stream) { mutableStateOf<Double?>(null) }
    var ticks by remember(video.id, file, stream) { mutableStateOf(0) }
    var finished by remember(video.id, file, stream) { mutableStateOf(false) }
    val remoteSeek = remember(video.id, file, stream) { RemoteSeek() }
    var ready by remember(video.id, file, stream) { mutableStateOf(false) }
    var lastSponsorTarget by remember(video.id, file, stream) { mutableStateOf<Double?>(null) }

    DisposableEffect(video.id, file, stream) {
        val source = file?.let(Uri::fromFile) ?: stream?.let(Uri::parse) ?: return@DisposableEffect onDispose {}
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val connection = MediaController.Builder(context, token).buildAsync()
        val mediaId = if (file == null) "${video.id}:$source" else "${video.id}:${file.parentFile?.name}:${file.name}"
        var attached = true
        connection.addListener({
            if (attached) runCatching {
                val controller = connection.get()
                if (controller.currentMediaItem?.mediaId != mediaId) {
                    val media = MediaItem.Builder().setMediaId(mediaId).setUri(source)
                        .setMediaMetadata(MediaMetadata.Builder().setTitle(video.title).setArtist(video.channel).build())
                        .build()
                    // Recordings with interpretations have several audio tracks; without this the device language wins.
                    controller.trackSelectionParameters = controller.trackSelectionParameters.buildUpon()
                        .setPreferredAudioLanguage(video.talk?.language?.takeIf(String::isNotBlank)).build()
                    controller.setMediaItem(media, (start * 1000).toLong())
                    controller.prepare()
                    controller.play()
                }
                localPlayer = controller
            }.onFailure { error = playbackError }
        }, ContextCompat.getMainExecutor(context))
        onDispose {
            attached = false
            val controller = localPlayer
            if (stopPlayback() && controller?.currentMediaItem?.mediaId == mediaId) controller.clearMediaItems()
            MediaController.releaseFuture(connection)
        }
    }

    fun persist(sync: Boolean) {
        val value = sample ?: return
        if (!started || value.duration <= 0 || !value.seconds.isFinite() || !value.duration.isFinite()) return
        val seconds = if (value.ended) value.duration else value.seconds
        if (seconds == saved && !sync) return
        saved = seconds
        notifyPosition(seconds, value.duration, sync)
    }

    fun update(value: PlaybackSample, seek: (Double) -> Unit) {
        ready = true
        if (!remoteSeek.accept(value.seconds, value.duration, SystemClock.elapsedRealtime())) return
        if (value.playing) {
            val target = sponsorSkipTarget(activeSponsorSegments, value.seconds, value.duration)
            if (target != lastSponsorTarget) {
                lastSponsorTarget = target
                target?.let(seek)
            }
        }
        val previous = sample
        sample = value
        notifyProgress(value.seconds, value.duration)
        if (value.playing) started = true
        ticks++
        if (value.ended && started && !finished) {
            finished = true
            persist(true)
            notifyEnded()
        } else if (!finished && previous?.playing == true && !value.playing) {
            persist(true)
        } else if (!finished && ticks % 5 == 0 && value.playing) {
            persist(ticks % 15 == 0)
        }
        if (finished && value.playing && !value.ended) finished = false
    }

    DisposableEffect(localPlayer, web) {
        val player = localPlayer
        val observer = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                notifyPlaying(player.playWhenReady && player.playbackState != Player.STATE_ENDED)
            }
        }
        player?.addListener(observer)
        notifyPlaying(player?.playWhenReady == true && player.playbackState != Player.STATE_ENDED)
        if (player != null || web != null) registerControl { play ->
            if (player != null) {
                if (play && player.playbackState == Player.STATE_ENDED) player.seekToDefaultPosition()
                player.playWhenReady = play
            } else {
                val command = if (play) "oabosPlay" else "oabosPause"
                web?.evaluateJavascript("window.$command && window.$command()", null)
            }
        }
        if (remoteMode && (player != null || web != null)) registerSeek { delta ->
            val seconds = player?.currentPosition?.div(1000.0) ?: sample?.seconds ?: start
            val duration = sample?.duration ?: video.durationSeconds.toDouble()
            val target = remoteSeek.move(seconds, delta, duration)
            notifyProgress(target, duration)
        }
        onDispose {
            player?.removeListener(observer)
            registerControl(null)
            registerSeek(null)
        }
    }

    // Show each step immediately, but only ask the decoder to seek once per burst.
    val pendingSeek = remoteSeek.pending
    LaunchedEffect(remoteSeek, pendingSeek, ready) {
        if (pendingSeek == null || !ready) return@LaunchedEffect
        delay(180)
        if (remoteSeek.pending !== pendingSeek) return@LaunchedEffect
        val player = localPlayer
        val pendingTarget = pendingSeek.seconds
        pendingSeek.sentAt = SystemClock.elapsedRealtime()
        // A pause or exit can arrive before the first post-seek sample.
        sample = sample?.copy(seconds = pendingTarget, ended = false)
        if (player != null) player.seekTo((pendingTarget * 1000).toLong())
        else web?.evaluateJavascript("window.oabosSeek && window.oabosSeek($pendingTarget)", null)
    }

    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) persist(true)
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    DisposableEffect(video.id, file, stream) {
        onDispose {
            if (!finished) persist(true)
        }
    }

    LaunchedEffect(localPlayer, web) {
        while (true) {
            val player = localPlayer
            if (player != null) {
                if (player.playerError != null) error = playbackError
                if (player.duration != C.TIME_UNSET && player.duration > 0) {
                    update(PlaybackSample(player.currentPosition / 1000.0, player.duration / 1000.0,
                        player.isPlaying, player.playbackState == Player.STATE_ENDED)) { player.seekTo((it * 1000).toLong()) }
                }
            } else {
                web?.evaluateJavascript("window.oabosSample ? window.oabosSample() : null") { raw ->
                    if (raw == null || raw == "null") return@evaluateJavascript
                    runCatching { JSONArray(raw) }.getOrNull()?.let { data ->
                        val code = data.optInt(3)
                        if (code != 0) {
                            error = if (code == 2 || code == 100) "This video is unavailable."
                            else "YouTube could not play this video here."
                        }
                        val seconds = data.optDouble(0)
                        val duration = data.optDouble(1)
                        val state = data.optInt(2)
                        notifyPlaying(state == 1 || state == 3)
                        if (seconds.isFinite() && duration.isFinite() && duration > 0) {
                            update(PlaybackSample(seconds, duration, state == 1, state == 0)) {
                                web?.evaluateJavascript("window.oabosSeek && window.oabosSeek($it)", null)
                            }
                        }
                    }
                }
            }
            delay(1000)
        }
    }

    Box(modifier.background(Color.Black), contentAlignment = Alignment.Center) {
        val player = localPlayer
        if (player != null) {
            AndroidView(
                factory = {
                    PlayerView(it).apply {
                        if (remoteMode) { isFocusable = false; descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS }
                        resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                        this.player = player
                    }
                },
                update = { it.useController = !inPip && !remoteMode },
                onReset = null,
                onRelease = { it.player = null },
                modifier = Modifier.fillMaxSize(),
            )
        } else if (file != null || stream != null) {
            if (error.isBlank()) CircularProgressIndicator()
        } else {
            AndroidView(
                factory = { viewContext ->
                    WebView(viewContext).apply {
                        if (remoteMode) { isFocusable = false; isFocusableInTouchMode = false; descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS }
                        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT)
                        setBackgroundColor(AndroidColor.BLACK)
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                        settings.mediaPlaybackRequiresUserGesture = false
                        YouTubePlaybackPolicy.install(this)
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                                request.isForMainFrame
                        }
                        loadDataWithBaseURL("https://${context.packageName}/", playerHtml(
                            context.packageName, video.id, start.toInt(), remoteMode,
                        ), "text/html", "UTF-8", null)
                        web = this
                    }
                },
                onReset = null,
                onRelease = { it.stopLoading(); it.destroy() },
                modifier = if (remoteMode) Modifier.fillMaxSize() else Modifier.aspectRatio(16f / 9f),
            )
        }
        if (error.isNotEmpty()) Text(error, color = Color.White, modifier = Modifier.align(Alignment.Center))
    }
}

private fun playerHtml(packageName: String, id: String, position: Int, remoteMode: Boolean) = """
    <!doctype html>
    <html><head><meta name="viewport" content="width=device-width, initial-scale=1">
    <meta name="referrer" content="strict-origin-when-cross-origin">
    <style>html,body,#player,iframe{margin:0;width:100%;height:100%;background:#000;border:0}</style>
    </head><body><div id="player"></div>
    <script>
        let player, playbackError = 0;
        function disableCaptions(unload = true) {
            try { player?.setOption?.('captions', 'track', {}); } catch (_) {}
            if (unload) {
                try { player?.unloadModule?.('captions'); } catch (_) {}
            }
        }
        function onYouTubeIframeAPIReady() {
            player = new YT.Player('player', {
                host: 'https://www.youtube-nocookie.com',
                videoId: '$id',
                playerVars: {autoplay: 1, start: $position, playsinline: 1, rel: 0, fs: 0,
                             hl: 'en', cc_load_policy: 0,
                             controls: ${if (remoteMode) 0 else 1}, disablekb: ${if (remoteMode) 1 else 0},
                             origin: 'https://$packageName'},
                events: {
                    onReady: () => disableCaptions(),
                    onApiChange: () => disableCaptions(false),
                    onStateChange: event => { if (event.data === 1 || event.data === 5) disableCaptions(); },
                    onError: event => { playbackError = event.data; }
                }
            });
        }
        window.oabosSample = () => {
            return [player?.getCurrentTime?.() ?? null, player?.getDuration?.() ?? null,
                    player?.getPlayerState?.() ?? -1, playbackError];
        };
        window.oabosPlay = () => { player?.playVideo?.(); };
        window.oabosPause = () => { player?.pauseVideo?.(); };
        window.oabosSeek = (seconds) => { player?.seekTo?.(seconds, true); };
    </script><script src="https://www.youtube.com/iframe_api"></script></body></html>
""".trimIndent()
