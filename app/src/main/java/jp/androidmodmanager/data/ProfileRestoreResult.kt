package jp.androidmodmanager.data

data class ProfileRestoreResult(
    val profileName: String,
    val restoredFiles: Int,
    val reusedFiles: Int,
    val totalFiles: Int
)
