package de.oabos.app

import java.io.IOException
import java.time.OffsetDateTime
import java.util.concurrent.TimeUnit
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

/** What a recording from media.ccc.de has on top of a YouTube video. */
data class Talk(val event: String, val tags: List<String>, val language: String, val link: String) {
    fun json() = JSONObject().put("event", event).put("tags", JSONArray(tags)).put("language", language).put("link", link)

    companion object {
        fun read(value: JSONObject) = Talk(
            value.text("event"), value.optJSONArray("tags").strings(), value.text("language"), value.text("link"),
        )
    }
}

data class Conference(
    val acronym: String, val title: String, val slug: String, val logo: String, val released: Long,
) {
    val congress: Boolean get() = slug.startsWith("congress/")

    fun json() = JSONObject().put("acronym", acronym).put("title", title).put("slug", slug)
        .put("logo_url", logo).put("released", released)

    companion object {
        fun read(value: JSONObject) = Conference(
            value.text("acronym"), value.text("title").ifBlank { value.text("acronym") }, value.text("slug"),
            value.text("logo_url").takeUnless { it.endsWith("/unknown.png") }.orEmpty(),
            value.optLong("released").takeIf { it > 0 } ?: epochSeconds(value.text("event_last_released_at")),
        )
    }
}

internal data class Recording(
    val url: String, val mime: String, val language: String, val folder: String, val height: Int,
) {
    val video: Boolean get() = mime.startsWith("video/")
    val audio: Boolean get() = mime.startsWith("audio/")
}

internal data class CccEvent(val details: VideoDetails, val recordings: List<Recording>)

internal fun epochSeconds(value: String): Long =
    runCatching { OffsetDateTime.parse(value).toEpochSecond() }.getOrDefault(0)

private val congressNumber = Regex("""^(\d+)c3""", RegexOption.IGNORE_CASE)
private val congressReference = Regex("""(\d+)c3""", RegexOption.IGNORE_CASE)

// Old congresses were published years later, so their release date says nothing about their order.
internal fun sortConferences(conferences: List<Conference>): List<Conference> = conferences.sortedWith(
    compareByDescending<Conference> { if (it.congress) congressReference.find(it.acronym)?.groupValues?.get(1)?.toInt() ?: 0 else 0 }
        .thenBy { congressNumber.matchEntire(it.acronym) == null }
        .thenByDescending { it.released }.thenBy { it.title },
)

private val talkCode = Regex("[A-Z0-9]{6}")

/** Leaves out the scheduling codes, years and language markers that media.ccc.de keeps among the tags. */
internal fun talkTags(tags: List<String>, acronym: String): List<String> = tags.filterIndexed { index, tag ->
    tag.isNotBlank() && tag != "import" && tag.any { !it.isDigit() } &&
        !tag.equals(acronym, ignoreCase = true) && !tag.startsWith("$acronym-", ignoreCase = true) &&
        !(index == 0 && talkCode.matches(tag))
}.distinct()

internal fun JSONObject.talk(acronym: String, conference: String): Video {
    val seconds = optLong("duration").takeIf { it > 0 } ?: optLong("length")
    return Video(
        getString("guid"), text("title"), optJSONArray("persons").strings().joinToString(", "), "",
        text("poster_url").ifBlank { text("thumb_url") }, epochSeconds(text("date").ifBlank { text("release_date") }),
        formatVideoDuration(seconds), seconds, views = viewCount(),
        talk = Talk(conference, talkTags(optJSONArray("tags").strings(), acronym), text("original_language"), text("frontend_link")),
    )
}

internal fun JSONObject.cccEvent() = CccEvent(
    VideoDetails(text("description").trim(), viewCount()),
    optJSONArray("recordings").objects().map {
        Recording(it.text("recording_url"), it.text("mime_type"), it.text("language"), it.text("folder"), it.optInt("height"))
    }.filter { it.url.startsWith("https://") && (it.video || it.audio) },
)

/**
 * Picks the recording for a quality: the speaker's own language rather than an interpretation, H.264 because
 * every device decodes it, and the camera picture rather than the slides-only version.
 */
internal fun List<Recording>.pick(quality: Quality, language: String): Recording? {
    fun languageRank(recording: Recording) = when {
        recording.language == language -> 0
        language in recording.language.split('-') -> 1
        else -> 2
    }
    val sound = filter(Recording::audio).minWithOrNull(
        compareBy<Recording>(::languageRank).thenBy { it.mime != "audio/mpeg" },
    )
    if (quality == Quality.AUDIO && sound != null) return sound
    val videos = filter { it.video && "slides" !in it.folder }.ifEmpty { filter(Recording::video) }
    val fitting = videos.filter { it.height <= quality.height }
    val height = if (quality == Quality.AUDIO || fitting.isEmpty()) videos.minOfOrNull { it.height } else fitting.maxOf { it.height }
    return videos.filter { it.height == height }.minWithOrNull(
        compareBy<Recording> { it.mime != "video/mp4" }.thenBy { "av01" in it.mime }.thenBy(::languageRank),
    ) ?: sound
}

internal object CccClient {
    private val base = "https://api.media.ccc.de/public/".toHttpUrl()
    private val http = OkHttpClient.Builder().callTimeout(40, TimeUnit.SECONDS).build()

    private fun get(client: OkHttpClient, vararg path: String): JSONObject {
        val url = base.newBuilder().apply { path.forEach(::addPathSegment) }.build()
        return client.newCall(Request.Builder().url(url).build()).execute().use { response ->
            if (!response.isSuccessful) throw IOException("media.ccc.de returned HTTP ${response.code}.")
            JSONObject(response.body?.string() ?: throw IOException("media.ccc.de returned an empty response."))
        }
    }

    fun conferences(): List<Conference> = sortConferences(
        get(http, "conferences").optJSONArray("conferences").objects().map(Conference::read)
            .filter { it.acronym.isNotBlank() && it.released > 0 },
    )

    fun talks(conference: Conference): List<Video> = get(http, "conferences", conference.acronym)
        .optJSONArray("events").objects().map { it.talk(conference.acronym, conference.title) }
        .distinctBy(Video::id).sortedWith(compareByDescending<Video> { it.views ?: 0 }.thenBy { it.title })

    fun event(id: String, client: OkHttpClient = http): CccEvent = get(client, "events", id).cccEvent()
}
