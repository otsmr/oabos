package de.oabos.app

import android.os.SystemClock
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayInputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONObject
import org.json.JSONTokener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class YouTubePlaybackPolicyTest {
    @Test
    fun originalAudioAndNoCaptionsSurviveYoutubeResettingItsPreferences() {
        checkEmbed("https://www.youtube-nocookie.com/embed/fixture", "original") { state ->
            state.optInt("switches") >= 2 && state.optInt("captionClears") >= 2 &&
                state.optString("audio") == "en.4" && state.optString("captions") == "none"
        }
    }

    @Test
    fun unknownOriginalTrackIsNeverGuessedFromTrackOrderOrDefaultLanguage() {
        val state = checkEmbed("https://www.youtube-nocookie.com/embed/fixture", "unknown") {
            it.optInt("captionClears") > 0 && it.optString("captions") == "none"
        }
        assertEquals("de.3", state.getString("audio"))
        assertEquals(0, state.getInt("switches"))
    }

    @Test
    fun captionsAreHiddenEvenWithoutAudioOrCaptionPlayerApis() {
        val state = checkEmbed("https://www.youtube-nocookie.com/embed/fixture", "missing") {
            it.optString("captions") == "none"
        }
        assertEquals(0, state.getInt("switches"))
    }

    @Test
    fun hookDoesNotRunOnOtherOriginsOrNonEmbedPages() {
        for (url in listOf("https://unrelated.example/embed/fixture", "https://www.youtube-nocookie.com/watch")) {
            val state = checkEmbed(url, "original") { it.optLong("elapsed") >= 1200 }
            assertEquals("de.3", state.getString("audio"))
            assertEquals("block", state.getString("captions"))
            assertEquals(0, state.getInt("switches"))
        }
    }

    private fun checkEmbed(url: String, mode: String, ready: (JSONObject) -> Boolean): JSONObject {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var web: WebView
            var supported = false
            scenario.onActivity { activity ->
                web = WebView(activity).apply {
                    settings.javaScriptEnabled = true
                    webViewClient = object : WebViewClient() {
                        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                            val html = if (request.url.toString() == url) frameHtml(mode) else ""
                            return WebResourceResponse("text/html", "UTF-8", ByteArrayInputStream(html.toByteArray()))
                        }
                    }
                    supported = YouTubePlaybackPolicy.install(this)
                    loadDataWithBaseURL("https://de.oabos.test/", """
                        <html><body>
                        <script>window.addEventListener('message', event => { window.policyResult = event.data; });</script>
                        <iframe src="$url"></iframe>
                        </body></html>
                    """.trimIndent(), "text/html", "UTF-8", null)
                }
                activity.setContentView(web)
            }
            try {
                assumeTrue("This WebView must support document-start scripts", supported)
                val deadline = SystemClock.uptimeMillis() + 10_000
                var last: JSONObject? = null
                while (SystemClock.uptimeMillis() < deadline) {
                    val result = AtomicReference<JSONObject?>()
                    val received = CountDownLatch(1)
                    instrumentation.runOnMainSync {
                        web.evaluateJavascript("JSON.stringify(window.policyResult || null)") { raw ->
                            result.set(runCatching {
                                (JSONTokener(raw).nextValue() as? String)?.let(::JSONObject)
                            }.getOrNull())
                            received.countDown()
                        }
                    }
                    assertTrue("WebView did not return its policy state", received.await(2, TimeUnit.SECONDS))
                    last = result.get()
                    if (last != null && ready(last)) return last
                    SystemClock.sleep(50)
                }
                throw AssertionError("Playback policy did not reach the expected state: $last")
            } finally {
                scenario.onActivity { web.destroy() }
            }
        }
    }

    private fun frameHtml(mode: String) = """
        <html><body>
        <div id="movie_player"></div>
        <div class="ytp-caption-window-container" style="display:block">Unwanted subtitles</div>
        <script>
            const start = Date.now(), mode = '$mode';
            const dub = {getLanguageInfo: () => ({id: 'de.3', name: 'German'})};
            const original = {getLanguageInfo: () => ({id: 'en.4', name: mode === 'unknown' ? 'English' : 'English (original)'})};
            let current = dub, switches = 0, captionClears = 0, captionsActive = true, reset = false;
            const node = document.getElementById('movie_player');
            if (mode !== 'missing') Object.assign(node, {
                getAvailableAudioTracks: () => [dub, original],
                getAudioTrack: () => current,
                setAudioTrack: track => { current = track; switches++; },
                getVideoData: () => ({video_id: 'fixture'}),
                getOptions: () => captionsActive ? ['captions'] : [],
                setOption: () => {},
                unloadModule: () => { captionClears++; captionsActive = false; }
            });
            setInterval(() => {
                if (switches === 1 && !reset) {
                    reset = true;
                    current = dub;
                    captionsActive = true;
                    document.querySelector('.ytp-caption-window-container').remove();
                    const caption = document.createElement('div');
                    caption.className = 'ytp-caption-window-container';
                    caption.style.display = 'block';
                    document.body.appendChild(caption);
                }
                parent.postMessage({
                    audio: current.getLanguageInfo().id, switches, captionClears,
                    captions: getComputedStyle(document.querySelector('.ytp-caption-window-container')).display,
                    elapsed: Date.now() - start
                }, 'https://de.oabos.test');
            }, 100);
        </script></body></html>
    """.trimIndent()
}
