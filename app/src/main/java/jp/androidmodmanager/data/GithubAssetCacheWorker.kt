package jp.androidmodmanager.data

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/**
 * Automatic downloads are isolated from lightweight release checks.
 * They run only on unmetered networks and when Android reports storage is not low.
 */
class GithubAssetCacheWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val dao = AppDatabase.getInstance(applicationContext).importedFileDao()
        val manager = GithubRepositoryManager(applicationContext, dao)
        val sources = dao.getGithubSources().filter { it.autoCacheEnabled }
        if (sources.isEmpty()) return Result.success()

        var succeeded = 0
        sources.forEach { source ->
            val refreshed = runCatching { manager.refreshRepository(source.fullName) }.getOrNull()
            if (refreshed != null && refreshed.lastError == null) {
                succeeded++
                runCatching { manager.autoCacheLatestReleaseAssets(refreshed.fullName) }
            }
        }
        return if (succeeded > 0) Result.success() else Result.retry()
    }

    companion object {
        const val UNIQUE_WORK_NAME = "github_release_asset_cache"

        fun schedule(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.UNMETERED)
                .setRequiresStorageNotLow(true)
                .build()
            val request = PeriodicWorkRequestBuilder<GithubAssetCacheWorker>(
                6, TimeUnit.HOURS
            ).setConstraints(constraints).build()
            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }
    }
}
