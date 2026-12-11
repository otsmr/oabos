package de.oabos.app

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

class ProgressSync(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val sessions = SessionStore(applicationContext)
        val account = sessions.load() ?: return@withContext Result.success()
        val client = account.client()
        val store = AppStore.get(applicationContext)
        try {
            val remote = client.apiValue("get_progress") as? JSONObject ?: JSONObject()
            store.applyProgress(account.key, remote)
            val watched = try {
                client.watchedIds()
            } catch (e: ApiHttpException) {
                if (e.status != 404) throw e
                // Older servers only support resume progress.
                null
            }
            if (watched != null) {
                store.applyWatched(account.key, watched)
                val pendingIds = store.watchHistory(account.key).filterValues(WatchEntry::watchedPending).keys
                for (ids in pendingIds.chunked(500)) {
                    if (sessions.load()?.key != account.key) return@withContext Result.success()
                    client.markWatched(ids)
                    store.applyWatched(account.key, ids)
                }
            }
            val completed = store.completedQueueItems(account.key)
            if (completed.isNotEmpty()) {
                val feed = client.feed()
                if (feed.userId != account.userId) throw SessionExpired()
                val keep = feed.queue.filterNot { it.id in completed }
                if (feed.modern && keep.size != feed.queue.size) {
                    client.api("save_watch_later", mapOf("items" to keep.videoJson().toString()))
                }
                store.clearCompletedQueueItems(account.key, completed)
            }
            val pending = store.watchHistory(account.key).filterValues { it.pending }
            for ((id, entry) in pending) {
                if (sessions.load()?.key != account.key) return@withContext Result.success()
                val position = entry.local ?: continue
                store.markUploading(account.key, id, position)
                client.saveProgress(id, position.seconds, position.duration)
                // Read the timestamp assigned by PHP so subsequent offline edits have a server baseline.
                val confirmed = (client.apiValue("get_progress") as? JSONObject)?.optJSONObject(id)?.let(Position::read)
                if (confirmed != null && confirmed.matches(position)) {
                    store.markUploaded(account.key, id, entry.revision, confirmed)
                } else if (confirmed != null) {
                    store.applyProgress(account.key, JSONObject().put(id, confirmed.json()))
                } else {
                    return@withContext Result.retry()
                }
            }
            if (store.watchHistory(account.key).values.any { it.pending || (watched != null && it.watchedPending) }) {
                Result.retry()
            } else Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (_: SessionExpired) {
            Result.success()
        } catch (_: Exception) {
            Result.retry()
        }
    }

    companion object {
        private const val workName = "oabos-progress"
        private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        fun request(context: Context) {
            WorkManager.getInstance(context).enqueueUniqueWork(workName, ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<ProgressSync>().setConstraints(online).build())
        }

        fun startPeriodic(context: Context) {
            WorkManager.getInstance(context).enqueueUniquePeriodicWork("$workName-periodic",
                ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<PeriodicProgressSync>(15, TimeUnit.MINUTES).setConstraints(online).build())
        }

        fun stop(context: Context) {
            WorkManager.getInstance(context).apply {
                cancelUniqueWork(workName)
                cancelUniqueWork("$workName-periodic")
            }
        }
    }
}

class PeriodicProgressSync(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        ProgressSync.request(applicationContext)
        return Result.success()
    }
}
