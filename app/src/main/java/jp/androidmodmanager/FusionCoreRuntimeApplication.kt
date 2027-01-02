package jp.androidmodmanager

import android.app.Activity
import android.app.Application
import android.os.Bundle
import dev.allofus.fusioncore.BootstrapActivity
import dev.allofus.fusioncore.SecondaryStubActivity
import dev.allofus.fusioncore.StubActivity
import dev.allofus.fusioncore.tools.RuntimeEvidence

/**
 * Observes lifecycle events in the isolated FusionCore process.
 * Game Activity lifecycle is recorded by FusionCore's Instrumentation because it
 * deliberately swaps the Activity's Application instance to the game's Application.
 */
class FusionCoreRuntimeApplication : Application(), Application.ActivityLifecycleCallbacks {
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
                }
            }
            StubActivity::class.java.name ->
                RuntimeEvidence.recordCurrent("FALLBACK_STUB_CREATED", activity.javaClass.name)
            SecondaryStubActivity::class.java.name ->
                RuntimeEvidence.recordCurrent("FALLBACK_SECONDARY_STUB_CREATED", activity.javaClass.name)
        }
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
            BootstrapActivity::class.java.name ->
                RuntimeEvidence.recordCurrent("BOOTSTRAP_ACTIVITY_DESTROYED", activity.javaClass.name)
            StubActivity::class.java.name,
            SecondaryStubActivity::class.java.name ->
                RuntimeEvidence.recordCurrent("FALLBACK_STUB_DESTROYED", activity.javaClass.name)
        }
    }
}
