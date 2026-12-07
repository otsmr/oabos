package de.oabos.app

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

class SponsorBlockDownloadSync(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val account = inputData.getString("account") ?: return@withContext Result.failure()
        if (!SponsorBlock.enabled(applicationContext) || SessionStore(applicationContext).load()?.key != account) {
            return@withContext Result.success()
        }
        val store = AppStore.get(applicationContext)
        val downloads = Downloads(applicationContext)
        val ids = store.downloads(account).asSequence()
            .filter { downloads.media(account, it) != null }.map { it.video.id }.distinct()
        for (id in ids) {
            if (!SponsorBlock.enabled(applicationContext)) return@withContext Result.success()
            if (!runInterruptible { SponsorBlock.cacheDownload(store, account, id) }) return@withContext Result.retry()
        }
        Result.success()
    }

    companion object {
        private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        fun request(context: Context, account: String) {
            if (!SponsorBlock.enabled(context)) return
            val request = OneTimeWorkRequestBuilder<SponsorBlockDownloadSync>().setConstraints(online)
                .setInputData(workDataOf("account" to account)).build()
            WorkManager.getInstance(context).enqueueUniqueWork(workName(account), ExistingWorkPolicy.KEEP, request)
        }

        fun stop(context: Context, account: String) {
            WorkManager.getInstance(context).cancelUniqueWork(workName(account))
        }

        private fun workName(account: String) = "oabos-sponsorblock-downloads-$account"
    }
}
