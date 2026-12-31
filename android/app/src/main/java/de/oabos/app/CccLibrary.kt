package de.oabos.app

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONException

/** Conferences and talks from media.ccc.de. Everything loaded once stays available offline. */
class CccLibrary(context: Context, private val scope: CoroutineScope) {
    private val store = AppStore.get(context)
    private var job: Job? = null

    var conferences by mutableStateOf<List<Conference>>(emptyList())
        private set
    var conference by mutableStateOf<Conference?>(null)
        private set
    var talks by mutableStateOf<List<Video>>(emptyList())
        private set
    var allEvents by mutableStateOf(false)
        private set
    var loading by mutableStateOf(false)
        private set
    var issue by mutableStateOf("")
        private set

    val shownConferences: List<Conference> get() = if (allEvents) {
        conferences.sortedByDescending(Conference::released)
    } else conferences.filter(Conference::congress)

    fun showAllEvents(show: Boolean) { allEvents = show }

    fun enter() {
        if (conferences.isEmpty() && !loading) refresh()
    }

    fun open(value: Conference) {
        conference = value
        talks = emptyList()
        refresh()
    }

    fun close() {
        job?.cancel()
        loading = false
        issue = ""
        conference = null
        talks = emptyList()
        enter()
    }

    fun refresh() {
        val selected = conference
        job?.cancel()
        loading = true
        issue = ""
        job = scope.launch {
            try {
                if (selected == null) {
                    if (conferences.isEmpty()) conferences = withContext(Dispatchers.IO) { store.readConferences() }
                    conferences = withContext(Dispatchers.IO) { CccClient.conferences().also(store::saveConferences) }
                } else {
                    if (talks.isEmpty()) talks = withContext(Dispatchers.IO) { store.readTalks(selected.acronym) }
                    talks = withContext(Dispatchers.IO) {
                        CccClient.talks(selected).also { store.saveTalks(selected.acronym, it) }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: IOException) {
                issue = "media.ccc.de is unreachable. Check your connection."
            } catch (_: JSONException) {
                issue = "media.ccc.de sent an unexpected response."
            }
            loading = false
        }
    }
}
