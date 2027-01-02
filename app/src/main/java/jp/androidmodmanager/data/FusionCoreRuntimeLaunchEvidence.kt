package jp.androidmodmanager.data

/**
 * Correlates a manager-initiated embedded-runtime launch request with later BepInEx log evidence.
 * File timestamps are only a coarse correlation signal; they are not proof of gameplay.
 */
internal enum class FusionCoreRuntimeEvidenceState {
    NO_REQUEST,
    LAUNCH_FAILED,
    ACTIVITY_START_NOT_CONFIRMED,
    LOG_TIMESTAMP_UNKNOWN,
    LOG_NOT_UPDATED_AFTER_LAUNCH,
    CHAINLOADER_NOT_COMPLETED,
    CHAINLOADER_COMPLETED
}

internal data class FusionCoreRuntimeEvidenceResult(
    val state: FusionCoreRuntimeEvidenceState,
    val message: String
)

internal object FusionCoreRuntimeLaunchEvidenceStore {
    const val PREFERENCES_NAME = "fusion_core_runtime_launch_evidence"
    const val KEY_REQUESTED_AT_MS = "requested_at_ms"
    const val KEY_ACTIVITY_ACCEPTED_AT_MS = "activity_accepted_at_ms"
    const val KEY_FAILURE_CODE = "failure_code"
}

internal object FusionCoreRuntimeLaunchEvidenceAnalyzer {
    // Some SAF providers expose file modification times with one-second precision.
    private const val TIMESTAMP_TOLERANCE_MS = 1_500L

    fun analyze(
        requestedAtMs: Long?,
        activityAcceptedAtMs: Long?,
        failureCode: String?,
        logLastModifiedMs: Long?,
        chainloaderComplete: Boolean
    ): FusionCoreRuntimeEvidenceResult {
        if (requestedAtMs == null || requestedAtMs <= 0L) {
            return result(
                FusionCoreRuntimeEvidenceState.NO_REQUEST,
                "このアプリから内蔵ランタイムへの起動要求はまだ記録されていません。ログだけでは内蔵経路の実行を判定できません。"
            )
        }

        if (!failureCode.isNullOrBlank()) {
            return result(
                FusionCoreRuntimeEvidenceState.LAUNCH_FAILED,
                "直近の起動要求は事前条件またはBootstrap Activityの起動処理で停止しました（$failureCode）。"
            )
        }

        if (activityAcceptedAtMs == null || activityAcceptedAtMs < requestedAtMs) {
            return result(
                FusionCoreRuntimeEvidenceState.ACTIVITY_START_NOT_CONFIRMED,
                "起動要求は記録されていますが、Bootstrap Activityの起動要求が受理された記録はありません。"
            )
        }

        if (logLastModifiedMs == null || logLastModifiedMs <= 0L) {
            return result(
                FusionCoreRuntimeEvidenceState.LOG_TIMESTAMP_UNKNOWN,
                "Bootstrap Activityの起動要求は受理されましたが、BepInExログの更新時刻を取得できないため、今回の起動との対応を判定できません。"
            )
        }

        if (logLastModifiedMs + TIMESTAMP_TOLERANCE_MS < activityAcceptedAtMs) {
            return result(
                FusionCoreRuntimeEvidenceState.LOG_NOT_UPDATED_AFTER_LAUNCH,
                "BepInExログの最終更新は今回の起動要求より前です。過去ログを今回の起動結果として扱いません。"
            )
        }

        if (!chainloaderComplete) {
            return result(
                FusionCoreRuntimeEvidenceState.CHAINLOADER_NOT_COMPLETED,
                "起動要求後のBepInExログ更新を確認しましたが、Chainloader startup complete は記録されていません。起動途中または初期化失敗の可能性があります。"
            )
        }

        return result(
            FusionCoreRuntimeEvidenceState.CHAINLOADER_COMPLETED,
            "起動要求後のBepInExログ更新と Chainloader startup complete を確認しました。これはローダー初期化のログ証拠であり、MOD機能のゲーム内動作を保証するものではありません。"
        )
    }

    private fun result(
        state: FusionCoreRuntimeEvidenceState,
        message: String
    ) = FusionCoreRuntimeEvidenceResult(state, message)
}
