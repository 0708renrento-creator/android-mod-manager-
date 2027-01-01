package jp.androidmodmanager.data

data class ProfileRestoreResult(
    val profileId: String,
    val profileName: String,
    val restoredFiles: Int,
    val reusedFiles: Int,
    val totalFiles: Int
)
