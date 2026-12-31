package de.oabos.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.StatFs
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.work.*
import java.io.File
import java.io.FileOutputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import okhttp3.OkHttpClient
import org.json.JSONObject

internal data class AppUpdateState(
    val update: AppUpdate? = null, val checking: Boolean = false, val downloading: Boolean = false,
    val progress: Int = 0, val ready: Boolean = false, val pendingInstall: Boolean = false,
    val permissionRequired: Boolean = false, val error: String = "", val status: String = "",
    val snoozedVersion: Long = 0, val hasToken: Boolean = false,
)

internal fun PackageInfo.code(): Long = if (Build.VERSION.SDK_INT >= 28) longVersionCode else versionCode.toLong()

private fun InputStream.readBoundedBytes(limit: Int): ByteArray {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val count = read(buffer)
        if (count < 0) break
        require(output.size() + count <= limit) { "The server returned an oversized update response." }
        output.write(buffer, 0, count)
    }
    return output.toByteArray()
}

@Suppress("DEPRECATION")
internal fun packageSigners(info: PackageInfo): Set<String> {
    val signatures = if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.apkContentsSigners else info.signatures
    return signatures.orEmpty().map { signature ->
        MessageDigest.getInstance("SHA-256").digest(signature.toByteArray()).joinToString("") { "%02x".format(it) }
    }.toSet()
}

internal fun validateUpdateApk(context: Context, file: File, update: AppUpdate) {
    val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
    val installed = context.packageManager.getPackageInfo(context.packageName, flags)
    val archive = context.packageManager.getPackageArchiveInfo(file.absolutePath, flags)
        ?: throw IOException("The downloaded file is not a valid APK.")
    validateUpdateIdentity(update,
        ApkIdentity(context.packageName, installed.code(), installed.versionName.orEmpty(), packageSigners(installed)),
        ApkIdentity(archive.packageName, archive.code(), archive.versionName.orEmpty(), packageSigners(archive)))
}

internal class AppUpdates private constructor(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    internal val preferences = context.getSharedPreferences("app-updates", Context.MODE_PRIVATE)
    private val work = WorkManager.getInstance(context)
    private val checking = Mutex()
    private val mutable = MutableStateFlow(AppUpdateState())
    val state = mutable.asStateFlow()
    private val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> reload() }
    val installed = context.packageManager.getPackageInfo(context.packageName, 0)
    val installedLabel: String get() = installed.versionName.orEmpty()

    init {
        preferences.registerOnSharedPreferenceChangeListener(listener)
        reload()
        scope.launch {
            work.getWorkInfosForUniqueWorkFlow(DOWNLOAD_WORK).collect { jobs ->
                val id = preferences.getString("download_id", null)
                val job = jobs.firstOrNull { it.id.toString() == id }
                val active = job?.state in listOf(WorkInfo.State.ENQUEUED, WorkInfo.State.RUNNING, WorkInfo.State.BLOCKED)
                mutable.update { it.copy(downloading = active, progress = job?.progress?.getInt("percent", 0) ?: 0) }
                if (job?.state == WorkInfo.State.FAILED) error(job.outputData.getString("error") ?: "Update download failed. Try again.")
                reload()
            }
        }
    }

    private fun reload() {
        val update = preferences.getString("release", null)?.let { runCatching { AppUpdate.read(JSONObject(it)) }.getOrNull() }
            ?.takeIf { it.versionCode > installed.code() }
        val file = update?.let { downloadedFile(it.versionCode) }
        val ready = update != null && preferences.getLong("ready_version", 0) == update.versionCode && file?.isFile == true
        mutable.update { it.copy(update = update, ready = ready,
            pendingInstall = ready && preferences.getBoolean("pending_install", false),
            permissionRequired = ready && !context.packageManager.canRequestPackageInstalls(),
            status = preferences.getString("status", "").orEmpty(),
            snoozedVersion = preferences.getLong("snoozed_version", 0),
            hasToken = preferences.contains("token")) }
        // Remove APKs left by an already installed update; never keep old downloads indefinitely.
        if (update == null && !mutable.value.downloading) File(context.cacheDir, "updates").listFiles()
            ?.filter { it.name.matches(Regex("oabos-[0-9]+\\.apk")) }?.forEach { it.delete() }
    }

    internal fun token(): String? = preferences.getString("token", null)?.let { runCatching { SecretBox.decrypt(it) }.getOrNull() }

    fun saveToken(value: String) {
        val token = value.trim()
        // A header cannot hold other characters; a Forgejo token is hexadecimal.
        if (!Regex("[A-Za-z0-9_-]+").matches(token)) { error("This is not a valid access token."); return }
        try { preferences.edit().putString("token", SecretBox.encrypt(token)).apply() }
        catch (_: Exception) { error("Could not store the access token on this device."); return }
        checkNow()
    }

    fun removeToken() {
        cancelDownload()
        preferences.edit().remove("token").remove("release").remove("status").remove("last_checked").remove("last_attempted").apply()
        mutable.update { it.copy(error = "") }
    }

    suspend fun check(force: Boolean = false) {
        if (!preferences.contains("token")) return
        if (mutable.value.checking || mutable.value.downloading || mutable.value.pendingInstall) return
        val now = System.currentTimeMillis()
        val elapsed = now - preferences.getLong("last_checked", 0)
        if (!force && elapsed in 0 until TimeUnit.HOURS.toMillis(6)) return
        val sinceAttempt = now - preferences.getLong("last_attempted", 0)
        if (!force && sinceAttempt in 0 until TimeUnit.MINUTES.toMillis(15)) return
        if (!checking.tryLock()) return
        preferences.edit().putLong("last_attempted", now).apply()
        mutable.update { it.copy(checking = true, error = "") }
        try {
            val result = withContext(Dispatchers.IO) {
                fetchUpdate(token() ?: throw IOException("The access token cannot be read. Enter it again."))
            }
            val edit = preferences.edit().putLong("last_checked", now)
                .putString("status", if (result == null) "No newer published version is available." else "Version ${result.versionName} is available.")
            if (result != null) edit.putString("release", result.json().toString()) else edit.remove("release")
            edit.apply()
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { error(failure.message ?: "Could not check for updates.") }
        finally { mutable.update { it.copy(checking = false) }; reload(); checking.unlock() }
    }

    private fun fetchUpdate(token: String): AppUpdate? {
        val release = http.newCall(updateRequest("$UPDATE_SERVER/api/v1/repos/$UPDATE_REPOSITORY/releases/latest", token))
            .execute().use { response ->
                when (response.code) {
                    401, 403 -> throw IOException("The access token was rejected. Enter a new one.")
                    // Forgejo also hides repositories the token cannot read behind a 404.
                    404 -> throw IOException("No release found, or the access token cannot read $UPDATE_REPOSITORY.")
                }
                if (!response.isSuccessful) throw IOException("The update check returned HTTP ${response.code}. Try again later.")
                JSONObject(response.body?.byteStream()?.use { it.readBoundedBytes(1024 * 1024) }
                    ?.toString(Charsets.UTF_8) ?: throw IOException("The update server returned an empty release."))
            }
        if (release.optJSONArray("assets").objects().none { it.text("name") == UPDATE_MANIFEST }) return null
        val url = releaseAssetUrl(release.getString("tag_name"), UPDATE_MANIFEST)
        val contents = http.newCall(updateRequest(url, token)).execute().use { response ->
            if (!response.isSuccessful) throw IOException("The update manifest is unavailable. Try again later.")
            val bytes = response.body?.byteStream()?.use { it.readBoundedBytes(64 * 1024) } ?: throw IOException("The update manifest is empty.")
            JSONObject(bytes.toString(Charsets.UTF_8))
        }
        val tv = context.isTelevision()
        return selectAppUpdate(release, contents, installed.code(), tv, Build.SUPPORTED_ABIS.toList(), Build.VERSION.SDK_INT)
    }

    fun checkNow() { scope.launch { check(force = true) } }
    fun checkOnResume() { scope.launch { check() } }
    fun error(message: String) { mutable.update { it.copy(error = message) } }
    fun dismiss() {
        mutable.value.update?.let { preferences.edit().putLong("snoozed_version", it.versionCode)
            .putBoolean("pending_install", false).apply() }
        mutable.update { it.copy(error = "") }
    }

    fun download() {
        val update = mutable.value.update ?: return
        if (mutable.value.downloading || mutable.value.checking) return
        mutable.update { it.copy(downloading = true, progress = 0, error = "") }
        val request = OneTimeWorkRequestBuilder<AppUpdateDownload>()
            .setInputData(workDataOf("update" to update.json().toString()))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
        preferences.edit().putString("download_id", request.id.toString()).putLong("ready_version", 0)
            .putBoolean("pending_install", false).putBoolean("permission_shown", false).apply()
        work.enqueueUniqueWork(DOWNLOAD_WORK, ExistingWorkPolicy.KEEP, request)
    }

    fun cancelDownload() { work.cancelUniqueWork(DOWNLOAD_WORK) }
    internal fun downloadedFile(version: Long) = File(context.cacheDir, "updates/oabos-$version.apk")

    fun install(context: Context, userRequested: Boolean = true) {
        val state = mutable.value
        if (!userRequested && !state.pendingInstall) return
        val update = state.update ?: return
        if (!state.ready) { download(); return }
        try {
            if (!context.packageManager.canRequestPackageInstalls()) {
                if (!userRequested && preferences.getBoolean("permission_shown", false)) return
                preferences.edit().putBoolean("pending_install", true).putBoolean("permission_shown", true).apply()
                try {
                    context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (_: ActivityNotFoundException) {
                    context.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
                return
            }
            validateUpdateApk(context, downloadedFile(update.versionCode), update)
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", downloadedFile(update.versionCode))
            // Clear before handing control to Android so cancelling the installer never loops.
            preferences.edit().putBoolean("pending_install", false).putBoolean("permission_shown", false)
                .putLong("snoozed_version", update.versionCode).apply()
            context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (failure: Exception) {
            preferences.edit().putBoolean("pending_install", false).apply()
            error(failure.message ?: "Android could not open the app installer.")
        }
    }

    companion object {
        private const val DOWNLOAD_WORK = "oabos-app-update-download"
        private val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
            .followSslRedirects(false).build()
        @Volatile private var instance: AppUpdates? = null
        fun get(context: Context): AppUpdates = instance ?: synchronized(this) {
            instance ?: AppUpdates(context.applicationContext).also { instance = it }
        }
        fun schedule(context: Context) {
            WorkManager.getInstance(context).enqueueUniquePeriodicWork("oabos-app-update-check", ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<AppUpdateCheck>(1, TimeUnit.DAYS)
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build())
        }
    }
}

class AppUpdateCheck(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        AppUpdates.get(applicationContext).check()
        return Result.success()
    }
}

class AppUpdateDownload(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val updates = AppUpdates.get(applicationContext)
        val update = AppUpdate.read(JSONObject(inputData.getString("update") ?: return@withContext Result.failure()))
        val directory = File(applicationContext.cacheDir, "updates").apply { mkdirs() }
        val temporary = File(directory, "$id.part")
        try {
            setForeground(foreground())
            require(StatFs(directory.absolutePath).availableBytes > update.size + 16 * 1024 * 1024) { "Not enough storage to download the update." }
            val checksum = MessageDigest.getInstance("SHA-256")
            val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
                .followSslRedirects(false).build()
            val token = updates.token() ?: throw IOException("Enter the access token to download the update.")
            http.newCall(updateRequest(update.url, token)).execute().use { response ->
                if (!response.isSuccessful) throw IOException("Update download returned HTTP ${response.code}.")
                val body = response.body ?: throw IOException("The update download is empty.")
                require(body.contentLength() == -1L || body.contentLength() == update.size) { "The update download has an unexpected size." }
                var received = 0L
                var lastPercent = -1
                body.byteStream().use { input -> FileOutputStream(temporary).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        ensureActive()
                        val read = input.read(buffer)
                        if (read == -1) break
                        received += read
                        require(received <= update.size && received <= MAX_UPDATE_BYTES) { "The update download is too large." }
                        output.write(buffer, 0, read)
                        checksum.update(buffer, 0, read)
                        val percent = (received * 100 / update.size).toInt()
                        if (percent != lastPercent) { setProgress(workDataOf("percent" to percent)); lastPercent = percent }
                    }
                    output.fd.sync()
                } }
                require(received == update.size) { "The update download was incomplete. Try again." }
            }
            val digest = checksum.digest().joinToString("") { "%02x".format(it) }
            ensureActive()
            require(digest == update.sha256) { "The APK checksum is incorrect. The download was discarded." }
            validateUpdateApk(applicationContext, temporary, update)
            val target = updates.downloadedFile(update.versionCode)
            require(temporary.renameTo(target)) { "Could not save the verified update." }
            check(updates.preferences.edit().putLong("ready_version", update.versionCode).putBoolean("pending_install", true)
                .putBoolean("permission_shown", false).commit()) { "Could not save update state. Free some storage and try again." }
            Result.success()
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { Result.failure(workDataOf("error" to (failure.message ?: "Update download failed."))) }
        finally { temporary.delete() }
    }

    private fun foreground(): ForegroundInfo {
        val manager = applicationContext.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("app-updates", "App updates", NotificationManager.IMPORTANCE_LOW))
        val notification = Notification.Builder(applicationContext, "app-updates").setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Downloading OAbos update").setOngoing(true).setProgress(0, 0, true)
            .addAction(Notification.Action.Builder(null, "Cancel", WorkManager.getInstance(applicationContext).createCancelPendingIntent(id)).build())
            .build()
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(1501, notification, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            else ForegroundInfo(1501, notification)
    }
}
