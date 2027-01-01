package jp.androidmodmanager

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import jp.androidmodmanager.data.AppDatabase
import jp.androidmodmanager.data.FileRepository
import jp.androidmodmanager.data.GithubAssetCacheWorker
import jp.androidmodmanager.data.GithubReleaseCheckWorker
import jp.androidmodmanager.data.GithubRepositoryManager
import jp.androidmodmanager.ui.ModManagerApp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val database = AppDatabase.getInstance(applicationContext)
        val dao = database.importedFileDao()
        val repository = FileRepository(applicationContext, dao)
        val githubManager = GithubRepositoryManager(applicationContext, dao)
        GithubReleaseCheckWorker.schedule(applicationContext)
        GithubAssetCacheWorker.schedule(applicationContext)
        setContent {
            ModManagerApp(repository = repository, githubManager = githubManager)
        }
    }
}
