package dev.allofus.fusioncore.tools;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Installs an embedded runtime ZIP without exposing partially written destination files.
 * Each file is staged and atomically replaced; the manifest is written last. If the
 * process stops during commit, the missing/invalid manifest forces a complete retry.
 */
public final class SafeRuntimeArchiveInstaller {
    private static final int MANIFEST_MAGIC = 0x46435241; // FCRA
    private static final int MANIFEST_VERSION = 1;
    private static final int MAX_ENTRIES = 10_000;
    private static final long MAX_ENTRY_BYTES = 512L * 1024L * 1024L;
    private static final long MAX_TOTAL_BYTES = 2L * 1024L * 1024L * 1024L;
    private static final int BUFFER_SIZE = 64 * 1024;

    private SafeRuntimeArchiveInstaller() {}

    public static boolean isInstalled(File outputFolder, String markerName, byte[] expectedHash) {
        if (outputFolder == null || markerName == null || expectedHash == null || expectedHash.length != 32
                || Files.isSymbolicLink(outputFolder.toPath())) {
            return false;
        }
        File marker = new File(outputFolder, markerName);
        if (Files.isSymbolicLink(marker.toPath()) || !marker.isFile()) return false;
        try (DataInputStream input = new DataInputStream(new BufferedInputStream(new FileInputStream(marker)))) {
            if (input.readInt() != MANIFEST_MAGIC || input.readInt() != MANIFEST_VERSION) return false;
            byte[] actualHash = new byte[32];
            input.readFully(actualHash);
            if (!java.security.MessageDigest.isEqual(expectedHash, actualHash)) return false;
            int count = input.readInt();
            if (count < 1 || count > MAX_ENTRIES) return false;
            String root = outputFolder.getCanonicalPath() + File.separator;
            for (int i = 0; i < count; i++) {
                String relative = input.readUTF();
                long expectedSize = input.readLong();
                long expectedCrc = input.readLong();
                if (expectedSize < 0L || expectedCrc < -1L) return false;
                File target = resolveInside(outputFolder, relative, root);
                if (Files.isSymbolicLink(target.toPath()) || !target.isFile()
                        || target.length() != expectedSize) return false;
                if (expectedCrc >= 0L && crcFile(target) != expectedCrc) return false;
            }
            return input.read() == -1;
        } catch (Exception ignored) {
            return false;
        }
    }

    public static void install(
            InputStream archiveInput,
            File outputFolder,
            String keepExistingPrefix,
            String markerName,
            byte[] archiveHash
    ) throws IOException {
        if (archiveInput == null || outputFolder == null || archiveHash == null || archiveHash.length != 32) {
            throw new IOException("Runtime archive install arguments are invalid");
        }
        validateMarkerName(markerName);

        File absoluteOutput = outputFolder.getAbsoluteFile();
        if (Files.isSymbolicLink(absoluteOutput.toPath())) {
            throw new IOException("Runtime output must not be a symbolic link");
        }
        File parent = absoluteOutput.getParentFile();
        if (parent == null) throw new IOException("Runtime output directory has no parent");
        if (!parent.isDirectory() && !parent.mkdirs()) {
            throw new IOException("Cannot create runtime output parent: " + parent);
        }
        if (absoluteOutput.exists() && !absoluteOutput.isDirectory()) {
            throw new IOException("Runtime output exists but is not a directory: " + absoluteOutput);
        }

        String safeStageName = absoluteOutput.getName() + "." + markerName.replace('.', '_') + ".stage";
        File stage = new File(parent, "." + safeStageName);
        if (stage.exists() && !deleteRecursively(stage)) {
            throw new IOException("Cannot clear previous runtime extraction staging directory");
        }
        if (!stage.mkdirs()) throw new IOException("Cannot create runtime extraction staging directory");

        List<StagedEntry> stagedEntries = new ArrayList<>();
        boolean committed = false;
        try {
            extractToStage(archiveInput, stage, stagedEntries, markerName);
            if (stagedEntries.isEmpty()) throw new IOException("Runtime archive contains no files");

            if (!absoluteOutput.isDirectory() && !absoluteOutput.mkdirs()) {
                throw new IOException("Cannot create runtime output directory");
            }
            String outputRoot = absoluteOutput.getCanonicalPath() + File.separator;
            File marker = new File(absoluteOutput, markerName);
            File markerTemp = new File(absoluteOutput, markerName + ".tmp");
            if (Files.isSymbolicLink(markerTemp.toPath())) {
                Files.deleteIfExists(markerTemp.toPath());
            }
            if (Files.isSymbolicLink(marker.toPath())) {
                throw new IOException("Runtime verification manifest must not be a symbolic link");
            }
            if (marker.exists() && !isKnownManifest(marker)) {
                throw new IOException("Existing file conflicts with the runtime verification manifest");
            }
            if (markerTemp.exists() && !markerTemp.delete()) {
                throw new IOException("Cannot clear incomplete runtime manifest");
            }

            List<ManifestEntry> installed = new ArrayList<>(stagedEntries.size());
            // Invalidate the old manifest before changing even one destination file.
            if (marker.exists() && !marker.delete()) {
                throw new IOException("Cannot invalidate previous runtime extraction manifest");
            }

            for (StagedEntry item : stagedEntries) {
                File destination = resolveInside(absoluteOutput, item.path, outputRoot);
                File destinationParent = destination.getParentFile();
                if (destinationParent != null && !destinationParent.isDirectory()
                        && !destinationParent.mkdirs()) {
                    throw new IOException("Cannot create runtime directory: " + destinationParent);
                }

                if (keepExistingPrefix != null && item.path.startsWith(keepExistingPrefix)
                        && destination.isFile()) {
                    installed.add(new ManifestEntry(item.path, destination.length(), -1L));
                    continue;
                }
                if (destination.exists() && !destination.isFile()) {
                    throw new IOException("Runtime file conflicts with an existing directory: " + item.path);
                }

                File temp = new File(destinationParent,
                        "." + destination.getName() + ".fusioncore-" + UUID.randomUUID() + ".tmp");
                try {
                    copyVerified(item.stagedFile, temp, item.size, item.crc);
                    Files.move(temp.toPath(), destination.toPath(),
                            StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } finally {
                    if (temp.exists()) temp.delete();
                }
                installed.add(new ManifestEntry(item.path, item.size, item.crc));
            }

            writeManifestAtomically(marker, markerTemp, archiveHash, installed);
            if (!isInstalled(absoluteOutput, markerName, archiveHash)) {
                throw new IOException("Runtime extraction manifest failed post-install verification");
            }
            committed = true;
        } finally {
            if (stage.exists() && !deleteRecursively(stage)) {
                // An orphan stage is harmless to the active runtime; the next invocation retries cleanup.
            }
            if (!committed) {
                File marker = new File(absoluteOutput, markerName);
                if (marker.exists() && !isInstalled(absoluteOutput, markerName, archiveHash)) {
                    marker.delete();
                }
            }
        }
    }

    private static void extractToStage(
            InputStream archiveInput,
            File stage,
            List<StagedEntry> result,
            String markerName
    ) throws IOException {
        Set<String> names = new HashSet<>();
        byte[] buffer = new byte[BUFFER_SIZE];
        long totalBytes = 0L;
        String root = stage.getCanonicalPath() + File.separator;
        try (ZipInputStream zip = new ZipInputStream(new BufferedInputStream(archiveInput))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                String rawName = entry.getName();
                String relative = normalizeEntryPath(rawName);
                if (entry.isDirectory()) {
                    zip.closeEntry();
                    continue;
                }
                if (relative.equals(markerName) || relative.equals(markerName + ".tmp")) {
                    throw new IOException("Runtime archive collides with its verification manifest");
                }
                if (!names.add(relative)) throw new IOException("Duplicate runtime ZIP entry: " + relative);
                if (result.size() >= MAX_ENTRIES) throw new IOException("Runtime archive has too many entries");
                if (entry.getSize() > MAX_ENTRY_BYTES) throw new IOException("Runtime archive entry is too large: " + relative);

                File stagedFile = resolveInside(stage, relative, root);
                File stagedParent = stagedFile.getParentFile();
                if (stagedParent != null && !stagedParent.isDirectory() && !stagedParent.mkdirs()) {
                    throw new IOException("Cannot create runtime staging directory");
                }

                CRC32 crc = new CRC32();
                long size = 0L;
                try (FileOutputStream output = new FileOutputStream(stagedFile, false)) {
                    int count;
                    while ((count = zip.read(buffer)) != -1) {
                        size = safeAdd(size, count);
                        totalBytes = safeAdd(totalBytes, count);
                        if (size > MAX_ENTRY_BYTES || totalBytes > MAX_TOTAL_BYTES) {
                            throw new IOException("Runtime archive exceeds extraction size limits");
                        }
                        crc.update(buffer, 0, count);
                        output.write(buffer, 0, count);
                    }
                    output.flush();
                    output.getFD().sync();
                }
                zip.closeEntry();
                if (entry.getSize() >= 0L && size != entry.getSize()) {
                    throw new IOException("Runtime ZIP entry size mismatch: " + relative);
                }
                if (entry.getCrc() >= 0L && crc.getValue() != entry.getCrc()) {
                    throw new IOException("Runtime ZIP entry CRC mismatch: " + relative);
                }
                result.add(new StagedEntry(relative, stagedFile, size, crc.getValue()));
            }
        } catch (ArithmeticException overflow) {
            throw new IOException("Runtime archive size overflow", overflow);
        }
    }

    private static boolean isKnownManifest(File marker) {
        try (DataInputStream input = new DataInputStream(new BufferedInputStream(new FileInputStream(marker)))) {
            return input.readInt() == MANIFEST_MAGIC && input.readInt() == MANIFEST_VERSION;
        } catch (Exception ignored) {
            return false;
        }
    }

    private static long crcFile(File file) throws IOException {
        CRC32 crc = new CRC32();
        byte[] buffer = new byte[BUFFER_SIZE];
        try (java.io.FileInputStream input = new java.io.FileInputStream(file)) {
            int count;
            while ((count = input.read(buffer)) != -1) {
                crc.update(buffer, 0, count);
            }
        }
        return crc.getValue();
    }

    private static void copyVerified(File source, File destination, long expectedSize, long expectedCrc)
            throws IOException {
        CRC32 crc = new CRC32();
        long size = 0L;
        byte[] buffer = new byte[BUFFER_SIZE];
        try (FileInputStream input = new FileInputStream(source);
             FileOutputStream output = new FileOutputStream(destination, false)) {
            int count;
            while ((count = input.read(buffer)) != -1) {
                size = safeAdd(size, count);
                crc.update(buffer, 0, count);
                output.write(buffer, 0, count);
            }
            output.flush();
            output.getFD().sync();
        } catch (ArithmeticException overflow) {
            throw new IOException("Runtime file size overflow", overflow);
        }
        if (size != expectedSize || crc.getValue() != expectedCrc) {
            throw new IOException("Staged runtime file changed before installation: " + source.getName());
        }
    }

    private static void writeManifestAtomically(
            File marker,
            File markerTemp,
            byte[] archiveHash,
            List<ManifestEntry> entries
    ) throws IOException {
        try (FileOutputStream raw = new FileOutputStream(markerTemp, false);
             DataOutputStream output = new DataOutputStream(new BufferedOutputStream(raw))) {
            output.writeInt(MANIFEST_MAGIC);
            output.writeInt(MANIFEST_VERSION);
            output.write(archiveHash);
            output.writeInt(entries.size());
            for (ManifestEntry entry : entries) {
                output.writeUTF(entry.path);
                output.writeLong(entry.size);
                output.writeLong(entry.crc);
            }
            output.flush();
            raw.getFD().sync();
        }
        Files.move(markerTemp.toPath(), marker.toPath(),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    private static File resolveInside(File root, String relative, String canonicalRoot) throws IOException {
        validateRelativePath(relative);
        File target = new File(root, relative);
        if (!target.getCanonicalPath().startsWith(canonicalRoot)) {
            throw new IOException("Blocked runtime archive path outside output directory: " + relative);
        }
        return target;
    }

    private static String normalizeEntryPath(String name) throws IOException {
        if (name == null || name.isEmpty() || name.startsWith("/")
                || name.indexOf('\\') >= 0 || name.indexOf('\0') >= 0 || name.indexOf(':') >= 0) {
            throw new IOException("Invalid runtime ZIP entry path");
        }
        String normalized = name;
        while (normalized.endsWith("/")) normalized = normalized.substring(0, normalized.length() - 1);
        validateRelativePath(normalized);
        return normalized;
    }

    private static void validateRelativePath(String relative) throws IOException {
        if (relative == null || relative.isEmpty() || relative.startsWith("/")) {
            throw new IOException("Invalid relative runtime path");
        }
        String[] parts = relative.split("/", -1);
        for (String part : parts) {
            if (part.isEmpty() || ".".equals(part) || "..".equals(part)) {
                throw new IOException("Invalid relative runtime path: " + relative);
            }
        }
    }

    private static void validateMarkerName(String markerName) throws IOException {
        if (markerName == null || markerName.isEmpty() || markerName.contains("/")
                || markerName.contains("\\") || markerName.equals(".") || markerName.equals("..")) {
            throw new IOException("Invalid runtime manifest name");
        }
    }

    private static long safeAdd(long left, long right) {
        if (left > Long.MAX_VALUE - right) throw new ArithmeticException("size overflow");
        return left + right;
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

    private static final class StagedEntry {
        final String path;
        final File stagedFile;
        final long size;
        final long crc;

        StagedEntry(String path, File stagedFile, long size, long crc) {
            this.path = path;
            this.stagedFile = stagedFile;
            this.size = size;
            this.crc = crc;
        }
    }

    private static final class ManifestEntry {
        final String path;
        final long size;
        final long crc;

        ManifestEntry(String path, long size, long crc) {
            this.path = path;
            this.size = size;
            this.crc = crc;
        }
    }
}
