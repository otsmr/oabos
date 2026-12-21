package de.oabos.app

import android.app.Activity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ExploreFeedTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun phoneExplore() = checkExplore(MainActivity::class.java)
    @Test fun tvExplore() = checkExplore(TvActivity::class.java)

    private fun <T : Activity> checkExplore(activity: Class<T>) {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        assumeFalse(activity == MainActivity::class.java && context.isTelevision())
        val sessions = SessionStore(context)
        val previous = sessions.load()
        val account = Account("https://127.0.0.1:9/", "explore-test", "Test viewer", emptyList())
        val store = AppStore.get(context)
        val own = Channel("1", "Own", "UC" + "a".repeat(22))
        val shared = Channel("", "Discovered", "UC" + "b".repeat(22))
        val video = Video("explore0001", "New discovery", shared.name, "", "", 10, "", youtubeId = shared.youtubeId)
        val watched = video.copy(id = "explore0002", title = "Already watched")
        val followed = video.copy(id = "explore0003", title = "Already followed", youtubeId = own.youtubeId)
        store.saveFeed(account.key, Feed(account.userId, emptyList(), listOf(own), null, JSONObject()))
        store.saveProfiles(account.key, JSONArray().put(JSONObject().put("name", "Public viewer")
            .put("channels", JSONArray().put(shared.json()))))
        store.saveExploreFeed(account.key, listOf(followed, watched, video))
        store.applyWatched(account.key, listOf(watched.id))
        sessions.save(account)
        try {
            ActivityScenario.launch(activity).use {
                compose.waitUntil(15_000) {
                    runCatching { compose.onAllNodesWithText("Explore")[0].assertIsDisplayed() }.isSuccess
                }
                compose.onAllNodesWithText("Explore")[0].performClick()
                compose.onNodeWithText(video.title).assertIsDisplayed()
                compose.onNodeWithText(followed.title).assertDoesNotExist()
                compose.onNodeWithText(watched.title).assertDoesNotExist()
                compose.onNodeWithText("Profiles").performClick()
                compose.onNodeWithText("Public viewer").assertIsDisplayed()
                compose.onNodeWithText("Videos").performClick()
                compose.onNodeWithText(video.title).assertIsDisplayed()
            }
        } finally {
            if (previous == null) sessions.clear() else sessions.save(previous)
            ProgressSync.stop(context)
            SponsorBlockDownloadSync.stop(context, account.key)
        }
    }
}
