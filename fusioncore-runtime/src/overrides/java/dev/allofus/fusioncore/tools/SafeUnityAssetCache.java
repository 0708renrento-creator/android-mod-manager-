package dev.allofus.fusioncore.tools;

import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Builds Unity's copied asset cache in a sibling staging directory and swaps it
 * into place only after every APK asset has been copied and verified.
 */
public final class SafeUnityAssetCache {
    private static final String MARKER = ".fusion_copied";
    private static final String SWAP_SENTINEL = ".fusioncore_asset_swap_in_progress";
    private static final String STAGE_SUFFIX = ".fusioncore-assets-stage";
    private static final String BACKUP_SUFFIX = ".fusioncore-assets-backup";
    private static final int BUFFER_SIZE = 64 * 1024;

    private SafeUnityAssetCache() {}

    public static boolean isCacheComplete(List<File> apkFiles, File outputFolder) {
        try {
            if (apkFiles == null || outputFolder == null) return false;
            List<File> apks = new ArrayList<>();
            for (File apk : apkFiles) {
                if (apk == null || !apk.isFile()) return false;
                if (!apks.contains(apk)) apks.add(apk);
            }
            if (apks.isEmpty()) return false;
            File output = outputFolder.getAbsoluteFile();
            if (Files.isSymbolicLink(output.toPath())) return false;
            return isCompleteCache(output, apks, hashAssets(apks));
        } catch (Exception ignored) {
            return false;
        }
    }

    public static void copyAssets(List<File> apkFiles, File outputFolder) throws IOException {
        if (outputFolder == null) throw new IOException("Unity asset output folder is null");
        List<File> apks = new ArrayList<>();
        for (File apk : apkFiles) {
            if (apk == null || !apk.isFile()) throw new IOException("Game APK is unavailable");
            if (!apks.contains(apk)) apks.add(apk);
        }
        if (apks.isEmpty()) throw new IOException("No game APKs were provided");

        byte[] fingerprint = hashAssets(apks);
        File absoluteOutput = outputFolder.getAbsoluteFile();
        if (Files.isSymbolicLink(absoluteOutput.toPath())) {
            throw new IOException("Unity asset output must not be a symbolic link");
        }
        File parent = absoluteOutput.getParentFile();
        if (parent == null) throw new IOException("Unity asset output has no parent directory");
        if (!parent.isDirectory() && !parent.mkdirs()) {
            throw new IOException("Cannot create Unity asset parent directory: " + parent);
        }

        File stage = new File(parent, absoluteOutput.getName() + STAGE_SUFFIX);
        File backup = new File(parent, absoluteOutput.getName() + BACKUP_SUFFIX);
        recoverInterruptedSwap(absoluteOutput, stage, backup, apks, fingerprint);

        if (isCompleteCache(absoluteOutput, apks, fingerprint)) return;

        if (stage.exists() && !deleteRecursively(stage)) {
            throw new IOException("Cannot clear stale Unity asset staging directory");
        }
        if (!stage.mkdirs()) throw new IOException("Cannot create Unity asset staging directory");

        boolean committed = false;
        try {
            copyApkAssets(apks, stage);
            writeSynced(new File(stage, MARKER), fingerprint);
            if (!isCompleteCache(stage, apks, fingerprint)) {
                throw new IOException("Staged Unity asset cache failed final verification");
            }

            if (absoluteOutput.exists()) {
                if (!absoluteOutput.isDirectory()) {
                    throw new IOException("Unity asset output exists but is not a directory");
                }
                writeSynced(new File(absoluteOutput, SWAP_SENTINEL),
                        "fusioncore-assets-v1".getBytes(java.nio.charset.StandardCharsets.UTF_8));
                moveDirectory(absoluteOutput, backup);
            }

            try {
                moveDirectory(stage, absoluteOutput);
                if (!isCompleteCache(absoluteOutput, apks, fingerprint)) {
                    throw new IOException("Committed Unity asset cache failed verification");
                }
                committed = true;
            } catch (IOException commitError) {
                if (backup.exists()) {
                    try {
                        if (absoluteOutput.exists() && !deleteRecursively(absoluteOutput)) {
                            throw new IOException("Cannot remove incomplete new asset cache before rollback");
                        }
                        moveDirectory(backup, absoluteOutput);
                        File sentinel = new File(absoluteOutput, SWAP_SENTINEL);
                        if (sentinel.exists() && !sentinel.delete()) {
                            commitError.addSuppressed(new IOException("Could not remove asset swap sentinel"));
                        }
                    } catch (IOException rollbackError) {
                        commitError.addSuppressed(rollbackError);
                    }
                }
                throw commitError;
            }

            if (backup.exists() && !deleteRecursively(backup)) {
                throw new IOException("New Unity asset cache is valid, but the previous cache backup could not be removed");
            }
        } finally {
            if (!committed && stage.exists()) {
                deleteRecursively(stage);
            }
        }
    }

    private static void recoverInterruptedSwap(
            File output, File stage, File backup, List<File> apks, byte[] fingerprint
    ) throws IOException {
        if (Files.isSymbolicLink(backup.toPath())) {
            throw new IOException("Unity asset backup must not be a symbolic link");
        }
        if (backup.exists()) {
            File sentinel = new File(backup, SWAP_SENTINEL);
            if (!sentinel.isFile()) {
                throw new IOException("Unrecognized Unity asset backup exists; refusing to delete or replace it");
            }
            if (isCompleteCache(output, apks, fingerprint)) {
                if (!deleteRecursively(backup)) {
                    throw new IOException("Cannot remove completed Unity asset backup");
                }
            } else {
                if (output.exists() && !deleteRecursively(output)) {
                    throw new IOException("Cannot clear incomplete Unity asset output before rollback");
                }
                moveDirectory(backup, output);
                File restoredSentinel = new File(output, SWAP_SENTINEL);
                if (restoredSentinel.exists() && !restoredSentinel.delete()) {
                    throw new IOException("Cannot remove recovered asset swap sentinel");
                }
            }
        } else if (output.exists()) {
            File sentinel = new File(output, SWAP_SENTINEL);
            if (sentinel.exists() && !sentinel.delete()) {
                throw new IOException("Cannot remove incomplete asset swap sentinel");
            }
        }

        if (stage.exists() && !deleteRecursively(stage)) {
            throw new IOException("Cannot remove abandoned Unity asset staging directory");
        }
    }

    private static void copyApkAssets(List<File> apks, File stage) throws IOException {
        String root = stage.getCanonicalPath() + File.separator;
        byte[] buffer = new byte[BUFFER_SIZE];
        for (File apk : apks) {
            try (ZipFile zip = new ZipFile(apk)) {
                Enumeration<? extends ZipEntry> entries = zip.entries();
                while (entries.hasMoreElements()) {
                    ZipEntry entry = entries.nextElement();
                    String name = entry.getName();
                    if (name == null || !name.startsWith("assets/")) continue;
                    String relative = name.substring("assets/".length());
                    if (entry.isDirectory()) continue;
                    File target = resolveInside(stage, relative, root);
                    File parent = target.getParentFile();
                    if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                        throw new IOException("Cannot create Unity asset directory: " + parent);
                    }
                    CRC32 crc = new CRC32();
                    long copied = 0L;
                    try (java.io.InputStream input = zip.getInputStream(entry);
                         FileOutputStream output = new FileOutputStream(target, false)) {
                        int count;
                        while ((count = input.read(buffer)) != -1) {
                            copied = safeAdd(copied, count);
                            crc.update(buffer, 0, count);
                            output.write(buffer, 0, count);
                        }
                        output.flush();
                        output.getFD().sync();
                    } catch (ArithmeticException overflow) {
                        throw new IOException("Unity asset is too large", overflow);
                    }
                    if (entry.getSize() >= 0L && copied != entry.getSize()) {
                        throw new IOException("Unity asset size mismatch: " + name);
                    }
                    if (entry.getCrc() >= 0L && crc.getValue() != entry.getCrc()) {
                        throw new IOException("Unity asset CRC mismatch: " + name);
                    }
                }
            }
        }
    }

    private static boolean isCompleteCache(File output, List<File> apks, byte[] fingerprint) {
        try {
            File marker = new File(output, MARKER);
            if (Files.isSymbolicLink(output.toPath()) || Files.isSymbolicLink(marker.toPath())
                    || !output.isDirectory() || !marker.isFile()
                    || marker.length() != fingerprint.length) return false;
            byte[] actual = Files.readAllBytes(marker.toPath());
            if (!MessageDigest.isEqual(fingerprint, actual)) return false;

            Map<String, AssetFingerprint> expected = expectedFinalAssetFingerprints(apks);
            String root = output.getCanonicalPath() + File.separator;
            for (Map.Entry<String, AssetFingerprint> item : expected.entrySet()) {
                File target = resolveInside(output, item.getKey(), root);
                AssetFingerprint expectedFile = item.getValue();
                if (Files.isSymbolicLink(target.toPath()) || !target.isFile()
                        || target.length() != expectedFile.size
                        || crcFile(target) != expectedFile.crc) return false;
            }
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    private static Map<String, AssetFingerprint> expectedFinalAssetFingerprints(List<File> apks) throws IOException {
        Map<String, AssetFingerprint> expected = new LinkedHashMap<>();
        for (File apk : apks) {
            try (ZipFile zip = new ZipFile(apk)) {
                Enumeration<? extends ZipEntry> entries = zip.entries();
                while (entries.hasMoreElements()) {
                    ZipEntry entry = entries.nextElement();
                    String name = entry.getName();
                    if (entry.isDirectory() || name == null || !name.startsWith("assets/")) continue;
                    if (entry.getSize() < 0L || entry.getCrc() < 0L) {
                        throw new IOException("Unknown Unity asset integrity metadata: " + name);
                    }
                    String relative = name.substring("assets/".length());
                    validateRelativePath(relative);
                    expected.put(relative, new AssetFingerprint(entry.getSize(), entry.getCrc()));
                }
            }
        }
        if (expected.isEmpty()) throw new IOException("No Unity assets were found in the game APKs");
        return expected;
    }

    private static long crcFile(File file) throws IOException {
        CRC32 crc = new CRC32();
        byte[] buffer = new byte[BUFFER_SIZE];
        try (FileInputStream input = new FileInputStream(file)) {
            int count;
            while ((count = input.read(buffer)) != -1) {
                crc.update(buffer, 0, count);
            }
        }
        return crc.getValue();
    }

    private static final class AssetFingerprint {
        final long size;
        final long crc;

        AssetFingerprint(long size, long crc) {
            this.size = size;
            this.crc = crc;
        }
    }

    private static byte[] hashAssets(List<File> apks) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (File apk : apks) {
                try (ZipFile zip = new ZipFile(apk)) {
                    Enumeration<? extends ZipEntry> entries = zip.entries();
                    while (entries.hasMoreElements()) {
                        ZipEntry entry = entries.nextElement();
                        String name = entry.getName();
                        if (entry.isDirectory() || name == null || !name.startsWith("assets/")) continue;
                        if (entry.getSize() < 0L || entry.getCrc() < 0L) {
                            throw new IOException("Unity asset metadata is incomplete: " + name);
                        }
                        String record = name + "\0" + entry.getSize() + ":" + entry.getCrc() + "\0";
                        digest.update(record.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    }
                }
            }
            return digest.digest();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IOException("SHA-256 is unavailable", impossible);
        }
    }

    private static File resolveInside(File root, String relative, String canonicalRoot) throws IOException {
        validateRelativePath(relative);
        File target = new File(root, relative);
        String canonical = target.getCanonicalPath();
        if (!canonical.startsWith(canonicalRoot)) {
            throw new IOException("Blocked Unity asset path outside output directory: " + relative);
        }
        return target;
    }

    private static void validateRelativePath(String relative) throws IOException {
        if (relative == null || relative.isEmpty() || relative.startsWith("/")
                || relative.indexOf('\\') >= 0 || relative.indexOf('\0') >= 0
                || relative.indexOf(':') >= 0) {
            throw new IOException("Invalid Unity asset path");
        }
        String[] parts = relative.split("/", -1);
        for (String part : parts) {
            if (part.isEmpty() || ".".equals(part) || "..".equals(part)) {
                throw new IOException("Invalid Unity asset path: " + relative);
            }
        }
    }

    private static void writeSynced(File file, byte[] data) throws IOException {
        try (FileOutputStream output = new FileOutputStream(file, false)) {
            output.write(data);
            output.flush();
            output.getFD().sync();
        }
    }

    private static void moveDirectory(File source, File destination) throws IOException {
        if (Files.isSymbolicLink(source.toPath()) || Files.isSymbolicLink(destination.toPath())) {
            throw new IOException("Asset transaction paths must not be symbolic links");
        }
        if (destination.exists()) throw new IOException("Asset transaction destination already exists: " + destination);
        Files.move(source.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE);
    }

    private static boolean deleteRecursively(File file) {
        if (file == null) return true;
        try {
            if (Files.isSymbolicLink(file.toPath())) {
                return Files.deleteIfExists(file.toPath());
            }
        } catch (IOException e) {
            return false;
        }
        if (!file.exists()) return true;
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children == null) return false;
            for (File child : children) {
                if (!deleteRecursively(child)) return false;
            }
        }
        return file.delete();
    }

    private static long safeAdd(long left, long right) throws ArithmeticException {
        if (left > Long.MAX_VALUE - right) throw new ArithmeticException("size overflow");
        return left + right;
    }

}
