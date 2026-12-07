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
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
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
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TvPlaybackTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun tvUsesTheSharedPlayerWithSponsorSkippingAndRemoteControls() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val previousSponsorBlock = SponsorBlock.enabled(context)
        SponsorBlock.setEnabled(context, true)
        val account = Account("https://127.0.0.1:9/", "tv-playback-test", "TV viewer", emptyList())
        val video = Video("abcdefghijk", "TV offline sample", "Test channel", "", "", 100, "")
        val download = Download(video, Quality.AUDIO, "tv-test", DownloadState.READY, 100, progress = 100, file = "media.wav")
        val file = File(Downloads(context).directory(account.key, download), download.file)
        file.parentFile?.mkdirs()
        val size = 8000 * 2 * 30
        val wav = ByteBuffer.allocate(44 + size).order(ByteOrder.LITTLE_ENDIAN)
        wav.put("RIFF".toByteArray()).putInt(36 + size).put("WAVEfmt ".toByteArray())
        wav.putInt(16).putShort(1).putShort(1).putInt(8000).putInt(16000).putShort(2).putShort(16)
        wav.put("data".toByteArray()).putInt(size)
        file.writeBytes(wav.array())
        val store = AppStore.get(context)
        store.saveFeed(account.key, Feed(account.userId, listOf(video), emptyList(), null, JSONObject(), tvQueue = listOf(video)))
        store.saveDownload(account.key, download)
        store.saveSponsorSegments(account.key, video.id, SponsorSegments(System.currentTimeMillis(), listOf(SponsorSegment(1.0, 5.0, 30.0))))
        SessionStore(context).save(account)
        try {
            ActivityScenario.launch(TvActivity::class.java).use { scenario ->
                compose.waitUntil(15_000) { runCatching { compose.onNodeWithText("TV offline sample").assertIsDisplayed() }.isSuccess }
                compose.onNodeWithText("Play").performClick()
                var player: Player? = null
                compose.waitUntil(15_000) {
                    scenario.onActivity { player = it.window.decorView.tvPlayer()?.player }
                    player != null
                }
                // The sample is 30 seconds; skipping 1–5 must advance before five seconds elapse.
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
