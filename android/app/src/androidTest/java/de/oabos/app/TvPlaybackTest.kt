package de.oabos.app

import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TvPlaybackTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun tvFeedCardsShowMetadataAndNavigateWithTheRemote() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val sessions = SessionStore(context)
        val previousAccount = sessions.load()
        val account = Account("https://127.0.0.1:9/", "tv-grid-test", "TV viewer", emptyList())
        val videos = (0..5).map { index ->
            Video("gridtest00$index", "Grid sample $index", "Test channel", "", "", 100, "",
                durationSeconds = 90, views = 123)
        }
        AppStore.get(context).saveFeed(account.key, Feed(account.userId, videos, emptyList(), null, JSONObject()))
        sessions.save(account)
        try {
            ActivityScenario.launch(TvActivity::class.java).use {
                compose.waitUntil(15_000) { runCatching { compose.onNodeWithText("Feed").assertIsDisplayed() }.isSuccess }
                compose.onNodeWithText("Feed").performClick()
                val first = compose.onNodeWithContentDescription("Play Grid sample 0")
                val second = compose.onNodeWithContentDescription("Play Grid sample 1")
                first.assertIsDisplayed()
                second.assertIsDisplayed()
                val firstBounds = first.fetchSemanticsNode().boundsInRoot
                val secondBounds = second.fetchSemanticsNode().boundsInRoot
                assertTrue("Videos should form columns rather than full-width rows",
                    secondBounds.left > firstBounds.right && secondBounds.top == firstBounds.top)
                // Switch the touch-capable emulator into remote/keyboard input mode.
                InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
                first.performSemanticsAction(SemanticsActions.RequestFocus) { it() }
                first.assertIsFocused()
                InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
                second.assertIsFocused()
                // OK on the card starts playback without a separate Play button.
                InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
                compose.waitUntil(5000) {
                    runCatching { compose.onNodeWithContentDescription("Video player").assertIsDisplayed() }.isSuccess
                }
                compose.onNodeWithText("Grid sample 1").assertIsDisplayed()
            }
        } finally {
            if (previousAccount == null) sessions.clear() else sessions.save(previousAccount)
            ProgressSync.stop(context)
            SponsorBlockDownloadSync.stop(context, account.key)
        }
    }

    @Test
    fun tvUsesTheSharedPlayerWithSponsorSkippingAndRemoteControls() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val previousSponsorBlock = SponsorBlock.enabled(context)
        SponsorBlock.setEnabled(context, true)
        val account = Account("https://127.0.0.1:9/", "tv-playback-test", "TV viewer", emptyList())
        val video = Video("abcdefghijk", "TV offline sample", "Test channel", "", "", 100, "", durationSeconds = 60, views = 123)
        val download = Download(video, Quality.AUDIO, "tv-test", DownloadState.READY, 100, progress = 100, file = "media.wav")
        val file = File(Downloads(context).directory(account.key, download), download.file)
        file.parentFile?.mkdirs()
        val size = 8000 * 2 * 60
        val wav = ByteBuffer.allocate(44 + size).order(ByteOrder.LITTLE_ENDIAN)
        wav.put("RIFF".toByteArray()).putInt(36 + size).put("WAVEfmt ".toByteArray())
        wav.putInt(16).putShort(1).putShort(1).putInt(8000).putInt(16000).putShort(2).putShort(16)
        wav.put("data".toByteArray()).putInt(size)
        file.writeBytes(wav.array())
        val store = AppStore.get(context)
        store.record(account.key, video, 0.0, 60.0)
        store.saveFeed(account.key, Feed(account.userId, listOf(video), emptyList(), null, JSONObject(), tvQueue = listOf(video)))
        store.saveDownload(account.key, download)
        store.saveSponsorSegments(account.key, video.id, SponsorSegments(System.currentTimeMillis(), listOf(SponsorSegment(1.0, 5.0, 60.0))))
        SessionStore(context).save(account)
        try {
            ActivityScenario.launch(TvActivity::class.java).use { scenario ->
                compose.waitUntil(15_000) { runCatching { compose.onNodeWithText("TV offline sample").assertIsDisplayed() }.isSuccess }
                compose.onNodeWithText("1:00").assertIsDisplayed()
                compose.onNodeWithText("Test channel · 123 views").assertIsDisplayed()
                compose.onNodeWithContentDescription("Play TV offline sample").performClick()
                var player: Player? = null
                compose.waitUntil(15_000) {
                    scenario.onActivity { player = it.window.decorView.tvPlayer()?.player }
                    player != null
                }
                compose.waitForIdle()
                scenario.onActivity { activity ->
                    val decor = activity.window.decorView
                    val playerView = requireNotNull(decor.tvPlayer())
                    val location = IntArray(2)
                    playerView.getLocationInWindow(location)
                    assertEquals("Player must begin at the left edge", 0, location[0])
                    assertEquals("Player must begin at the top edge", 0, location[1])
                    assertEquals("Player must fill the window width", decor.width, playerView.width)
                    assertEquals("Player must fill the window height", decor.height, playerView.height)
                    val insets = requireNotNull(ViewCompat.getRootWindowInsets(decor))
                    assertFalse("System bars must be hidden during TV playback", insets.isVisible(WindowInsetsCompat.Type.systemBars()))
                }
                // Skipping 1–5 must advance before five seconds elapse.
                compose.waitUntil(4_000) {
                    var skipped = false
                    scenario.onActivity { skipped = (player?.currentPosition ?: 0) >= 5000 }
                    skipped
                }
                val instrumentation = InstrumentationRegistry.getInstrumentation()
                compose.onNodeWithContentDescription("Video player").assertIsFocused()
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_MEDIA_PAUSE)
                compose.waitUntil(3000) {
                    var paused = false
                    scenario.onActivity { paused = player?.playWhenReady == false }
                    paused
                }
                if (InstrumentationRegistry.getArguments().getString("screenshots") == "true") {
                    compose.waitForIdle()
                    File(context.cacheDir, "tv-player-controls.png").outputStream().use { output ->
                        instrumentation.uiAutomation.takeScreenshot().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output)
                    }
                }
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
                compose.waitUntil(3000) {
                    var sought = false
                    scenario.onActivity { sought = (player?.currentPosition ?: 0) >= 14000 }
                    sought
                }
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_MEDIA_PLAY)
                compose.waitUntil(3000) {
                    var resumed = false
                    scenario.onActivity { resumed = player?.playWhenReady == true }
                    resumed
                }
                compose.waitUntil(6500) {
                    runCatching { compose.onNodeWithContentDescription("Playback controls").assertDoesNotExist() }.isSuccess
                }
                compose.onNodeWithContentDescription("Video player").assertIsFocused()
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
                compose.onNodeWithContentDescription("Pause").assertIsFocused()
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
                compose.waitUntil(3000) {
                    var paused = false
                    scenario.onActivity { paused = player?.playWhenReady == false }
                    paused
                }
                compose.onNodeWithContentDescription("Playback position")
                    .performSemanticsAction(SemanticsActions.RequestFocus) { it() }
                var beforeSeek = 0L
                scenario.onActivity { beforeSeek = player?.currentPosition ?: 0L }
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT)
                compose.waitUntil(3000) {
                    var sought = false
                    scenario.onActivity { sought = (player?.currentPosition ?: beforeSeek) <= beforeSeek - 9000 }
                    sought
                }
                // Back dismisses the overlay first, then returns to the grid.
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                compose.waitUntil(3000) {
                    runCatching { compose.onNodeWithContentDescription("Playback controls").assertDoesNotExist() }.isSuccess
                }
                compose.onNodeWithContentDescription("Video player").assertIsDisplayed()
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                compose.onNodeWithText("TV offline sample").assertIsDisplayed()
            }
        } finally {
            SessionStore(context).clear()
            ProgressSync.stop(context)
            SponsorBlockDownloadSync.stop(context, account.key)
            SponsorBlock.setEnabled(context, previousSponsorBlock)
            store.removeDownload(account.key, download.id)
            file.parentFile?.deleteRecursively()
        }
    }

    private fun View.tvPlayer(): PlayerView? = when (this) {
        is PlayerView -> this
        is ViewGroup -> (0 until childCount).firstNotNullOfOrNull { getChildAt(it).tvPlayer() }
        else -> null
    }
}
