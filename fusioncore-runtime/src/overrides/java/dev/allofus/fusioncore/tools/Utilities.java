package dev.allofus.fusioncore.tools;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.os.Build;
import android.os.Environment;
import android.util.Log;
import android.view.View;
import android.view.WindowInsets;

import androidx.annotation.Nullable;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

public class Utilities {
    private static final String TAG = "FusionCore";

    public static File getExternalFusionCoreDirectory(@Nullable String targetPackage, @Nullable String Folder) {
        File fusionStorage = new File(Environment.getExternalStorageDirectory(), "FusionCore");
        if (targetPackage != null) {
            fusionStorage = new File(fusionStorage, targetPackage);
        }
        if(Folder != null){
            fusionStorage = new File(fusionStorage, Folder);
        }
        if (!fusionStorage.exists()) {
            fusionStorage.mkdirs();
        }
        return fusionStorage;
    }
    public static void applyWindowInsets(View root, int basePadding) {
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int insetTop;
            int insetBottom;
            int insetLeft;
            int insetRight;

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars());
                insetTop = bars.top;
                insetBottom = bars.bottom;
                insetLeft = bars.left;
                insetRight = bars.right;
            } else {
                insetTop = insets.getSystemWindowInsetTop();
                insetBottom = insets.getSystemWindowInsetBottom();
                insetLeft = insets.getSystemWindowInsetLeft();
                insetRight = insets.getSystemWindowInsetRight();
            }

            v.setPadding(
                    basePadding + insetLeft,
                    basePadding + insetTop,
                    basePadding + insetRight,
                    basePadding + insetBottom
            );
            return insets;
        });
        root.requestApplyInsets();
    }

    public static String formatVersionText(String versionName, long versionCode) {
        if (versionCode > 0L) {
            return "v" + versionName + " (" + versionCode + ")";
        }
        return "v" + versionName;
    }
    public static void extractZipFromStream(ZipInputStream zis, File outputFolder) throws IOException {
        extractZipFromStream(zis, outputFolder, null);
    }

    public static void extractZipFromStream(ZipInputStream zis, File outputFolder, @Nullable String keepExistingPrefix) throws IOException {
        if (!outputFolder.exists() && !outputFolder.mkdirs()) {
            throw new IOException("Failed to create output directory: " + outputFolder.getAbsolutePath());
        }
        byte[] buffer = new byte[8192];
            String outputRoot = outputFolder.getCanonicalPath() + File.separator;
            ZipEntry ze;
            while ((ze = zis.getNextEntry()) != null) {
                String entryName = ze.getName();
                if (entryName == null || entryName.isEmpty()) {
                    zis.closeEntry();
                    continue;
                }

                File target = new File(outputFolder, entryName);
                String targetPath = target.getCanonicalPath();

                if (!targetPath.startsWith(outputRoot)) {
                    throw new IOException("Blocked zip entry outside output folder: " + entryName);
                }

                if (ze.isDirectory()) {
                    if (!target.exists() && !target.mkdirs()) {
                        throw new IOException("Failed to create directory: " + targetPath);
                    }
                } else if (keepExistingPrefix != null && entryName.startsWith(keepExistingPrefix) && target.isFile()) {
                    Log.i(TAG, "Keeping existing " + targetPath);
                } else {
                    File parent = target.getParentFile();
                    if (parent != null && !parent.exists() && !parent.mkdirs()) {
                        throw new IOException("Failed to create parent directory: " + parent.getAbsolutePath());
                    }

                    try (FileOutputStream fos = new FileOutputStream(target)) {
                        int count;
                        while ((count = zis.read(buffer)) != -1) {
                            fos.write(buffer, 0, count);
                        }
                    }
                }

                zis.closeEntry();
            }
    }
    public static void extractZipFromAssets(Context context, String assetName, File outputFolder) {
        extractZipFromAssets(context, assetName, outputFolder, null);
    }

    public static void extractZipFromAssets(Context context, String assetName, File outputFolder, @Nullable String keepExistingPrefix) {
        try {
            byte[] archiveHash = sha256Asset(context, assetName);
            String safeAssetName = assetName.replaceAll("[^A-Za-z0-9._-]", "_");
            String markerName = ".fusioncore-" + safeAssetName + ".manifest";
            if (SafeRuntimeArchiveInstaller.isInstalled(outputFolder, markerName, archiveHash)) {
                Log.i(TAG, "Runtime archive already verified: " + assetName);
                return;
            }
            try (InputStream input = context.getAssets().open(assetName)) {
                SafeRuntimeArchiveInstaller.install(
                        input,
                        outputFolder,
                        keepExistingPrefix,
                        markerName,
                        archiveHash
                );
            }
            Log.i(TAG, "Runtime archive installed and verified: " + assetName);
        } catch (Exception e) {
            Log.e(TAG, "Failed to install runtime archive safely: " + assetName, e);
            // Do not let BootstrapActivity continue with a partial .NET or BepInEx tree.
            throw new IllegalStateException("Failed to extract runtime archive " + assetName, e);
        }
    }

    private static byte[] sha256Asset(Context context, String assetName) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[64 * 1024];
            try (InputStream input = context.getAssets().open(assetName)) {
                int count;
                while ((count = input.read(buffer)) != -1) {
                    digest.update(buffer, 0, count);
                }
            }
            return digest.digest();
        } catch (NoSuchAlgorithmException e) {
            throw new IOException("SHA-256 is unavailable", e);
        }
    }

    public static boolean copyAssets(ApplicationInfo gameInfo, File outputFolder) {
        if (gameInfo == null) {
            throw new IllegalStateException("Game application information is unavailable");
        }
        List<File> apks = new ArrayList<>();
        if (gameInfo.sourceDir != null && !gameInfo.sourceDir.isEmpty()) {
            apks.add(new File(gameInfo.sourceDir));
        }
        if (gameInfo.splitSourceDirs != null) {
            for (String path : gameInfo.splitSourceDirs) {
                if (path != null && !path.isEmpty()) apks.add(new File(path));
            }
        }
        try {
            SafeUnityAssetCache.copyAssets(apks, outputFolder);
            return true;
        } catch (IOException e) {
            Log.e(TAG, "Failed to build Unity asset cache safely", e);
            // BootstrapActivity catches this and stops before launching the game.
            throw new IllegalStateException("Failed to prepare Unity Data assets", e);
        }
    }

    public static boolean deleteRecursive(File file) {
        if (file == null || !file.exists()) {
            return true;
        }

        if (file.isDirectory()) {
            File[] files = file.listFiles();
            if (files != null) {
                for (File f : files) {
                    if (!deleteRecursive(f)) {
                        return false;
                    }
                }
            }
        }

        return file.delete();
    }

    public static void extractZipFromInputStream(InputStream inputStream, File OutPutFolder) {
            try (ZipInputStream zis = new ZipInputStream(new BufferedInputStream(inputStream))) {
                extractZipFromStream(zis, OutPutFolder);
        } catch (IOException e) {
            Log.e(TAG, "Failed to extract zip from InputStream!", e);
        }
    }
}
