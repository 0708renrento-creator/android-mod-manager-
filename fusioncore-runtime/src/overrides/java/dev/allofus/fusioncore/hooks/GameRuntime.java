package dev.allofus.fusioncore.hooks;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.graphics.Insets;
import android.os.Bundle;
import android.os.IBinder;
import android.os.PersistableBundle;
import android.os.UserHandle;
import android.util.Log;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.WindowInsets;
import android.view.ViewGroup;

import java.io.File;
import java.util.ArrayList;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

import dalvik.system.PathClassLoader;
import dev.allofus.fusioncore.tools.NativeLibraryManager;
import dev.allofus.fusioncore.R;
import dev.allofus.fusioncore.tools.CustomContextWrapper;
import dev.allofus.fusioncore.tools.RuntimeEvidence;

public final class GameRuntime {
    private static android.app.Application gameApplication;
    private static String fusionPackageName;
    private static Context fusionContext;
    private GameRuntime() {}

    public static android.app.Application getGameApplication() { return gameApplication; }

    public static void initializeApplication(Context gameContext, Context fusionContext)
            throws ReflectiveOperationException {
        RuntimeEvidence.recordCurrent("GAME_APPLICATION_INITIALIZING", gameContext.getPackageName());
        GameRuntime.fusionContext = fusionContext.getApplicationContext();
        fusionPackageName = fusionContext.getPackageName();
        gameApplication = null;
        String className = gameContext.getApplicationInfo().className;
        if (className == null) {
            RuntimeEvidence.recordCurrent("GAME_APPLICATION_CLASS_MISSING", "ApplicationInfo.className is null");
            return;
        }
        try {
            android.app.Application application = (android.app.Application) gameContext.getClassLoader()
                    .loadClass(className).getDeclaredConstructor().newInstance();
            Method attach = android.app.Application.class.getDeclaredMethod("attach", Context.class);
            attach.setAccessible(true);
            attach.invoke(application, new CustomContextWrapper(gameContext, fusionContext, application));
            gameApplication = application;
            application.onCreate();
            RuntimeEvidence.recordCurrent("GAME_APPLICATION_INITIALIZED", className);
            Log.i("GameRuntime", "Initialized application " + className);
        } catch (ReflectiveOperationException | RuntimeException error) {
            RuntimeEvidence.recordCurrent(
                    "GAME_APPLICATION_INITIALIZATION_FAILED",
                    className + ":" + error.getClass().getSimpleName()
            );
            throw error;
        }
    }

    public static Context prepareGameContext(Context gameContext, ClassLoader fusionLoader)
            throws ReflectiveOperationException {
        RuntimeEvidence.recordCurrent("GAME_CONTEXT_PREPARING", gameContext.getPackageName());
        try {
        android.content.pm.ApplicationInfo info = gameContext.getApplicationInfo();
        ArrayList<String> apks = new ArrayList<>();
        apks.add(info.sourceDir);
        if (info.splitSourceDirs != null) Collections.addAll(apks, info.splitSourceDirs);
        ClassLoader gameLoader = new GameClassLoader(String.join(File.pathSeparator, apks),
                info.nativeLibraryDir, fusionLoader);
        Context prepared = new ContextWrapper(gameContext) {
            @Override public ClassLoader getClassLoader() { return gameLoader; }
        };
        RuntimeEvidence.recordCurrent("GAME_CONTEXT_PREPARED", info.sourceDir);
        return prepared;
        } catch (ReflectiveOperationException | RuntimeException error) {
            RuntimeEvidence.recordCurrent(
                    "GAME_CONTEXT_PREPARATION_FAILED",
                    error.getClass().getSimpleName()
            );
            throw error;
        }
    }

    private static final class GameClassLoader extends PathClassLoader {
        GameClassLoader(String dexPath, String libraryPath, ClassLoader parent) {
            super(dexPath, libraryPath, parent);
        }

        @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            synchronized (this) {
                Class<?> loaded = findLoadedClass(name);
                if (loaded == null) {
                    boolean platform = name.startsWith("java.") || name.startsWith("javax.") ||
                            name.startsWith("android.") || name.startsWith("dalvik.") ||
                            name.startsWith("sun.") || name.startsWith("org.w3c.") ||
                            name.startsWith("org.xml.") || name.startsWith("dev.allofus.fusioncore.");
                    if (!platform) {
                        try { loaded = findClass(name); }
                        catch (ClassNotFoundException ignored) { }
                    }
                    if (loaded == null) loaded = super.loadClass(name, false);
                }
                if (resolve) resolveClass(loaded);
                return loaded;
            }
        }

        @Override public String findLibrary(String name) {
            String override = NativeLibraryManager.findLibrary(name);
            return override != null ? override : super.findLibrary(name);
        }
    }

    public static void install(Context gameContext) throws ReflectiveOperationException {
        RuntimeEvidence.recordCurrent("GAME_ACTIVITY_HOOK_INSTALLING", gameContext.getPackageName());
        try {
        Class<?> threadClass = Class.forName("android.app.ActivityThread");
        Method currentThread = threadClass.getDeclaredMethod("currentActivityThread");
        currentThread.setAccessible(true);
        Object thread = currentThread.invoke(null);
        Field instrumentation = threadClass.getDeclaredField("mInstrumentation");
        instrumentation.setAccessible(true);
        Instrumentation original = (Instrumentation) instrumentation.get(thread);
        if (original instanceof GameInstrumentation) {
            ((GameInstrumentation) original).updateGameContext(gameContext);
        } else {
            instrumentation.set(thread, new GameInstrumentation(original, gameContext));
        }
        RuntimeEvidence.recordCurrent("GAME_INSTRUMENTATION_INSTALLED", "ActivityThread.mInstrumentation");
        Log.i("GameRuntime", "Installed activity loading");
        } catch (ReflectiveOperationException | RuntimeException error) {
            RuntimeEvidence.recordCurrent(
                    "GAME_ACTIVITY_HOOK_INSTALL_FAILED",
                    error.getClass().getSimpleName()
            );
            throw error;
        }
    }

    private static final class GameInstrumentation extends Instrumentation {
        private final Instrumentation original;
        private volatile Context gameContext;
        private final Map<Activity, Intent> pendingIntents = Collections.synchronizedMap(new WeakHashMap<>());
        private final java.util.Set<Activity> gameActivities =
                Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
        private final android.os.Handler idleHandler = new android.os.Handler(android.os.Looper.getMainLooper());
        private Runnable idleShutdown;

        GameInstrumentation(Instrumentation original, Context gameContext) {
            this.original = original;
            this.gameContext = gameContext;
        }

        synchronized void updateGameContext(Context newGameContext) {
            cancelIdleShutdown();
            this.gameContext = newGameContext;
            pendingIntents.clear();
            gameActivities.clear();
        }

        private synchronized void cancelIdleShutdown() {
            if (idleShutdown != null) {
                idleHandler.removeCallbacks(idleShutdown);
                idleShutdown = null;
            }
        }

        private synchronized void scheduleIdleShutdown() {
            cancelIdleShutdown();
            idleShutdown = () -> {
                if (gameActivities.isEmpty()) {
                    Log.i("GameRuntime", "No game activities remain; stopping isolated runtime process for a clean next launch");
                    android.os.Process.killProcess(android.os.Process.myPid());
                }
            };
            idleHandler.postDelayed(idleShutdown, 5000L);
        }

        @Override public Activity newActivity(ClassLoader loader, String name, Intent intent)
                throws InstantiationException, IllegalAccessException, ClassNotFoundException {
            try {
            intent.setExtrasClassLoader(gameContext.getClassLoader());
            if (!InstrumentationHooks.isDynamicIntent(intent)) return original.newActivity(loader, name, intent);
            Intent target = InstrumentationHooks.resolveOriginalIntent(intent);
            if (target == null || target.getComponent() == null) {
                throw new InstantiationException("Missing dynamic activity intent");
            }
            target = new Intent(target);
            target.setExtrasClassLoader(gameContext.getClassLoader());
            if (intent.hasExtra(InstrumentationHooks.EXTRA_FUSION_CONFIG)) {
                target.putExtra(InstrumentationHooks.EXTRA_FUSION_CONFIG,
                        intent.<android.os.Parcelable>getParcelableExtra(InstrumentationHooks.EXTRA_FUSION_CONFIG));
            }
            if (intent.hasExtra(InstrumentationHooks.EXTRA_TARGET_ORIENTATION)) {
                target.putExtra(InstrumentationHooks.EXTRA_TARGET_ORIENTATION,
                        intent.getIntExtra(InstrumentationHooks.EXTRA_TARGET_ORIENTATION,
                                ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED));
            }
            Activity activity = original.newActivity(gameContext.getClassLoader(),
                    target.getComponent().getClassName(), target);
            cancelIdleShutdown();
            pendingIntents.put(activity, target);
            gameActivities.add(activity);
            RuntimeEvidence.recordCurrent("GAME_ACTIVITY_INSTANTIATED", target.getComponent().getClassName());
            return activity;
            } catch (InstantiationException | IllegalAccessException | ClassNotFoundException | RuntimeException error) {
                RuntimeEvidence.recordCurrent(
                        "GAME_ACTIVITY_INSTANTIATION_FAILED",
                        name + ":" + error.getClass().getSimpleName()
                );
                throw error;
            } catch (Error error) {
                RuntimeEvidence.recordCurrent(
                        "GAME_ACTIVITY_INSTANTIATION_FAILED",
                        name + ":" + error.getClass().getSimpleName()
                );
                throw error;
            }
        }

        private void prepare(Activity activity) {
            Intent target = pendingIntents.remove(activity);
            if (target == null) return;
            try {
                activity.setIntent(target);
                Context fusionBase = activity.getBaseContext();
                Field base = ContextWrapper.class.getDeclaredField("mBase");
                base.setAccessible(true);
                base.set(activity, new CustomContextWrapper(gameContext, fusionBase));
                if (gameApplication != null) {
                    Field application = Activity.class.getDeclaredField("mApplication");
                    application.setAccessible(true);
                    application.set(activity, gameApplication);
                }
                Field resources = ContextThemeWrapper.class.getDeclaredField("mResources");
                resources.setAccessible(true);
                resources.set(activity, null);
                ActivityInfo info = gameContext.getPackageManager().getActivityInfo(
                        new android.content.ComponentName(gameContext.getPackageName(), activity.getClass().getName()), 0);
                android.content.res.Resources.Theme theme = activity.getResources().newTheme();
                theme.applyStyle(info.getThemeResource() != 0 ? info.getThemeResource()
                        : android.R.style.Theme_Black_NoTitleBar, true);
                if (android.os.Build.VERSION.SDK_INT >= 29) {
                    activity.setTheme(theme);
                } else {
                    Field oldTheme = ContextThemeWrapper.class.getDeclaredField("mTheme");
                    oldTheme.setAccessible(true);
                    oldTheme.set(activity, theme);
                }
                InstrumentationHooks.applyTargetOrientation(activity);
                if (target.hasExtra(InstrumentationHooks.EXTRA_FUSION_CONFIG)) {
                    ViewGroup decor = (ViewGroup) activity.getWindow().getDecorView();
                    if (android.os.Build.VERSION.SDK_INT >= 30) {
                        ViewGroup content = decor.findViewById(android.R.id.content);
                        int paddingTop = content.getPaddingTop();
                        int captionBar = WindowInsets.Type.captionBar();
                        decor.setOnApplyWindowInsetsListener((view, insets) -> {
                            int caption = insets.getInsets(captionBar).top;
                            content.setPadding(content.getPaddingLeft(), paddingTop + caption,
                                    content.getPaddingRight(), content.getPaddingBottom());
                            if (caption == 0) return view.onApplyWindowInsets(insets);
                            return view.onApplyWindowInsets(new WindowInsets.Builder(insets)
                                    .setInsets(captionBar, Insets.NONE)
                                    .setInsetsIgnoringVisibility(captionBar, Insets.NONE)
                                    .build());
                        });
                    }
                    Context loadingTheme = new ContextThemeWrapper(fusionBase, androidx.appcompat.R.style.Theme_AppCompat);
                    decor.addView(LayoutInflater.from(loadingTheme).inflate(R.layout.loading_view, decor, false));
                }
            } catch (Exception e) {
                RuntimeEvidence.recordCurrent("GAME_ACTIVITY_PREPARE_FAILED", activity.getClass().getName() + ": " + e.getClass().getSimpleName());
                throw new IllegalStateException("Cannot prepare activity", e);
            }
            RuntimeEvidence.recordCurrent("GAME_ACTIVITY_PREPARED", activity.getClass().getName());
        }

        @Override public void callActivityOnCreate(Activity activity, Bundle state) {
            prepare(activity);
            try {
                original.callActivityOnCreate(activity, state);
                if (gameActivities.contains(activity)) {
                    RuntimeEvidence.recordCurrent("GAME_ACTIVITY_CREATED", activity.getClass().getName());
                }
            } catch (RuntimeException | Error error) {
                if (gameActivities.contains(activity)) {
                    RuntimeEvidence.recordCurrent(
                            "GAME_ACTIVITY_CREATE_FAILED",
                            activity.getClass().getName() + ":" + error.getClass().getSimpleName()
                    );
                }
                throw error;
            }
        }
        @Override public void callActivityOnCreate(Activity activity, Bundle state, PersistableBundle persistentState) {
            prepare(activity);
            try {
                original.callActivityOnCreate(activity, state, persistentState);
                if (gameActivities.contains(activity)) {
                    RuntimeEvidence.recordCurrent("GAME_ACTIVITY_CREATED", activity.getClass().getName());
                }
            } catch (RuntimeException | Error error) {
                if (gameActivities.contains(activity)) {
                    RuntimeEvidence.recordCurrent(
                            "GAME_ACTIVITY_CREATE_FAILED",
                            activity.getClass().getName() + ":" + error.getClass().getSimpleName()
                    );
                }
                throw error;
            }
        }
        @Override public void callActivityOnResume(Activity activity) {
            try {
                if (gameActivities.contains(activity)) InstrumentationHooks.applyTargetOrientation(activity);
                original.callActivityOnResume(activity);
                if (gameActivities.contains(activity)) {
                    RuntimeEvidence.recordCurrent("GAME_ACTIVITY_RESUMED", activity.getClass().getName());
                }
            } catch (RuntimeException | Error error) {
                if (gameActivities.contains(activity)) {
                    RuntimeEvidence.recordCurrent(
                            "GAME_ACTIVITY_RESUME_FAILED",
                            activity.getClass().getName() + ":" + error.getClass().getSimpleName()
                    );
                }
                throw error;
            }
        }
        @Override public void callActivityOnNewIntent(Activity activity, Intent intent) {
            Intent target = InstrumentationHooks.resolveOriginalIntent(intent);
            original.callActivityOnNewIntent(activity, target != null ? target : intent);
        }
        @Override public void callActivityOnDestroy(Activity activity) {
            pendingIntents.remove(activity);
            boolean removed = gameActivities.remove(activity);
            original.callActivityOnDestroy(activity);
            if (removed) {
                RuntimeEvidence.recordCurrent("GAME_ACTIVITY_DESTROYED", activity.getClass().getName());
            }
            if (removed && gameActivities.isEmpty()) scheduleIdleShutdown();
        }
        @Override public boolean onException(Object object, Throwable error) {
            return original.onException(object, error);
        }

        private Intent wrap(Intent intent) {
            if (intent == null || intent.getComponent() == null || InstrumentationHooks.isDynamicIntent(intent)) return intent;
            String packageName = intent.getComponent().getPackageName();
            String className = intent.getComponent().getClassName();
            String hostPackage = fusionPackageName;
            if (!packageName.equals(gameContext.getPackageName()) &&
                    (hostPackage == null || !packageName.equals(hostPackage))) return intent;
            if (className.startsWith("dev.allofus.fusioncore.")) return intent;
            if (hostPackage == null) {
                Log.e("GameRuntime", "Host application package is not initialized; leaving activity intent unchanged");
                return intent;
            }
            Intent wrapped = InstrumentationHooks.getInjectedIntent(intent, hostPackage);
            wrapped.setComponent(new android.content.ComponentName(
                    hostPackage,
                    dev.allofus.fusioncore.SecondaryStubActivity.class.getName()));
            return wrapped;
        }

        private ActivityResult start(Class<?> targetType, Context who, IBinder contextThread,
                                     IBinder token, Object target, Intent intent, int requestCode,
                                     Bundle options, UserHandle user) {
            try {
                Class<?>[] types = user == null
                        ? new Class<?>[] {Context.class, IBinder.class, IBinder.class, targetType, Intent.class, int.class, Bundle.class}
                        : new Class<?>[] {Context.class, IBinder.class, IBinder.class, targetType, Intent.class, int.class, Bundle.class, UserHandle.class};
                Method method = Instrumentation.class.getDeclaredMethod("execStartActivity", types);
                method.setAccessible(true);
                Object[] args = user == null
                        ? new Object[] {who, contextThread, token, target, wrap(intent), requestCode, options}
                        : new Object[] {who, contextThread, token, target, wrap(intent), requestCode, options, user};
                return (ActivityResult) method.invoke(original, args);
            } catch (InvocationTargetException e) {
                Throwable cause = e.getCause();
                if (cause instanceof RuntimeException) throw (RuntimeException) cause;
                if (cause instanceof Error) throw (Error) cause;
                throw new IllegalStateException("Cannot launch activity", cause);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("Cannot dispatch activity", e);
            }
        }

        public ActivityResult execStartActivity(Context who, IBinder thread, IBinder token,
                                               Activity target, Intent intent, int code, Bundle options) {
            return start(Activity.class, who, thread, token, target, intent, code, options, null);
        }
        public ActivityResult execStartActivity(Context who, IBinder thread, IBinder token,
                                               String target, Intent intent, int code, Bundle options) {
            return start(String.class, who, thread, token, target, intent, code, options, null);
        }
        public ActivityResult execStartActivity(Context who, IBinder thread, IBinder token,
                                               Activity target, Intent intent, int code, Bundle options, UserHandle user) {
            return start(Activity.class, who, thread, token, target, intent, code, options, user);
        }
    }
}