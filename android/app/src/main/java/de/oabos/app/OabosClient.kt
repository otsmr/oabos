package de.oabos.app

import java.io.IOException
import java.util.concurrent.TimeUnit
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

internal val videoId = Regex("[A-Za-z0-9_-]{11}")

data class Video(
    val id: String,
    val title: String,
    val channel: String,
    val channelId: String,
    val thumbnail: String,
    val date: Long,
    val duration: String,
    val durationSeconds: Long = 0,
    val youtubeId: String = "",
    val views: Long? = null,
    val localOnly: Boolean = false,
    val talk: Talk? = null,
) {
    internal val storageId: String get() = when {
        localOnly -> "local:$id"
        talk != null -> "ccc:$id"
        else -> id
    }

    // Autoplay, the TV watch list and progress on the server only take YouTube videos; favorites also take talks.
    internal val synced: Boolean get() = !localOnly && talk == null

    fun json() = JSONObject()
        .put("id", id).put("title", title).put("channel", channel).put("channel_id", channelId)
        .put("thumbnail", thumbnail).put("date", date).put("duration_label", duration)
        .put("duration", durationSeconds.takeIf { it > 0 } ?: JSONObject.NULL)
        .put("youtube_id", youtubeId).put("views", views ?: JSONObject.NULL)
        .apply {
            if (localOnly) put("local_only", true)
            if (talk != null) put("talk", talk.json())
        }

    companion object {
        fun read(value: JSONObject) = Video(
            value.getString("id"), value.optString("title"), value.optString("channel"),
            value.optString("channel_id"), value.optString("thumbnail"), value.optLong("date"),
            value.optString("duration_label"), value.optLong("duration"), value.optString("youtube_id"),
            value.viewCount(), value.optBoolean("local_only"), value.optJSONObject("talk")?.let(Talk::read),
        )
    }
}

internal fun JSONObject.viewCount(): Long? = sequenceOf("views", "view_count")
    .map { optLong(it, -1) }.firstOrNull { it >= 0 }

internal fun JSONObject.videoDurations(ids: List<String>): Map<String, Long> {
    val durations = optJSONObject("durations") ?: return emptyMap()
    return buildMap {
        for (id in ids) {
            val seconds = durations.optLong(id)
            if (seconds > 0) put(id, seconds)
        }
    }
}

internal data class VideoDetails(val description: String, val views: Long?) {
    fun json() = JSONObject().put("description", description).put("views", views ?: JSONObject.NULL)

    fun withFallback(cached: VideoDetails?) = VideoDetails(
        description.ifBlank { cached?.description.orEmpty() }, views ?: cached?.views,
    )

    companion object {
        fun read(value: JSONObject) = VideoDetails(value.text("description"), value.viewCount())
    }
}

data class Cursor(val date: Long, val id: String) {
    fun json() = JSONObject().put("date", date).put("id", id)

    companion object {
        fun read(value: JSONObject?) = value?.let { Cursor(it.getLong("date"), it.getString("id")) }
    }
}

data class Channel(val id: String, val name: String, val youtubeId: String = "", val avatar: String = "") {
    fun json() = JSONObject().put("id", id).put("name", name).put("youtube_id", youtubeId).put("avatar", avatar)

    companion object {
        fun read(value: JSONObject) = Channel(
            value.text("id"), value.text("name"), value.text("youtube_id"), value.text("avatar"),
        )
    }
}

data class ChannelGroup(val id: String, val name: String, val channels: List<String>) {
    fun json() = JSONObject().put("id", id).put("name", name).put("channels", JSONArray(channels))

    companion object {
        fun read(value: JSONObject) = ChannelGroup(
            value.getString("id"), value.getString("name"), value.optJSONArray("channels").strings(),
        )
    }
}

data class AccountItem(val id: String, val name: String) {
    fun json() = JSONObject().put("id", id).put("name", name)

    companion object {
        fun read(value: JSONObject) = AccountItem(value.text("id"), value.text("name"))
    }
}

data class Feed(
    val userId: String,
    val videos: List<Video>,
    val channels: List<Channel>,
    val cursor: Cursor?,
    val progress: JSONObject,
    val favorites: List<Video> = emptyList(),
    val queue: List<Video> = emptyList(),
    val groups: List<ChannelGroup> = emptyList(),
    val publicSubscriptions: Boolean = false,
    val staleChannels: List<String> = emptyList(),
    val modern: Boolean = true,
    val passkeys: List<AccountItem> = emptyList(),
    val resetAccounts: List<AccountItem> = emptyList(),
    val tvQueue: List<Video> = emptyList(),
    val watched: List<String> = emptyList(),
) {
    fun json() = JSONObject()
        .put("user", userId).put("videos", videos.videoJson()).put("channels", JSONArray(channels.map(Channel::json)))
        .put("cursor", cursor?.json()).put("progress", progress)
        .put("favorites", favorites.videoJson()).put("queue", queue.videoJson())
        .put("groups", JSONArray(groups.map(ChannelGroup::json))).put("public", publicSubscriptions)
        .put("stale", JSONArray(staleChannels)).put("modern", modern)
        .put("passkeys", JSONArray(passkeys.map(AccountItem::json)))
        .put("resetAccounts", JSONArray(resetAccounts.map(AccountItem::json)))
        .put("tv_queue", tvQueue.videoJson())
        .put("watched", JSONArray(watched))

    companion object {
        fun read(value: JSONObject) = Feed(
            value.getString("user"), value.optJSONArray("videos").objects().map(Video::read),
            value.optJSONArray("channels").objects().map(Channel::read), Cursor.read(value.optJSONObject("cursor")),
            value.optJSONObject("progress") ?: JSONObject(), value.optJSONArray("favorites").objects().map(Video::read),
            value.optJSONArray("queue").objects().map(Video::read),
            value.optJSONArray("groups").objects().map(ChannelGroup::read), value.optBoolean("public"),
            value.optJSONArray("stale").strings(), value.optBoolean("modern", true),
            value.optJSONArray("passkeys").objects().map(AccountItem::read),
            value.optJSONArray("resetAccounts").objects().map(AccountItem::read),
            value.optJSONArray("tv_queue").objects().map(Video::read),
            value.optJSONArray("watched").strings(),
        )
    }
}

internal fun JSONArray?.objects(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).mapNotNull(::optJSONObject)

internal fun JSONArray?.strings(): List<String> =
    if (this == null) emptyList() else (0 until length()).map { optString(it) }.filter(String::isNotEmpty)

internal fun List<Video>.videoJson() = JSONArray(map(Video::json))

internal fun JSONObject?.text(name: String): String =
    if (this == null || isNull(name)) "" else optString(name)

internal fun readApiFeed(value: JSONObject): Feed {
    require(value.optInt("api_version") == 1 && value.text("user").isNotBlank()) {
        "Update the OAbos server to use app API version 1."
    }
    return Feed.read(value)
}

class ApiHttpException(val status: Int, message: String) : IOException(message)

class SessionExpired : IOException("Your server session expired. Sign in to reconnect.")

class OabosClient(server: String, initialCookies: List<String> = emptyList()) {
    private val base = serverUrl(server)
    val url: String get() = base.toString()
    private val cookies = initialCookies.mapNotNull { Cookie.parse(base, it) }.toMutableList()
    private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .cookieJar(object : CookieJar {
            override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
                synchronized(this@OabosClient.cookies) {
                    cookies.forEach { cookie ->
                        this@OabosClient.cookies.removeAll {
                            it.name == cookie.name && it.domain == cookie.domain && it.path == cookie.path
                        }
                        if (cookie.expiresAt > System.currentTimeMillis()) this@OabosClient.cookies.add(cookie)
                    }
                }
            }

            override fun loadForRequest(url: HttpUrl): List<Cookie> = synchronized(cookies) {
                cookies.filter { it.matches(url) && it.expiresAt > System.currentTimeMillis() }
            }
        }).build()

    fun sessionCookies(): List<String> = synchronized(cookies) {
        cookies.filter { it.name == "odmin_token" && it.expiresAt > System.currentTimeMillis() }.map(Cookie::toString)
    }

    private fun request(path: String, fields: Map<String, String>? = null, allowRedirect: Boolean = false,
        timeoutSeconds: Long? = null,
    ): String {
        val url = base.resolve(path) ?: error("Invalid server path")
        val request = Request.Builder().url(url)
        if (fields != null) request.post(FormBody.Builder().apply {
            fields.forEach { (key, value) -> add(key, value) }
        }.build())
        val call = client.newCall(request.build())
        if (timeoutSeconds != null) call.timeout().timeout(timeoutSeconds, TimeUnit.SECONDS)
        return call.execute().use { response ->
            if (response.code == 401) throw SessionExpired()
            if (allowRedirect && response.code in 300..399) return@use ""
            val body = response.body?.string() ?: throw IOException("The server returned an empty response.")
            if (!response.isSuccessful) {
                val message = runCatching { JSONObject(body).text("error") }.getOrNull()?.takeIf(String::isNotBlank)
                    ?: "OAbos returned HTTP ${response.code}."
                throw ApiHttpException(response.code, message)
            }
            body
        }
    }

    fun authenticate(fields: Map<String, String>) {
        check(api("authenticate", fields).optBoolean("ok")) { "Sign-in failed." }
    }

    fun logout() { api("logout") }

    fun createResetLink(userId: String): String {
        val token = api("create_reset_link", mapOf("user_id" to userId)).text("token")
        if (token.isBlank()) throw IOException("The server did not create a reset link.")
        return requireNotNull(base.resolve("index.php")).newBuilder().addQueryParameter("reset", token).build().toString()
    }

    fun feed(): Feed = readApiFeed(api("bootstrap"))

    fun approveTv(code: String) { api("device_approve", mapOf("user_code" to code)) }

    fun startTvPairing(): JSONObject = api("device_start")

    fun pollTvPairing(code: String, secret: String): JSONObject =
        api("device_poll", mapOf("user_code" to code, "device_code" to secret))

    fun tvQueue(): List<Video> = videos(api("tv_queue"))

    fun pairingUrl(code: String): String = requireNotNull(base.resolve("pair.php")).newBuilder()
        .addQueryParameter("code", code).build().toString()

    fun apiValue(type: String, fields: Map<String, String> = emptyMap(), timeoutSeconds: Long? = null): Any {
        val result = request("api/app.php", fields + ("type" to type),
            timeoutSeconds = timeoutSeconds).trim()
        if (result.isEmpty() || result.startsWith("<")) throw IOException("Update the OAbos server to use the app API.")
        val json = JSONTokener(result).nextValue()
        (json as? JSONObject)?.text("error")?.takeIf(String::isNotBlank)?.let { throw IOException(it) }
        return json
    }

    fun api(type: String, fields: Map<String, String> = emptyMap()): JSONObject =
        apiValue(type, fields) as? JSONObject ?: throw IOException("Unexpected OAbos response.")

    internal fun videoDetails(video: Video): VideoDetails {
        val value = apiValue("video_details", mapOf("id" to video.id, "channel_id" to video.channelId,
            "youtube_id" to video.youtubeId), timeoutSeconds = 8) as? JSONObject
            ?: throw IOException("Unexpected OAbos response.")
        return VideoDetails.read(value)
    }

    internal fun videoDurations(ids: List<String>): Map<String, Long> =
        (apiValue("video_durations", mapOf("ids" to ids.joinToString(",")), timeoutSeconds = 12) as? JSONObject)
            ?.videoDurations(ids).orEmpty()

    fun next(channels: List<Channel>, cursor: Cursor): Pair<List<Video>, Cursor?> {
        val result = api("feed_page", mapOf(
            "channels" to channels.joinToString(",") { it.id },
            "before_date" to cursor.date.toString(), "before_id" to cursor.id,
        ))
        return videos(result) to Cursor.read(result.optJSONObject("cursor"))
    }

    fun videos(result: JSONObject): List<Video> =
        result.optJSONArray("videos").objects().map(Video::read)

    fun channelVideos(channel: Channel): List<Video> = videos(api(
        "channel_videos", mapOf("youtube_id" to channel.youtubeId, "name" to channel.name),
    ))

    fun saveProgress(id: String, seconds: Double, duration: Double) {
        require(videoId.matches(id) && seconds.isFinite() && duration.isFinite() && duration > 0 && seconds >= 0)
        check(api("save_progress", mapOf(
            "video_id" to id, "time" to seconds.toString(), "duration" to duration.toString(),
            "percentage" to (seconds / duration * 100).coerceIn(0.0, 100.0).toString(),
        )).optBoolean("ok")) { "The server did not save playback progress." }
    }

    fun watchedIds(): List<String> = api("get_watched").getJSONArray("ids").strings()

    fun markWatched(ids: List<String>) {
        check(api("mark_watched", mapOf("ids" to ids.joinToString(","))).optBoolean("ok")) {
            "The server did not save watched videos."
        }
    }

    companion object {
        private fun serverUrl(value: String): HttpUrl {
            val url = value.trim().toHttpUrl()
            require(url.isHttps && url.username.isEmpty() && url.password.isEmpty() &&
                url.query == null && url.fragment == null) { "Use an HTTPS server URL." }
            return url.newBuilder().encodedPath(url.encodedPath.trimEnd('/') + "/").build()
        }
    }
}
