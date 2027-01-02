package dev.allofus.fusioncore.tools;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class SafeUnityAssetCacheTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void copiesAssetsAndWritesCompletionMarker() throws Exception {
        File apk = createApk("game.apk", "assets/bin/Data/globalgamemanagers", "new-data");
        File output = new File(temporary.getRoot(), "FusionCore/Assets");

        SafeUnityAssetCache.copyAssets(List.of(apk), output);

        assertEquals("new-data", read(new File(output, "bin/Data/globalgamemanagers")));
        assertTrue(new File(output, ".fusion_copied").isFile());
    }

    @Test
    public void repairsMissingAssetEvenWhenFingerprintMarkerExists() throws Exception {
        File apk = createApk("game.apk", "assets/bin/Data/globalgamemanagers", "game-data");
        File output = new File(temporary.getRoot(), "FusionCore/Assets");
        SafeUnityAssetCache.copyAssets(List.of(apk), output);

        File copied = new File(output, "bin/Data/globalgamemanagers");
        assertTrue(copied.delete());
        SafeUnityAssetCache.copyAssets(List.of(apk), output);

        assertEquals("game-data", read(copied));
        assertTrue(new File(output, ".fusion_copied").isFile());
    }

    @Test
    public void repairsSameSizeCorruptionEvenWhenMarkerAndFileLengthMatch() throws Exception {
        File apk = createApk("game.apk", "assets/bin/Data/globalgamemanagers", "game-data");
        File output = new File(temporary.getRoot(), "FusionCore/Assets");
        SafeUnityAssetCache.copyAssets(List.of(apk), output);

        File copied = new File(output, "bin/Data/globalgamemanagers");
        Files.write(copied.toPath(), "evil-data".getBytes(StandardCharsets.UTF_8));
        assertEquals(9L, copied.length());
        assertTrue(new File(output, ".fusion_copied").isFile());
        assertFalse(SafeUnityAssetCache.isCacheComplete(List.of(apk), output));

        SafeUnityAssetCache.copyAssets(List.of(apk), output);

        assertEquals("game-data", read(copied));
        assertTrue(SafeUnityAssetCache.isCacheComplete(List.of(apk), output));
    }

    @Test
    public void failedUpdateDoesNotDeletePreviousCompleteAssets() throws Exception {
        File oldApk = createApk("old.apk", "assets/bin/Data/globalgamemanagers", "old-game-data");
        File output = new File(temporary.getRoot(), "FusionCore/Assets");
        SafeUnityAssetCache.copyAssets(List.of(oldApk), output);
        File copied = new File(output, "bin/Data/globalgamemanagers");

        File maliciousApk = createApk("malicious.apk", "assets/../../outside.txt", "blocked");
        try {
            SafeUnityAssetCache.copyAssets(List.of(maliciousApk), output);
            fail("Path traversal must be rejected");
        } catch (java.io.IOException expected) {
            assertEquals("old-game-data", read(copied));
            assertTrue(new File(output, ".fusion_copied").isFile());
            assertFalse(new File(temporary.getRoot(), "outside.txt").exists());
        }
    }

    @Test
    public void restoresBackupAfterInterruptedDirectorySwapThenCompletesUpdate() throws Exception {
        File oldApk = createApk("old.apk", "assets/bin/Data/version", "old");
        File newApk = createApk("new.apk", "assets/bin/Data/version", "new");
        File output = new File(temporary.getRoot(), "FusionCore/Assets");
        SafeUnityAssetCache.copyAssets(List.of(oldApk), output);

        File backup = new File(output.getParentFile(), "." + output.getName() + ".fusioncore-assets-backup");
        File sentinel = new File(output, ".fusioncore_asset_swap_in_progress");
        Files.write(sentinel.toPath(), "fusioncore-assets-v1".getBytes(StandardCharsets.UTF_8));
        Files.move(output.toPath(), backup.toPath());
        assertTrue(output.mkdirs());
        Files.write(new File(output, "partial.tmp").toPath(), new byte[]{1, 2, 3});

        SafeUnityAssetCache.copyAssets(List.of(newApk), output);

        assertEquals("new", read(new File(output, "bin/Data/version")));
        assertFalse(backup.exists());
        assertFalse(new File(output, ".fusioncore_asset_swap_in_progress").exists());
    }

    @Test
    public void stagingCleanupDoesNotFollowSymbolicLinks() throws Exception {
        File apk = createApk("game.apk", "assets/bin/Data/version", "new-data");
        File output = new File(temporary.getRoot(), "FusionCore/Assets");
        File outside = new File(temporary.getRoot(), "outside");
        assertTrue(outside.mkdirs());
        File protectedFile = new File(outside, "keep.txt");
        Files.write(protectedFile.toPath(), "protected".getBytes(StandardCharsets.UTF_8));
        File stage = new File(output.getParentFile(), "." + output.getName() + ".fusioncore-assets-stage");
        stage.getParentFile().mkdirs();
        try {
            Files.createSymbolicLink(stage.toPath(), outside.toPath());
        } catch (UnsupportedOperationException | java.io.IOException | SecurityException unavailable) {
            org.junit.Assume.assumeNoException(unavailable);
        }

        SafeUnityAssetCache.copyAssets(List.of(apk), output);

        assertEquals("protected", read(protectedFile));
        assertFalse(Files.isSymbolicLink(stage.toPath()));
        assertEquals("new-data", read(new File(output, "bin/Data/version")));
    }

    private File createApk(String name, String entryName, String content) throws Exception {
        File file = new File(temporary.getRoot(), name);
        try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(file))) {
            zip.putNextEntry(new ZipEntry(entryName));
            zip.write(content.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return file;
    }

    private String read(File file) throws Exception {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }
}
