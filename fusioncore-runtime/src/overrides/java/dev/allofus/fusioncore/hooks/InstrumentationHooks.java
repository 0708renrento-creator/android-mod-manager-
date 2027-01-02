package dev.allofus.fusioncore.hooks;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.util.Log;

import dev.allofus.fusioncore.StubActivity;

/** Intent wrapping and orientation support for dynamically loaded activities. */
public class InstrumentationHooks {

    private static final String TAG = "InstrumentationHooks";

    public static final String EXTRA_IS_DYNAMIC_ACTIVITY = "fusioncore.is_dynamic_activity";
    public static final String EXTRA_ORIGINAL_INTENT = "fusioncore.original_intent";
    public static final String EXTRA_TARGET_ORIENTATION = "fusioncore.target_orientation";
    public static final String EXTRA_FUSION_CONFIG = "fusioncore.config";

    static void applyTargetOrientation(Activity activity) {
        try {
            Intent intent = activity.getIntent();
            if (intent == null) return;
            int orientation = readTargetOrientation(intent);
            if (orientation == ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED) return;
            activity.setRequestedOrientation(orientation);
            Log.i(TAG, "Applied target orientation " + orientation + " to " + activity.getClass().getName());
        } catch (Exception e) {
            Log.e(TAG, "Failed to apply target orientation", e);
        }
    }

    private static int readTargetOrientation(Intent intent) {
        int orientation = intent.getIntExtra(EXTRA_TARGET_ORIENTATION,
                ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        if (orientation != ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED) return orientation;
        Intent original = resolveOriginalIntent(intent);
        return original != null
                ? original.getIntExtra(EXTRA_TARGET_ORIENTATION, ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED)
                : ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED;
    }

    static Intent resolveOriginalIntent(Intent currentIntent) {
        try {
            currentIntent.setExtrasClassLoader(InstrumentationHooks.class.getClassLoader());
            Intent originalIntent = currentIntent.getParcelableExtra(EXTRA_ORIGINAL_INTENT);
            if (originalIntent != null && originalIntent.getComponent() != null) {
                Log.d(TAG, "Resolved original intent for " + originalIntent.getComponent().getClassName());
                return originalIntent;
            }
        } catch (Exception e) {
            Log.e(TAG, "Error resolving original intent", e);
        }
        return null;
    }

    static Intent getInjectedIntent(Intent intent, String hostPackageName) {
        if (hostPackageName == null || hostPackageName.trim().isEmpty()) {
            throw new IllegalStateException("The runtime host package name has not been initialized.");
        }
        Intent newIntent = new Intent(intent);
        newIntent.putExtra(EXTRA_IS_DYNAMIC_ACTIVITY, true);
        newIntent.putExtra(EXTRA_ORIGINAL_INTENT, intent);
        newIntent.setComponent(new ComponentName(hostPackageName, StubActivity.class.getName()));
        return newIntent;
    }

    static boolean isDynamicIntent(Intent intent) {
        return intent != null && intent.getBooleanExtra(EXTRA_IS_DYNAMIC_ACTIVITY, false);
    }
}
