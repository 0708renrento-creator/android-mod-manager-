package jp.androidmodmanager

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import jp.androidmodmanager.data.AppDatabase
import jp.androidmodmanager.data.FileRepository
import jp.androidmodmanager.ui.ModManagerApp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val database = AppDatabase.getInstance(applicationContext)
        val repository = FileRepository(applicationContext, database.importedFileDao())
        setContent {
            ModManagerApp(repository = repository)
        }
    }
}
