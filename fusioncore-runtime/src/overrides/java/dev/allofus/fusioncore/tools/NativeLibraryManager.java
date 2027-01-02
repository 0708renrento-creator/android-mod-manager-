package dev.allofus.fusioncore.tools;

import java.lang.reflect.Method;
import java.lang.reflect.Field;
import java.lang.reflect.Array;
import java.io.File;
import java.util.Collection;
import java.util.List;
import android.system.Os;
import dalvik.system.BaseDexClassLoader;
import java.util.ArrayList;

import dev.allofus.fusioncore.BootstrapActivity;

/**
 * Pinned FusionCore native-library routing with phase-specific diagnostic evidence.
 * The routing behavior is kept identical to the pinned upstream implementation;
 * only bounded diagnostic journal events are added around setup.
 */
public class NativeLibraryManager {
    private static volatile FusionConfig runtimeConfig;

    private static final ArrayList<String> FusionLibraries = new ArrayList<>();
    private static final ArrayList<String> CacheLibraries = new ArrayList<>();
    private static final ArrayList<String> DotnetLibraries = new ArrayList<>();

    public static void addFusionLibrary(String fusionLibName) {
        FusionLibraries.add(fusionLibName);
    }

    public static void addCacheLibrary(String dataLibName) {
        CacheLibraries.add(dataLibName);
    }

    public static void addDotnetLibrary(String dataLibName) {
        DotnetLibraries.add(dataLibName);
    }

    // This redirects library loading to the libraries we want the game to use.
    public static void setupLibraryHooks(FusionConfig config) {
        RuntimeEvidence.recordCurrent("FUSION_NATIVE_ROUTING_INSTALLING", config.gamePackageId);
        try {
            runtimeConfig = config;
            setupNativeLibraries(config);
            RuntimeEvidence.recordCurrent("FUSION_NATIVE_ROUTING_READY", config.codeCacheDirectory);
        } catch (RuntimeException error) {
            RuntimeEvidence.recordCurrent(
                    "FUSION_NATIVE_ROUTING_FAILED",
                    error.getClass().getSimpleName() + ":" + error.getMessage()
            );
            throw error;
        } catch (Error error) {
            RuntimeEvidence.recordCurrent(
                    "FUSION_NATIVE_ROUTING_FAILED",
                    error.getClass().getSimpleName()
            );
            throw error;
        }
    }

    public static String findLibrary(String name) {
        FusionConfig config = runtimeConfig;
        if (config == null) return null;
        String directory;
        if (FusionLibraries.contains(name)) directory = config.appLibraryDirectory;
        else if (DotnetLibraries.contains(name)) directory = config.dotnetDirectory;
        else if (CacheLibraries.contains(name)) directory = config.codeCacheDirectory;
        else directory = config.gameLibraryDirectory;
        File library = new File(directory, "lib" + name + ".so");
        return library.isFile() ? library.getAbsolutePath() : null;
    }

    private static void setupNativeLibraries(FusionConfig config) {
        try {
            File overrides = new File(config.codeCacheDirectory, "native-overrides");
            if (!overrides.isDirectory() && !overrides.mkdirs()) {
                throw new IllegalStateException("Cannot create native library overrides");
            }
            for (String name : CacheLibraries) linkLibrary(overrides, name, config.codeCacheDirectory);
            for (String name : FusionLibraries) linkLibrary(overrides, name, config.appLibraryDirectory);
            for (String name : DotnetLibraries) linkLibrary(overrides, name, config.dotnetDirectory);

            Field pathListField = BaseDexClassLoader.class.getDeclaredField("pathList");
            pathListField.setAccessible(true);
            Object pathList = pathListField.get(BootstrapActivity.class.getClassLoader());
            Method addNativePath = pathList.getClass().getDeclaredMethod("addNativePath", Collection.class);
            addNativePath.setAccessible(true);
            prependNativePath(pathList, addNativePath, config.gameLibraryDirectory);
            prependNativePath(pathList, addNativePath, overrides.getAbsolutePath());
        } catch (Exception error) {
            throw new IllegalStateException("Cannot configure libraries", error);
        }
    }

    private static void linkLibrary(File directory, String name, String source) throws Exception {
        File link = new File(directory, "lib" + name + ".so");
        try {
            if (!link.delete()) {
                try {
                    Os.lstat(link.getAbsolutePath());
                    throw new IllegalStateException("Cannot replace " + link);
                } catch (android.system.ErrnoException error) {
                    if (error.errno != android.system.OsConstants.ENOENT) throw error;
                }
            }
            Os.symlink(source + "/lib" + name + ".so", link.getAbsolutePath());
            RuntimeEvidence.recordCurrent("FUSION_NATIVE_LIBRARY_LINKED", name);
        } catch (Exception error) {
            RuntimeEvidence.recordCurrent(
                    "FUSION_NATIVE_LIBRARY_LINK_FAILED",
                    name + ":" + error.getClass().getSimpleName()
            );
            throw error;
        }
    }

    private static void prependNativePath(Object pathList, Method addNativePath, String path)
            throws ReflectiveOperationException {
        Field elementsField = pathList.getClass().getDeclaredField("nativeLibraryPathElements");
        elementsField.setAccessible(true);
        int previousCount = Array.getLength(elementsField.get(pathList));
        addNativePath.invoke(pathList, List.of(path));
        Object elements = elementsField.get(pathList);
        int count = Array.getLength(elements);
        if (count == previousCount) return;
        Object added = Array.get(elements, count - 1);
        for (int i = count - 1; i > 0; i--) Array.set(elements, i, Array.get(elements, i - 1));
        Array.set(elements, 0, added);
    }
}
