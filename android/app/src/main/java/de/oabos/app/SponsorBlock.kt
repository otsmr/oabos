package de.oabos.app

import android.content.Context
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import androidx.compose.runtime.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun rememberSponsorSegments(
    context: Context, account: String?, id: String, enabled: Boolean, canPlay: Boolean, online: Boolean,
): List<SponsorSegment> {
    var segments by remember(id, account, enabled) { mutableStateOf(emptyList<SponsorSegment>()) }
    LaunchedEffect(id, account, enabled, canPlay, online) {
        if (!enabled || !canPlay || account == null) return@LaunchedEffect
        val store = AppStore.get(context)
        val cached = withContext(Dispatchers.IO) { SponsorBlock.cached(store, account, id) }
        segments = cached?.segments.orEmpty()
        if (online) segments = withContext(Dispatchers.IO) { SponsorBlock.refresh(store, account, id, cached) }
    }
    return segments
}

internal data class SponsorSegment(val start: Double, val end: Double, val videoDuration: Double = 0.0)

internal data class SponsorSegments(val fetchedAt: Long, val segments: List<SponsorSegment>) {
    fun isFresh(now: Long) = now - fetchedAt in 0L until TimeUnit.DAYS.toMillis(1)

    fun json() = JSONObject().put("fetchedAt", fetchedAt).put("segments", JSONArray(segments.map {
        JSONArray().put(it.start).put(it.end).put(it.videoDuration)
    }))

    companion object {
        fun read(json: JSONObject) = SponsorSegments(json.optLong("fetchedAt"),
            json.optJSONArray("segments")?.let { rows ->
                (0 until rows.length()).mapNotNull { rows.optJSONArray(it)?.readSponsorSegment() }
            }.orEmpty().sortedBy(SponsorSegment::start))
    }
}

private fun JSONArray.readSponsorSegment(videoDuration: Double = optDouble(2, 0.0)): SponsorSegment? {
    val start = optDouble(0)
    val end = optDouble(1)
    if (!start.isFinite() || !end.isFinite() || start < 0 || end <= start) return null
    return SponsorSegment(start, end, videoDuration.takeIf { it.isFinite() && it > 0 } ?: 0.0)
}

internal fun JSONArray.sponsorSegments(videoId: String): List<SponsorSegment> =
    objects().firstOrNull { it.optString("videoID") == videoId }?.optJSONArray("segments").objects()
        .filter { it.optString("category") == "sponsor" && it.optString("actionType") == "skip" }
        .mapNotNull { it.optJSONArray("segment")?.readSponsorSegment(it.optDouble("videoDuration", 0.0)) }
        .sortedBy(SponsorSegment::start)

internal fun sponsorSkipTarget(segments: List<SponsorSegment>, position: Double, duration: Double): Double? {
    var target = position
    for (segment in segments) {
        if (segment.start > target) break
        if (segment.videoDuration > 0 && abs(segment.videoDuration - duration) > 2) continue
        if (segment.end > target) target = minOf(segment.end, duration)
    }
    return target.takeIf { it > position }
}

internal object SponsorBlock {
    private val videoIdPattern = Regex("[A-Za-z0-9_-]{11}")
    private val endpoint = "https://sponsor.ajay.app/api/skipSegments/".toHttpUrl()
    private val http = OkHttpClient.Builder().callTimeout(8, TimeUnit.SECONDS).build()

    private fun settings(context: Context) = context.getSharedPreferences("playback-settings", Context.MODE_PRIVATE)

    fun enabled(context: Context) = settings(context).getBoolean("sponsor-block", false)

    fun setEnabled(context: Context, enabled: Boolean) {
        settings(context).edit().putBoolean("sponsor-block", enabled).apply()
    }

    fun cached(store: AppStore, account: String, id: String): SponsorSegments? =
        runCatching { store.sponsorSegments(account, id) }.getOrNull()

    fun refresh(store: AppStore, account: String, id: String, cached: SponsorSegments?): List<SponsorSegment> {
        val fresh = lookup(id, cached) ?: return cached?.segments.orEmpty()
        if (fresh !== cached) runCatching { store.saveSponsorSegments(account, id, fresh) }
        return fresh.segments
    }

    fun cacheDownload(store: AppStore, account: String, id: String): Boolean {
        if (!videoIdPattern.matches(id)) return true
        val cached = cached(store, account, id)
        val fresh = lookup(id, cached) ?: return false
        return fresh === cached || runCatching { store.saveSponsorSegments(account, id, fresh) }.isSuccess
    }

    private fun lookup(id: String, cached: SponsorSegments?): SponsorSegments? {
        val now = System.currentTimeMillis()
        if (!videoIdPattern.matches(id) || cached?.isFresh(now) == true) return cached
        return runCatching { SponsorSegments(now, fetch(id)) }.getOrNull()
    }

    private fun fetch(id: String): List<SponsorSegment> {
        val hashPrefix = MessageDigest.getInstance("SHA-256").digest(id.toByteArray()).take(2)
            .joinToString("") { "%02x".format(it) }
        val url = endpoint.newBuilder().addPathSegment(hashPrefix)
            .addQueryParameter("categories", "[\"sponsor\"]").addQueryParameter("actionTypes", "[\"skip\"]").build()
        return http.newCall(Request.Builder().url(url).build()).execute().use { response ->
            if (response.code == 404) return emptyList()
            if (!response.isSuccessful) throw IOException("SponsorBlock returned HTTP ${response.code}.")
            JSONArray(response.body?.string() ?: "[]").sponsorSegments(id)
        }
    }
}
