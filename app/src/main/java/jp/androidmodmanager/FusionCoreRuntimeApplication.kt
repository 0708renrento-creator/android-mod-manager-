package jp.androidmodmanager

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.text.Editable
import android.text.TextWatcher
import android.widget.TextView
import dev.allofus.fusioncore.BootstrapActivity
import dev.allofus.fusioncore.R
import dev.allofus.fusioncore.SecondaryStubActivity
import dev.allofus.fusioncore.StubActivity
import dev.allofus.fusioncore.tools.RuntimeEvidence

/**
 * Observes lifecycle events in the isolated FusionCore process.
 * Game Activity lifecycle is recorded by FusionCore's Instrumentation because it
 * deliberately swaps the Activity's Application instance to the game's Application.
 */
class FusionCoreRuntimeApplication : Application(), Application.ActivityLifecycleCallbacks {
    private val cleanupHandler = Handler(Looper.getMainLooper())

    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(this)
    }

    override fun onActivityCreated(activity: Activity, state: Bundle?) {
        when (activity.javaClass.name) {
            BootstrapActivity::class.java.name -> {
                val sessionId = activity.intent?.getStringExtra(RuntimeEvidence.EXTRA_SESSION_ID)
                if (RuntimeEvidence.isValidSessionId(sessionId)) {
                    RuntimeEvidence.attachSession(this, sessionId)
                    observeBootstrapPhase(activity)
                }
            }
            StubActivity::class.java.name ->
                RuntimeEvidence.recordCurrent("FALLBACK_STUB_CREATED", activity.javaClass.name)
            SecondaryStubActivity::class.java.name ->
                RuntimeEvidence.recordCurrent("FALLBACK_SECONDARY_STUB_CREATED", activity.javaClass.name)
        }
    }

    /**
     * BootstrapActivity exposes its internal progress through a status TextView.
     * Observing it avoids copying/forking the entire upstream BootstrapActivity only
     * to add diagnostic callbacks at each failure return.
     */
    private fun observeBootstrapPhase(activity: Activity) {
        val status = activity.findViewById<TextView>(R.id.bootstrap_status) ?: return
        fun record(text: CharSequence?) {
            val value = text?.toString() ?: return
            val event = when (value) {
                activity.getString(R.string.bootstrap_status_preparing) -> "BOOTSTRAP_PHASE_PREPARING"
                activity.getString(R.string.bootstrap_status_copy_assets) -> "BOOTSTRAP_PHASE_COPY_ASSETS"
                activity.getString(R.string.bootstrap_status_detecting_version) -> "BOOTSTRAP_PHASE_DETECTING_VERSION"
                activity.getString(R.string.bootstrap_status_downloading_libunity) -> "BOOTSTRAP_PHASE_DOWNLOADING_LIBUNITY"
                activity.getString(R.string.bootstrap_status_extracting_runtime) -> "BOOTSTRAP_PHASE_EXTRACTING_RUNTIME"
                activity.getString(R.string.bootstrap_status_extracting_mono_dlls) -> "BOOTSTRAP_PHASE_EXTRACTING_MONO_DLLS"
                activity.getString(R.string.bootstrap_status_registering_libraries) -> "BOOTSTRAP_PHASE_REGISTERING_LIBRARIES"
                activity.getString(R.string.bootstrap_status_installing_hooks) -> "BOOTSTRAP_PHASE_INSTALLING_HOOKS"
                activity.getString(R.string.bootstrap_status_launching) -> "BOOTSTRAP_PHASE_LAUNCHING"
                activity.getString(R.string.bootstrap_status_error) -> "BOOTSTRAP_PHASE_ERROR"
                else -> null
            } ?: return
            RuntimeEvidence.recordCurrent(event, value)
        }
        record(status.text)
        status.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = record(s)
            override fun afterTextChanged(s: Editable?) = Unit
        })
    }

    override fun onActivityStarted(activity: Activity) = Unit

    override fun onActivityResumed(activity: Activity) {
        when (activity.javaClass.name) {
            BootstrapActivity::class.java.name ->
                RuntimeEvidence.recordCurrent("BOOTSTRAP_ACTIVITY_RESUMED", activity.javaClass.name)
            StubActivity::class.java.name ->
                RuntimeEvidence.recordCurrent("FALLBACK_STUB_RESUMED", activity.javaClass.name)
            SecondaryStubActivity::class.java.name ->
                RuntimeEvidence.recordCurrent("FALLBACK_SECONDARY_STUB_RESUMED", activity.javaClass.name)
        }
    }

    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit

    override fun onActivityDestroyed(activity: Activity) {
        when (activity.javaClass.name) {
            BootstrapActivity::class.java.name -> {
                RuntimeEvidence.recordCurrent("BOOTSTRAP_ACTIVITY_DESTROYED", activity.javaClass.name)
                cleanupHandler.postDelayed({
                    if (RuntimeEvidence.currentSessionHasEvent("BOOTSTRAP_PHASE_ERROR")) {
                        RuntimeEvidence.recordCurrent(
                            "BOOTSTRAP_FAILURE_PROCESS_RESET",
                            "failed Bootstrap process restarted cleanly for the next attempt"
                        )
                        Process.killProcess(Process.myPid())
                    }
                }, 2_000L)
            }
            StubActivity::class.java.name,
            SecondaryStubActivity::class.java.name ->
                RuntimeEvidence.recordCurrent("FALLBACK_STUB_DESTROYED", activity.javaClass.name)
        }
    }
}
