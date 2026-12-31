package de.oabos.app

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONArray
import org.json.JSONObject

data class Account(val server: String, val userId: String, val username: String, val cookies: List<String>) {
    val key: String get() = MessageDigest.getInstance("SHA-256")
        .digest("$server\n$userId".toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    fun client() = OabosClient(server, cookies)
}

/** Encrypts small secrets with a key that never leaves this device. */
internal object SecretBox {
    fun encrypt(text: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        return Base64.encodeToString(cipher.iv + cipher.doFinal(text.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
    }

    fun decrypt(data: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val bytes = Base64.decode(data, Base64.DEFAULT)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
        return cipher.doFinal(bytes.copyOfRange(12, bytes.size)).toString(Charsets.UTF_8)
    }

    @Synchronized private fun key(): SecretKey {
        // The original alias: a new one would sign everyone out.
        val alias = "oabos-session"
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return (keyStore.getKey(alias, null) as? SecretKey) ?: KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore",
        ).apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build())
        }.generateKey()
    }
}

class SessionStore(context: Context) {
    private val preferences = context.getSharedPreferences("session", Context.MODE_PRIVATE)

    fun load(): Account? {
        val data = preferences.getString("account", null) ?: return null
        return runCatching {
            val json = JSONObject(SecretBox.decrypt(data))
            Account(json.getString("server"), json.getString("id"), json.getString("username"),
                json.optJSONArray("cookies").strings())
        }.getOrElse {
            clear()
            null
        }
    }

    fun save(account: Account) {
        val json = JSONObject().put("server", account.server).put("id", account.userId)
            .put("username", account.username).put("cookies", JSONArray(account.cookies))
        check(preferences.edit().putString("account", SecretBox.encrypt(json.toString())).commit())
    }

    fun clear() {
        check(preferences.edit().remove("account").commit())
    }
}

data class Position(val seconds: Double, val duration: Double, val timestamp: Long) {
    val fraction: Float get() = (seconds / duration).coerceIn(0.0, 1.0).toFloat()
    val resume: Double get() = if (fraction >= 0.95f) 0.0 else seconds

    fun json() = JSONObject().put("time", seconds).put("duration", duration).put("timestamp", timestamp)

    fun matches(other: Position?) = other != null && other.seconds == seconds && other.duration == duration

    companion object {
        fun read(data: JSONObject?): Position? {
            val seconds = data?.optDouble("time") ?: return null
            val duration = data.optDouble("duration")
            if (!seconds.isFinite() || !duration.isFinite() || seconds < 0 || duration <= 0) return null
            return Position(seconds, duration, data.optLong("timestamp"))
        }
    }
}

data class WatchEntry(
    val video: Video?,
    val local: Position?,
    val remote: Position?,
    val baseline: Position?,
    val pending: Boolean,
    val revision: Long,
    val uploading: Position? = null,
    val watched: Boolean = false,
    val watchedPending: Boolean = false,
) {
    fun json() = JSONObject().put("video", video?.json()).put("local", local?.json())
        .put("remote", remote?.json()).put("baseline", baseline?.json())
        .put("pending", pending).put("revision", revision).put("uploading", uploading?.json())
        .put("watched", watched).put("watchedPending", watchedPending)

    companion object {
        fun read(data: JSONObject) = WatchEntry(
            data.optJSONObject("video")?.let(Video::read), Position.read(data.optJSONObject("local")),
            Position.read(data.optJSONObject("remote")), Position.read(data.optJSONObject("baseline")),
            data.optBoolean("pending"), data.optLong("revision"), Position.read(data.optJSONObject("uploading")),
            data.optBoolean("watched"), data.optBoolean("watchedPending"),
        )
    }
}

internal fun acceptRemote(entry: WatchEntry, remote: Position): WatchEntry {
    if (entry.pending && remote.matches(entry.uploading)) {
        return entry.copy(remote = remote, baseline = remote, pending = !remote.matches(entry.local), uploading = null)
    }
    val conflict = entry.pending && remote != entry.baseline
    val preferRemote = conflict || (!entry.pending && remote != entry.remote)
    return entry.copy(
        local = if (preferRemote) remote else entry.local,
        remote = remote,
        pending = entry.pending && !conflict,
        uploading = entry.uploading.takeUnless { conflict },
    )
}

class AppStore private constructor(context: Context) :
    SQLiteOpenHelper(context, "oabos.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE cache (account TEXT NOT NULL, name TEXT NOT NULL, value TEXT NOT NULL, PRIMARY KEY(account, name))")
        db.execSQL("CREATE TABLE watch (account TEXT NOT NULL, id TEXT NOT NULL, value TEXT NOT NULL, PRIMARY KEY(account, id))")
        db.execSQL("CREATE TABLE downloads (account TEXT NOT NULL, id TEXT NOT NULL, value TEXT NOT NULL, PRIMARY KEY(account, id))")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    private fun get(table: String, column: String, account: String, id: String): String? =
        readableDatabase.query(table, arrayOf("value"), "account=? AND $column=?", arrayOf(account, id),
            null, null, null).use { if (it.moveToFirst()) it.getString(0) else null }

    private fun put(table: String, column: String, account: String, id: String, value: String) {
        val data = ContentValues().apply {
            put("account", account)
            put(column, id)
            put("value", value)
        }
        check(writableDatabase.insertWithOnConflict(table, null, data, SQLiteDatabase.CONFLICT_REPLACE) != -1L)
    }

    private fun list(table: String, account: String): Map<String, JSONObject> =
        readableDatabase.query(table, arrayOf("id", "value"), "account=?", arrayOf(account),
            null, null, null).use { cursor ->
            buildMap {
                while (cursor.moveToNext()) put(cursor.getString(0), JSONObject(cursor.getString(1)))
            }
        }

    fun readFeed(account: String): Feed? = get("cache", "name", account, "feed")?.let { Feed.read(JSONObject(it)) }

    fun saveFeed(account: String, feed: Feed) = put("cache", "name", account, "feed", feed.json().toString())

    fun completedQueueItems(account: String): Set<String> = get("cache", "name", account, "completed-queue")
        ?.let { JSONArray(it).strings().toSet() }.orEmpty()

    @Synchronized
    fun completeQueueItem(account: String, id: String) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            put("cache", "name", account, "completed-queue", JSONArray(completedQueueItems(account) + id).toString())
            readFeed(account)?.let { saveFeed(account, it.copy(queue = it.queue.filterNot { video -> video.id == id })) }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized
    fun clearCompletedQueueItems(account: String, ids: Set<String>) =
        put("cache", "name", account, "completed-queue", JSONArray(completedQueueItems(account) - ids).toString())

    fun readProfiles(account: String): JSONArray? = get("cache", "name", account, "explore")?.let(::JSONArray)

    fun saveProfiles(account: String, profiles: JSONArray) =
        put("cache", "name", account, "explore", profiles.toString())

    fun readExploreFeed(account: String): List<Video> =
        get("cache", "name", account, "explore-feed")?.let { JSONArray(it).objects().map(Video::read) }.orEmpty()

    fun saveExploreFeed(account: String, videos: List<Video>) =
        put("cache", "name", account, "explore-feed", videos.videoJson().toString())

    fun readChannel(account: String, channelId: String): List<Video>? =
        get("cache", "name", account, "explore:$channelId")?.let { JSONArray(it).objects().map(Video::read) }

    fun saveChannel(account: String, channelId: String, videos: List<Video>) =
        put("cache", "name", account, "explore:$channelId", videos.videoJson().toString())

    // The same for every account
    internal fun readConferences(): List<Conference> =
        get("cache", "name", "ccc", "conferences")?.let { JSONArray(it).objects().map(Conference::read) }.orEmpty()

    internal fun saveConferences(conferences: List<Conference>) =
        put("cache", "name", "ccc", "conferences", JSONArray(conferences.map(Conference::json)).toString())

    internal fun readTalks(acronym: String): List<Video> =
        get("cache", "name", "ccc", "talks:$acronym")?.let { JSONArray(it).objects().map(Video::read) }.orEmpty()

    internal fun saveTalks(acronym: String, talks: List<Video>) =
        put("cache", "name", "ccc", "talks:$acronym", talks.videoJson().toString())

    internal fun videoDetails(account: String, id: String): VideoDetails? =
        get("cache", "name", account, "video:$id")?.let { VideoDetails.read(JSONObject(it)) }

    @Synchronized
    internal fun saveVideoDetails(account: String, id: String, fresh: VideoDetails): VideoDetails {
        val details = fresh.withFallback(videoDetails(account, id))
        put("cache", "name", account, "video:$id", details.json().toString())
        return details
    }

    internal fun videoDurations(account: String): Map<String, Long> =
        readableDatabase.query("cache", arrayOf("name", "value"), "account=? AND name LIKE 'duration:%'", arrayOf(account),
            null, null, null).use { cursor ->
            buildMap {
                while (cursor.moveToNext()) {
                    val seconds = cursor.getLong(1)
                    if (seconds > 0) put(cursor.getString(0).removePrefix("duration:"), seconds)
                }
            }
        }

    internal fun saveVideoDurations(account: String, durations: Map<String, Long>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            durations.forEach { (id, seconds) -> put("cache", "name", account, "duration:$id", seconds.toString()) }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    internal fun sponsorSegments(account: String, id: String): SponsorSegments? =
        get("cache", "name", account, "sponsor:$id")?.let { SponsorSegments.read(JSONObject(it)) }

    internal fun saveSponsorSegments(account: String, id: String, segments: SponsorSegments) =
        put("cache", "name", account, "sponsor:$id", segments.json().toString())

    private fun watch(account: String, id: String): WatchEntry =
        get("watch", "id", account, id)?.let { WatchEntry.read(JSONObject(it)) }
            ?: WatchEntry(null, null, null, null, false, 0)

    private fun putWatch(account: String, id: String, entry: WatchEntry) =
        put("watch", "id", account, id, entry.json().toString())

    fun watchHistory(account: String): Map<String, WatchEntry> =
        list("watch", account).mapValues { WatchEntry.read(it.value) }

    fun markWatched(account: String, videos: List<Video>): Map<String, WatchEntry> {
        val metadata = videos.associateBy(Video::storageId)
        return saveWatched(account, metadata.keys, metadata, local = true)
    }

    fun applyWatched(account: String, ids: Collection<String>, videos: List<Video> = emptyList()) {
        if (ids.isNotEmpty()) saveWatched(account, ids, videos.associateBy(Video::storageId), local = false)
    }

    @Synchronized
    private fun saveWatched(
        account: String, ids: Collection<String>, videos: Map<String, Video>, local: Boolean,
    ): Map<String, WatchEntry> {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val entries = ids.associateWith { id ->
                val entry = watch(account, id)
                val updated = entry.copy(
                    video = videos[id] ?: entry.video,
                    watched = true,
                    watchedPending = local && (entry.watchedPending || (!entry.watched && videoId.matches(id))),
                )
                if (updated == entry) entry else updated.copy(revision = entry.revision + 1).also {
                    putWatch(account, id, it)
                }
            }
            db.setTransactionSuccessful()
            return entries
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized
    fun record(account: String, video: Video, seconds: Double, duration: Double): WatchEntry {
        val entry = watch(account, video.storageId)
        val position = Position(seconds.coerceIn(0.0, duration), duration, System.currentTimeMillis() / 1000)
        val next = entry.copy(video = video, local = position,
            baseline = if (entry.pending) entry.baseline else entry.remote, pending = video.synced, revision = entry.revision + 1)
        putWatch(account, video.storageId, next)
        return next
    }

    @Synchronized
    fun applyProgress(account: String, remote: JSONObject, videos: List<Video> = emptyList()) {
        val metadata = videos.associateBy(Video::id)
        val db = writableDatabase
        db.beginTransaction()
        try {
            remote.keys().forEach { id ->
                val position = Position.read(remote.optJSONObject(id)) ?: return@forEach
                val entry = watch(account, id)
                putWatch(account, id, acceptRemote(entry, position).copy(video = metadata[id] ?: entry.video))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized
    fun markUploading(account: String, id: String, position: Position) {
        val entry = watch(account, id)
        if (entry.pending) putWatch(account, id, entry.copy(uploading = position))
    }

    @Synchronized
    fun markUploaded(account: String, id: String, revision: Long, confirmed: Position) {
        val entry = watch(account, id)
        if (entry.pending) {
            val stillPending = revision != entry.revision && !confirmed.matches(entry.local)
            putWatch(account, id, entry.copy(remote = confirmed, baseline = confirmed, pending = stillPending, uploading = null))
        }
    }

    fun downloads(account: String): List<Download> =
        list("downloads", account).values.map(Download::read).sortedByDescending(Download::created)

    fun download(account: String, id: String): Download? =
        get("downloads", "id", account, id)?.let { Download.read(JSONObject(it)) }

    fun saveDownload(account: String, item: Download) =
        put("downloads", "id", account, item.id, item.json().toString())

    @Synchronized
    fun updateDownload(account: String, id: String, change: (Download) -> Download): Download? {
        val current = download(account, id) ?: return null
        return change(current).also { saveDownload(account, it) }
    }

    @Synchronized
    fun removeDownload(account: String, id: String) {
        writableDatabase.delete("downloads", "account=? AND id=?", arrayOf(account, id))
    }

    companion object {
        @Volatile private var instance: AppStore? = null

        fun get(context: Context): AppStore = instance ?: synchronized(this) {
            instance ?: AppStore(context.applicationContext).also { instance = it }
        }
    }
}
