package de.oabos.app

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.media3.common.Player
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OfflinePlaybackTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val context get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    @After
    fun clearSession() {
        SessionStore(context).clear()
        ProgressSync.stop(context)
        Downloads(context).apply {
            setParallelDownloads(1)
            saveDownloadQuality(Quality.STANDARD)
        }
    }

    @Test
    fun freshInstallShowsSignIn() {
        SessionStore(context).clear()
        ActivityScenario.launch(MainActivity::class.java).use {
            compose.waitUntil(10_000) {
                runCatching { compose.onNodeWithText("Sign in to your feed").assertIsDisplayed() }.isSuccess
            }
            compose.onNodeWithText("OAbos").assertIsDisplayed()
        }
    }

    @Test
    fun bundledDownloadEngineStartsOnAndroid() {
        val engine = YoutubeDL.getInstance()
        engine.init(context)
        FFmpeg.getInstance().init(context)
        val version = engine.execute(YoutubeDLRequest(emptyList()).addOption("--version"), redirectErrorStream = false)
        assertTrue(Regex("[0-9]{4}\\.[0-9]{2}\\.[0-9]{2}.*").matches(version.out.trim()))
    }

    @Test
    fun cachedAccountCanPlayDownloadWithUnavailableServer() {
        val account = Account("https://127.0.0.1:9/", "offline-test-${System.nanoTime()}", "Test viewer", emptyList())
        val video = Video("abcdefghijk", "Offline sample", "Test channel", "test-channel", "", 100, "", views = 33)
        val download = Download(video, Quality.AUDIO, "instrumentation-sample", DownloadState.READY,
            100, progress = 100, file = "media.wav")
        val file = File(Downloads(context).directory(account.key, download), download.file)
        file.parentFile?.mkdirs()
        writeSilentWav(file)
        val nextVideo = video.copy(id = "abcdefghijl", title = "Next sample", views = null)
        val sequel = download.copy(video = video.copy(id = "abcdefghijm", title = "Offline sequel"), job = "test-sequel", created = 50)
        val sequelFile = File(Downloads(context).directory(account.key, sequel), sequel.file)
        sequelFile.parentFile?.mkdirs()
        writeSilentWav(sequelFile)
        val active = Download(nextVideo, Quality.STANDARD, "test-active", DownloadState.RUNNING, 200,
            progress = 25, transfer = TransferProgress(TransferStage.VIDEO, 250, 1000, 100, 8))
        val store = AppStore.get(context)
        store.saveFeed(account.key, Feed(account.userId, listOf(video, nextVideo), listOf(Channel("test-channel", "Test channel")),
            null, JSONObject()))
        store.saveDownload(account.key, download)
        store.saveDownload(account.key, active)
        store.saveDownload(account.key, sequel)
        store.saveVideoDetails(account.key, video.id, VideoDetails("Description saved for offline playback", 33))
        SessionStore(context).save(account)

        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                compose.waitUntil(15_000) {
                    runCatching { compose.onNodeWithText("Downloads", substring = false).assertIsDisplayed() }.isSuccess
                }
                compose.onNodeWithText("OAbos").assertIsDisplayed()
                compose.onNodeWithContentDescription("Subscriptions").performClick()
                compose.onNodeWithText("All subscriptions").assertIsDisplayed().performClick()
                compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasContentDescription("Play Next sample"))
                compose.onNodeWithContentDescription("Play Next sample").performTouchInput { longClick() }
                compose.onNodeWithText("1 selected").assertIsDisplayed()
                compose.onNodeWithText("Actions").performClick()
                compose.onNodeWithText("Add to favorites").assertIsDisplayed()
                compose.onNodeWithText("Add to autoplay").assertIsDisplayed()
                compose.onNodeWithText("Add to TV watch list").assertIsDisplayed()
                compose.onNodeWithText("Mark as watched").performClick()
                compose.onNodeWithText("Next sample").assertDoesNotExist()
                compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Offline sample"))
                compose.onNodeWithContentDescription("Open channel Test channel").performClick()
                compose.onNodeWithText("Offline sample").performClick()
                compose.onNodeWithContentDescription("Open channel Test channel").assertIsDisplayed()
                compose.onNodeWithText("Test channel · 33 views").assertIsDisplayed()
                compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Description saved for offline playback"))
                compose.onNodeWithText("Description saved for offline playback").assertIsDisplayed()
                compose.onNodeWithText("Show more").assertDoesNotExist()
                compose.onNodeWithContentDescription("Back").performClick()
                compose.onNodeWithText("Downloads").performClick()
                compose.onNodeWithText("25%").assertIsDisplayed()
                compose.onNodeWithText("Retry now").assertIsDisplayed()
                compose.onNodeWithText("Parallel downloads").assertDoesNotExist()
                compose.onNodeWithContentDescription("Settings").performClick()
                compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Parallel downloads"))
                compose.onNodeWithText("Change").performClick()
                compose.onNodeWithText("3 downloads at a time").performClick()
                compose.onNodeWithText("3 at a time").assertIsDisplayed()
                compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Download quality"))
                compose.onNodeWithText("Download quality").performClick()
                compose.onNodeWithText("Up to 1080p").performClick()
                assertEquals(Quality.HIGH, Downloads(context).downloadQuality)
                compose.onNodeWithContentDescription("Back").performClick()
                compose.onNodeWithText("Downloaded").performClick()
                compose.onNodeWithText("Next sample").assertDoesNotExist()
                compose.onNodeWithText("Offline sample").performClick()
                compose.onNodeWithText("Playing download").assertIsDisplayed()
                compose.onNodeWithText("Download", substring = false).assertDoesNotExist()
                compose.onNodeWithText("Next sample").assertDoesNotExist()
                compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasContentDescription("Add to favorites"))
                compose.onNodeWithContentDescription("Add to favorites").assertIsDisplayed()
                compose.onAllNodesWithContentDescription("Add to autoplay")[0].assertIsDisplayed()
                compose.onNodeWithText("Autoplay", substring = false).assertDoesNotExist()
                compose.waitUntil(45_000) {
                    store.watchHistory(account.key)[video.id]?.watched == true
                }
                compose.onNodeWithContentDescription("Watched").assertIsDisplayed()
                compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Offline sequel"))
                compose.onNodeWithText("Offline sequel").assertIsDisplayed().performClick()
                compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasContentDescription("Delete download"))
                compose.onNodeWithContentDescription("Delete download").assertIsDisplayed().performClick()
                compose.onNodeWithText("Delete download?").assertIsDisplayed()
                compose.onNodeWithText("Cancel").performClick()
                assertTrue(sequelFile.isFile)
                compose.onNodeWithContentDescription("Delete download").performClick()
                compose.onNodeWithText("Delete", substring = false).performClick()
                compose.waitUntil(10_000) { store.download(account.key, sequel.id) == null && !sequelFile.exists() }
                compose.onNodeWithText("Playing download").assertDoesNotExist()
                assertTrue(file.isFile)
            }
        } finally {
            store.removeDownload(account.key, download.id)
            store.removeDownload(account.key, active.id)
            store.removeDownload(account.key, sequel.id)
            file.parentFile?.deleteRecursively()
            sequelFile.parentFile?.deleteRecursively()
        }
    }

    @Test
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun landscapeAndFullscreenKeepTheWholeVideoVisible() {
        val account = Account("https://127.0.0.1:9/", "fullscreen-test", "Test viewer", emptyList())
        val video = Video("abcdefghijk", "Landscape sample", "Test channel", "test-channel", "", 100, "")
        val download = Download(video, Quality.STANDARD, "landscape-test", DownloadState.READY,
            100, progress = 100, file = "media.mp4")
        val file = File(Downloads(context).directory(account.key, download), download.file)
        file.parentFile?.mkdirs()
        InstrumentationRegistry.getInstrumentation().context.assets.open("landscape-sample.mp4").use { input ->
            file.outputStream().use { input.copyTo(it) }
        }
        val store = AppStore.get(context)
        store.saveFeed(account.key, Feed(account.userId, listOf(video), emptyList(), null, JSONObject()))
        store.saveDownload(account.key, download)
        SessionStore(context).save(account)

        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                compose.waitUntil(15_000) {
                    runCatching { compose.onNodeWithText(video.title).assertIsDisplayed() }.isSuccess
                }
                compose.onNodeWithText(video.title).performClick()
                var originalPlayer: Player? = null
                compose.waitUntil(15_000) {
                    var decoded = false
                    scenario.onActivity {
                        originalPlayer = it.window.decorView.playerView()?.player
                        decoded = originalPlayer?.videoSize?.width == 320
                    }
                    decoded
                }
                scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
                compose.waitUntil(15_000) {
                    var landscape = false
                    scenario.onActivity { landscape = it.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE }
                    landscape
                }

                fun checkVideoFrame() {
                    compose.waitUntil(15_000) {
                        var fits = false
                        scenario.onActivity {
                            val view = it.window.decorView.playerView()
                            val frame = view?.findViewById<AspectRatioFrameLayout>(androidx.media3.ui.R.id.exo_content_frame)
                            val visible = Rect()
                            fits = frame != null && frame.height > 0 && frame.getGlobalVisibleRect(visible) &&
                                visible.width() == frame.width && visible.height() == frame.height &&
                                kotlin.math.abs(frame.width.toFloat() / frame.height - 16f / 9f) < .03f
                            view?.player?.let { assertSame(originalPlayer, it) }
                        }
                        fits
                    }
                }

                checkVideoFrame()
                compose.onNodeWithContentDescription("Enter fullscreen").performClick()
                compose.onNodeWithContentDescription("Enter fullscreen").assertDoesNotExist()
                compose.onNodeWithContentDescription("Exit fullscreen").assertDoesNotExist()
                compose.onNodeWithText(video.title).assertDoesNotExist()
                checkVideoFrame()
                scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                compose.onNodeWithContentDescription("Enter fullscreen").assertIsDisplayed()
                checkVideoFrame()
            }
        } finally {
            store.removeDownload(account.key, download.id)
            file.parentFile?.deleteRecursively()
        }
    }

    private fun View.playerView(): PlayerView? = when (this) {
        is PlayerView -> this
        is ViewGroup -> (0 until childCount).firstNotNullOfOrNull { getChildAt(it).playerView() }
        else -> null
    }

    private fun writeSilentWav(file: File) {
        val sampleRate = 8000
        val pcmSize = sampleRate * 2 * 7
        val wav = ByteBuffer.allocate(44 + pcmSize).order(ByteOrder.LITTLE_ENDIAN)
        wav.put("RIFF".toByteArray()).putInt(36 + pcmSize).put("WAVEfmt ".toByteArray())
        wav.putInt(16).putShort(1).putShort(1).putInt(sampleRate).putInt(sampleRate * 2)
        wav.putShort(2).putShort(16).put("data".toByteArray()).putInt(pcmSize)
        file.writeBytes(wav.array())
    }
}
