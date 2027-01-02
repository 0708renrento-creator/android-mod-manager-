package jp.androidmodmanager.data

internal enum class FusionCoreRuntimeEvidenceState {
    NO_REQUEST,
    LAUNCH_FAILED,
    BOOTSTRAP_START_NOT_CONFIRMED,
    BOOTSTRAP_PROCESS_NOT_REACHED,
    FALLBACK_STUB_REACHED,
    BOOTSTRAP_FAILED_AT_PHASE,
    GAME_CONTEXT_PREPARATION_FAILED,
    GAME_ACTIVITY_HOOK_INSTALL_FAILED,
    FUSION_NATIVE_ROUTING_FAILED,
    FUSION_NATIVE_INITIALIZATION_INCOMPLETE,
    GAME_APPLICATION_INITIALIZATION_FAILED,
    GAME_ACTIVITY_INSTANTIATION_FAILED,
    GAME_ACTIVITY_LIFECYCLE_FAILED,
    GAME_ACTIVITY_NOT_RESUMED,
    GAME_ACTIVITY_RESUMED,
    LOG_TIMESTAMP_UNKNOWN,
    LOG_NOT_UPDATED_AFTER_LAUNCH,
    CHAINLOADER_NOT_COMPLETED,
    CHAINLOADER_COMPLETED
}

internal data class FusionCoreRuntimeEvidenceResult(
    val state: FusionCoreRuntimeEvidenceState,
    val message: String,
    val sessionId: String? = null,
    val eventCount: Int = 0,
    val gameActivityClass: String? = null
)

internal data class FusionCoreRuntimeEvent(
    val timestampMs: Long,
    val pid: Int,
    val sessionId: String,
    val type: String,
    val detail: String
)

/**
 * Parses the bounded TSV journal written by the manager and the embedded FusionCore process.
 * Malformed or cross-session lines are ignored, never interpreted as successful startup.
 */
internal object FusionCoreRuntimeEventParser {
    private val sessionPattern = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
    private val eventPattern = Regex("[A-Z_]{2,64}")

    fun parse(raw: String?): List<FusionCoreRuntimeEvent> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.lineSequence().mapNotNull { line ->
            val parts = line.split('\t', limit = 5)
            if (parts.size != 5) return@mapNotNull null
            val timestamp = parts[0].toLongOrNull()?.takeIf { it > 0L } ?: return@mapNotNull null
            val pid = parts[1].toIntOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null
            val session = parts[2].takeIf { sessionPattern.matches(it) } ?: return@mapNotNull null
            val type = parts[3].takeIf { eventPattern.matches(it) } ?: return@mapNotNull null
            FusionCoreRuntimeEvent(timestamp, pid, session, type, parts[4].take(240))
        }.toList().takeLast(MAX_EVENTS)
    }

    private const val MAX_EVENTS = 500
}

/**
 * A launch request is correlated with the real Activity handoff performed by FusionCore.
 * The game Activity is instrumented after FusionCore replaces its Application instance, so
 * lifecycle records are emitted by the FusionCore Instrumentation hook itself.
 */
internal object FusionCoreRuntimeLaunchEvidenceAnalyzer {
    private const val TIMESTAMP_TOLERANCE_MS = 1_500L

    fun analyze(
        rawEvents: String?,
        logLastModifiedMs: Long?,
        chainloaderComplete: Boolean
    ): FusionCoreRuntimeEvidenceResult {
        val parsed = FusionCoreRuntimeEventParser.parse(rawEvents)
        val request = parsed.lastOrNull { it.type == "LAUNCH_REQUESTED" }
            ?: return result(
                FusionCoreRuntimeEvidenceState.NO_REQUEST,
                "このアプリから内蔵ランタイムへの起動要求記録がありません。"
            )
        val sessionEvents = parsed.filter { it.sessionId == request.sessionId }
        fun first(type: String) = sessionEvents.firstOrNull { it.type == type }
        fun last(type: String) = sessionEvents.lastOrNull { it.type == type }

        val failure = last("LAUNCH_FAILED")
        if (failure != null) {
            return result(
                FusionCoreRuntimeEvidenceState.LAUNCH_FAILED,
                "内蔵起動の事前条件またはActivity起動要求で停止しました（${failure.detail}）。",
                request.sessionId,
                sessionEvents.size
            )
        }

        if (first("BOOTSTRAP_START_ACCEPTED") == null) {
            return result(
                FusionCoreRuntimeEvidenceState.BOOTSTRAP_START_NOT_CONFIRMED,
                "起動要求後、AndroidがBootstrap Activityの起動要求を受理した記録がありません。",
                request.sessionId,
                sessionEvents.size
            )
        }

        if (first("BOOTSTRAP_ACTIVITY_CREATED") == null) {
            return result(
                FusionCoreRuntimeEvidenceState.BOOTSTRAP_PROCESS_NOT_REACHED,
                "AndroidはBootstrap Activityの起動要求を受理しましたが、内蔵ランタイムプロセスでActivityが生成された記録がありません。",
                request.sessionId,
                sessionEvents.size
            )
        }

        val fallback = first("FALLBACK_STUB_CREATED") ?: first("FALLBACK_SECONDARY_STUB_CREATED")
        if (fallback != null) {
            return result(
                FusionCoreRuntimeEvidenceState.FALLBACK_STUB_REACHED,
                "ゲームActivityへの引き継ぎに失敗し、FusionCoreのフォールバックStubで停止しました（${fallback.detail}）。",
                request.sessionId,
                sessionEvents.size
            )
        }

        val nativeLibraryLinkFailure = first("FUSION_NATIVE_LIBRARY_LINK_FAILED")
        val nativeRoutingFailure = first("FUSION_NATIVE_ROUTING_FAILED")
        if (nativeLibraryLinkFailure != null || nativeRoutingFailure != null) {
            val failureDetail = nativeLibraryLinkFailure?.detail ?: nativeRoutingFailure?.detail.orEmpty()
            return result(
                FusionCoreRuntimeEvidenceState.FUSION_NATIVE_ROUTING_FAILED,
                "FusionCoreのNative Library routingを設定できませんでした（${failureDetail}）。対象.soファイル、native-overrides、symlink権限、Androidのhidden API制限を確認してください。",
                request.sessionId,
                sessionEvents.size
            )
        }
        val nativeRoutingReady = first("FUSION_NATIVE_ROUTING_READY") != null

        val bootstrapError = last("BOOTSTRAP_PHASE_ERROR")
        if (bootstrapError != null) {
            val lastPhase = sessionEvents.lastOrNull {
                it.type.startsWith("BOOTSTRAP_PHASE_") && it.type != "BOOTSTRAP_PHASE_ERROR" &&
                    it.timestampMs <= bootstrapError.timestampMs
            }
            return result(
                FusionCoreRuntimeEvidenceState.BOOTSTRAP_FAILED_AT_PHASE,
                "FusionCore Bootstrap内部で失敗しました。最後に観測した段階：${lastPhase?.type ?: "不明"}。Bootstrapの詳細エラーはAndroid LogcatのタグFusionCoreで確認してください。",
                request.sessionId,
                sessionEvents.size
            )
        }

        val contextFailure = first("GAME_CONTEXT_PREPARATION_FAILED")
        if (contextFailure != null) {
            return result(
                FusionCoreRuntimeEvidenceState.GAME_CONTEXT_PREPARATION_FAILED,
                "Among UsのPackageContext / GameClassLoader準備で失敗しました（${contextFailure.detail}）。",
                request.sessionId,
                sessionEvents.size
            )
        }
        val hookFailure = first("GAME_ACTIVITY_HOOK_INSTALL_FAILED")
        if (hookFailure != null) {
            return result(
                FusionCoreRuntimeEvidenceState.GAME_ACTIVITY_HOOK_INSTALL_FAILED,
                "AndroidのActivityThreadへFusionCore Instrumentationを登録できませんでした（${hookFailure.detail}）。",
                request.sessionId,
                sessionEvents.size
            )
        }
        val appFailure = first("GAME_APPLICATION_INITIALIZATION_FAILED")
        if (appFailure != null) {
            return result(
                FusionCoreRuntimeEvidenceState.GAME_APPLICATION_INITIALIZATION_FAILED,
                "Among Us側のApplicationを生成または初期化できませんでした（${appFailure.detail}）。",
                request.sessionId,
                sessionEvents.size
            )
        }
        val hookInstalled = first("GAME_INSTRUMENTATION_INSTALLED") != null
        val applicationInitialized = first("GAME_APPLICATION_INITIALIZED") != null ||
            first("GAME_APPLICATION_CLASS_MISSING") != null
        if (hookInstalled && !applicationInitialized && !nativeRoutingReady) {
            return result(
                FusionCoreRuntimeEvidenceState.FUSION_NATIVE_INITIALIZATION_INCOMPLETE,
                "Activityフックの登録後、FusionCoreのNative Library routingが完了した記録がありません。Bootstrap内のライブラリ準備段階を確認してください。",
                request.sessionId,
                sessionEvents.size
            )
        }

        val prepared = last("GAME_ACTIVITY_PREPARED")
        val created = last("GAME_ACTIVITY_CREATED")
        val resumed = last("GAME_ACTIVITY_RESUMED")
        val prepareFailure = last("GAME_ACTIVITY_PREPARE_FAILED")
        val instantiateFailure = last("GAME_ACTIVITY_INSTANTIATION_FAILED")
        val createFailure = last("GAME_ACTIVITY_CREATE_FAILED")
        val resumeFailure = last("GAME_ACTIVITY_RESUME_FAILED")
        if (instantiateFailure != null || prepareFailure != null || createFailure != null || resumeFailure != null) {
            val failed = listOfNotNull(instantiateFailure, prepareFailure, createFailure, resumeFailure)
                .maxByOrNull { it.timestampMs }!!
            return result(
                FusionCoreRuntimeEvidenceState.GAME_ACTIVITY_LIFECYCLE_FAILED,
                "ゲームActivityの受け渡し / Context準備 / Create / Resumeで失敗しました（${failed.type}: ${failed.detail}）。",
                request.sessionId,
                sessionEvents.size,
                failed.detail.substringBefore(':')
            )
        }
        if (resumed == null) {
            val detail = when {
                created != null -> "ゲームActivityは生成されましたが、Resumeまで到達していません（${created.detail}）。"
                prepared != null -> "ゲームActivityの準備処理は開始されましたが、Create/Resumeが完了していません（${prepared.detail}）。"
                else -> "Bootstrapは起動しましたが、ゲーム本体のActivityが生成・再開された記録がありません。"
            }
            return result(
                FusionCoreRuntimeEvidenceState.GAME_ACTIVITY_NOT_RESUMED,
                detail,
                request.sessionId,
                sessionEvents.size,
                prepared?.detail ?: created?.detail
            )
        }

        val gameActivityClass = resumed.detail
        if (logLastModifiedMs == null || logLastModifiedMs <= 0L) {
            return result(
                FusionCoreRuntimeEvidenceState.LOG_TIMESTAMP_UNKNOWN,
                "ゲームActivityのResumeを確認しましたが、BepInExログの更新時刻を取得できません。ローダー起動は未確認です。",
                request.sessionId,
                sessionEvents.size,
                gameActivityClass
            )
        }
        if (logLastModifiedMs + TIMESTAMP_TOLERANCE_MS < request.timestampMs) {
            return result(
                FusionCoreRuntimeEvidenceState.LOG_NOT_UPDATED_AFTER_LAUNCH,
                "ゲームActivityは起動しましたが、BepInExログは今回の起動要求より古いままです。今回の起動でローダーが動いた証拠はありません。",
                request.sessionId,
                sessionEvents.size,
                gameActivityClass
            )
        }
        if (!chainloaderComplete) {
            return result(
                FusionCoreRuntimeEvidenceState.GAME_ACTIVITY_RESUMED,
                "ゲームActivityのResumeまで確認しました。BepInExログはありますが、Chainloader startup complete は確認できていません。",
                request.sessionId,
                sessionEvents.size,
                gameActivityClass
            )
        }

        return result(
            FusionCoreRuntimeEvidenceState.CHAINLOADER_COMPLETED,
            "ゲームActivityのResumeと、今回の起動後のBepInEx Chainloader完了記録を確認しました。MOD機能のゲーム内動作は別途テストが必要です。",
            request.sessionId,
            sessionEvents.size,
            gameActivityClass
        )
    }

    private fun result(
        state: FusionCoreRuntimeEvidenceState,
        message: String,
        sessionId: String? = null,
        eventCount: Int = 0,
        gameActivityClass: String? = null
    ) = FusionCoreRuntimeEvidenceResult(state, message, sessionId, eventCount, gameActivityClass)
}
