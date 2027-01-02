package dev.allofus.fusioncore.tools;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class SafeRuntimeArchiveInstallerTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void installsRuntimeAndPreservesUserConfigAndPlugins() throws Exception {
        File output = new File(temporary.getRoot(), "BepInEx");
        File config = new File(output, "config/custom.cfg");
        File plugin = new File(output, "plugins/UserMod.dll");
        config.getParentFile().mkdirs();
        plugin.getParentFile().mkdirs();
        Files.write(config.toPath(), "user-config".getBytes(StandardCharsets.UTF_8));
        Files.write(plugin.toPath(), "user-plugin".getBytes(StandardCharsets.UTF_8));

        byte[] archive = zip(
                "core/Loader.dll", "loader-core",
                "config/default.cfg", "archive-default"
        );
        byte[] hash = sha256(archive);
        String marker = ".fusioncore-BepInEx-arm64.zip.manifest";
        SafeRuntimeArchiveInstaller.install(
                new ByteArrayInputStream(archive), output, "config/", marker, hash
        );

        assertEquals("loader-core", read(new File(output, "core/Loader.dll")));
        assertEquals("user-config", read(config));
        assertEquals("user-plugin", read(plugin));
        assertEquals("archive-default", read(new File(output, "config/default.cfg")));
        assertTrue(SafeRuntimeArchiveInstaller.isInstalled(output, marker, hash));
    }

    @Test
    public void repairsMissingExtractedFileWhenManifestNoLongerMatches() throws Exception {
        File output = new File(temporary.getRoot(), "dotnet");
        byte[] archive = zip("host/fxr/runtime.dll", "runtime");
        byte[] hash = sha256(archive);
        String marker = ".fusioncore-dotnet-arm64.zip.manifest";

        SafeRuntimeArchiveInstaller.install(
                new ByteArrayInputStream(archive), output, null, marker, hash
        );
        File runtime = new File(output, "host/fxr/runtime.dll");
        assertTrue(runtime.delete());
        assertFalse(SafeRuntimeArchiveInstaller.isInstalled(output, marker, hash));

        SafeRuntimeArchiveInstaller.install(
                new ByteArrayInputStream(archive), output, null, marker, hash
        );

        assertEquals("runtime", read(runtime));
        assertTrue(SafeRuntimeArchiveInstaller.isInstalled(output, marker, hash));
    }

    @Test
    public void repairsSameSizeCorruptionEvenWhenManifestAndLengthMatch() throws Exception {
        File output = new File(temporary.getRoot(), "dotnet");
        byte[] archive = zip("host/fxr/runtime.dll", "runtime");
        byte[] hash = sha256(archive);
        String marker = ".fusioncore-dotnet-arm64.zip.manifest";
        SafeRuntimeArchiveInstaller.install(
                new ByteArrayInputStream(archive), output, null, marker, hash
        );

        File runtime = new File(output, "host/fxr/runtime.dll");
        Files.write(runtime.toPath(), "corrupt".getBytes(StandardCharsets.UTF_8));
        assertEquals(7L, runtime.length());
        assertFalse(SafeRuntimeArchiveInstaller.isInstalled(output, marker, hash));

        SafeRuntimeArchiveInstaller.install(
                new ByteArrayInputStream(archive), output, null, marker, hash
        );

        assertEquals("runtime", read(runtime));
        assertTrue(SafeRuntimeArchiveInstaller.isInstalled(output, marker, hash));
    }

    @Test
    public void rejectsZipTraversalWithoutWritingOutsideOutput() throws Exception {
        File output = new File(temporary.getRoot(), "BepInEx");
        File existing = new File(output, "plugins/keep.dll");
        existing.getParentFile().mkdirs();
        Files.write(existing.toPath(), "keep-me".getBytes(StandardCharsets.UTF_8));
        byte[] archive = zip("../escape.dll", "blocked");

        try {
            SafeRuntimeArchiveInstaller.install(
                    new ByteArrayInputStream(archive),
                    output,
                    null,
                    ".fusioncore-runtime.manifest",
                    sha256(archive)
            );
            fail("Path traversal must be rejected");
        } catch (java.io.IOException expected) {
            assertEquals("keep-me", read(existing));
            assertFalse(new File(temporary.getRoot(), "escape.dll").exists());
            assertFalse(new File(output, ".fusioncore-runtime.manifest").exists());
        }
    }

    @Test
    public void doesNotMarkRuntimeInstalledWhenArchiveIsTruncated() throws Exception {
        File output = new File(temporary.getRoot(), "dotnet");
        byte[] archive = zip("runtime.dll", "runtime");
        byte[] truncated = new byte[]{1, 2, 3, 4};
        try {
            SafeRuntimeArchiveInstaller.install(
                    new ByteArrayInputStream(truncated),
                    output,
                    null,
                    ".fusioncore-dotnet.manifest",
                    sha256(archive)
            );
            fail("Truncated archive must fail");
        } catch (java.io.IOException expected) {
            assertFalse(new File(output, ".fusioncore-dotnet.manifest").exists());
        }
    }

    @Test
    public void refusesArchiveEntryThatCollidesWithVerificationManifest() throws Exception {
        File output = new File(temporary.getRoot(), "dotnet");
        String marker = ".fusioncore-runtime.manifest";
        byte[] archive = zip(marker, "not-a-manifest");
        try {
            SafeRuntimeArchiveInstaller.install(
                    new ByteArrayInputStream(archive), output, null, marker, sha256(archive)
            );
            fail("Archive must not overwrite its own verification manifest");
        } catch (java.io.IOException expected) {
            assertFalse(new File(output, marker).exists());
        }
    }

    @Test
    public void stagingCleanupDoesNotFollowSymbolicLinks() throws Exception {
        File output = new File(temporary.getRoot(), "dotnet");
        File outside = new File(temporary.getRoot(), "outside");
        assertTrue(outside.mkdirs());
        File protectedFile = new File(outside, "keep.txt");
        Files.write(protectedFile.toPath(), "protected".getBytes(StandardCharsets.UTF_8));
        String marker = ".fusioncore-dotnet-arm64.zip.manifest";
        String stageName = "." + output.getName() + "." + marker.replace('.', '_') + ".stage";
        File stage = new File(temporary.getRoot(), stageName);
        try {
            Files.createSymbolicLink(stage.toPath(), outside.toPath());
        } catch (UnsupportedOperationException | java.io.IOException | SecurityException unavailable) {
            org.junit.Assume.assumeNoException(unavailable);
        }

        byte[] archive = zip("host/fxr/runtime.dll", "runtime");
        SafeRuntimeArchiveInstaller.install(
                new ByteArrayInputStream(archive), output, null, marker, sha256(archive)
        );

        assertEquals("protected", read(protectedFile));
        assertFalse(Files.isSymbolicLink(stage.toPath()));
        assertTrue(SafeRuntimeArchiveInstaller.isInstalled(output, marker, sha256(archive)));
    }

    private byte[] zip(String... values) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            for (int i = 0; i < values.length; i += 2) {
                zip.putNextEntry(new ZipEntry(values[i]));
                zip.write(values[i + 1].getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    private byte[] sha256(byte[] bytes) throws Exception {
        return MessageDigest.getInstance("SHA-256").digest(bytes);
    }

    private String read(File file) throws Exception {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }
}
