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

class GithubReleaseCheckWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val database = AppDatabase.getInstance(applicationContext)
        val dao = database.importedFileDao()
        val manager = GithubRepositoryManager(applicationContext, dao)
        val sources = dao.getGithubSources()
        if (sources.isEmpty()) return Result.success()

        var succeeded = 0
        sources.forEach { source ->
            val refreshed = runCatching { manager.refreshRepository(source.fullName) }.getOrNull()
            if (refreshed != null && refreshed.lastError == null) {
                succeeded++
                if (refreshed.autoCacheEnabled) {
                    runCatching { manager.autoCacheLatestReleaseAssets(refreshed.fullName) }
                }
            }
        }
        return if (succeeded > 0) Result.success() else Result.retry()
    }

    companion object {
        const val UNIQUE_WORK_NAME = "github_release_checks"

        fun schedule(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val request = PeriodicWorkRequestBuilder<GithubReleaseCheckWorker>(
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
