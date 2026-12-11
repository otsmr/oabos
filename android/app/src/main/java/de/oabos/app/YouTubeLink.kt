package de.oabos.app

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

internal fun videoFromYouTubeLink(value: String): Video? {
    val input = value.trim()
    val url = (if ("://" in input) input else "https://$input").toHttpUrlOrNull() ?: return null
    if (url.username.isNotEmpty() || url.password.isNotEmpty()) return null
    val path = url.pathSegments.dropLastWhile(String::isEmpty)
    val id = when (url.host) {
        "youtu.be", "www.youtu.be" -> path.singleOrNull()
        "youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com", "www.youtube-nocookie.com" -> when {
            path == listOf("watch") -> url.queryParameter("v")
            path.size == 2 && path.first() in setOf("shorts", "live", "embed", "v") -> path[1]
            else -> null
        }
        else -> null
    }?.takeIf(videoId::matches) ?: return null
    return Video(id, "YouTube video · $id", "", "", "https://i.ytimg.com/vi/$id/hqdefault.jpg", 0, "", localOnly = true)
}

internal const val downloadMetadataTemplate = "before_dl:%(.{title,channel,channel_id,uploader,duration,description,view_count})j"

private val channelIdPattern = Regex("UC[A-Za-z0-9_-]{22}")

internal fun Video.withDownloadMetadata(metadata: JSONObject) = copy(
    title = metadata.text("title").ifBlank { title },
    channel = metadata.text("channel").ifBlank { metadata.text("uploader") }.ifBlank { channel },
    youtubeId = metadata.text("channel_id").takeIf(channelIdPattern::matches) ?: youtubeId,
    durationSeconds = metadata.optLong("duration").takeIf { it > 0 } ?: durationSeconds,
    views = metadata.viewCount() ?: views,
)
