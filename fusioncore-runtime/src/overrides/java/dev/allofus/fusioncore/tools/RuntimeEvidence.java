package dev.allofus.fusioncore.tools;

import android.content.Context;
import android.os.Process;
import android.util.Log;

import java.io.File;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Small cross-process breadcrumb journal for the embedded runtime.
 * It stores only timestamps, process IDs, event names and class names.
 */
public final class RuntimeEvidence {
    public static final String EXTRA_SESSION_ID = "jp.androidmodmanager.runtime.SESSION_ID";
    private static final String TAG = "FusionRuntimeEvidence";
    private static final String FILE_NAME = "fusioncore-runtime-events.tsv";
    private static final int MAX_READ_BYTES = 64 * 1024;
    private static final int MAX_FILE_BYTES = 256 * 1024;
    private static final Object JOURNAL_LOCK = new Object();
    private static final Pattern SESSION_PATTERN = Pattern.compile(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"
    );

    private static volatile Context appContext;
    private static volatile String activeSessionId;

    private RuntimeEvidence() {}

    public static boolean isValidSessionId(String value) {
        return value != null && SESSION_PATTERN.matcher(value).matches();
    }

    /** Starts a new launch session and clears only the previous diagnostic journal. */
    public static void startSession(Context context, String sessionId) {
        if (!isValidSessionId(sessionId)) {
            throw new IllegalArgumentException("Invalid runtime session ID");
        }
        appContext = context.getApplicationContext();
        activeSessionId = sessionId;
        writeEvent(sessionId, "LAUNCH_REQUESTED", "manager requested embedded runtime", true);
    }

    /** Attaches the isolated runtime process to the session created by the manager process. */
    public static void attachSession(Context context, String sessionId) {
        if (!isValidSessionId(sessionId)) {
            Log.e(TAG, "Bootstrap activity did not carry a valid runtime session ID");
            return;
        }
        appContext = context.getApplicationContext();
        activeSessionId = sessionId;
        recordCurrent("BOOTSTRAP_ACTIVITY_CREATED", "BootstrapActivity");
    }

    /**
     * Checks an event only in the current launch session. This is used to decide
     * whether an abandoned Bootstrap process should be reset before the next attempt.
     */
    public static boolean currentSessionHasEvent(String expectedEvent) {
        if (expectedEvent == null || !expectedEvent.matches("[A-Z_]{2,64}")) return false;
        String session = activeSessionId;
        Context context = appContext;
        if (session == null || context == null) return false;
        String journal = read(context);
        for (String line : journal.split("\\n")) {
            String[] parts = line.split("\\t", 5);
            if (parts.length == 5 && session.equals(parts[2]) && expectedEvent.equals(parts[3])) {
                return true;
            }
        }
        return false;
    }

    public static void recordCurrent(String event, String detail) {
        String session = activeSessionId;
        Context context = appContext;
        if (session == null || context == null) return;
        writeEvent(session, event, detail, false);
    }

    public static String read(Context context) {
        File file = new File(context.getApplicationContext().getFilesDir(), FILE_NAME);
        if (!file.isFile()) return "";
        synchronized (JOURNAL_LOCK) {
            try (RandomAccessFile input = new RandomAccessFile(file, "r");
                 FileChannel channel = input.getChannel();
                 FileLock ignored = channel.lock(0L, Long.MAX_VALUE, true)) {
                long length = input.length();
                long offset = Math.max(0L, length - MAX_READ_BYTES);
                input.seek(offset);
                byte[] bytes = new byte[(int) (length - offset)];
                input.readFully(bytes);
                String result = new String(bytes, StandardCharsets.UTF_8);
                if (offset > 0L) {
                    int firstNewline = result.indexOf('\n');
                    return firstNewline >= 0 ? result.substring(firstNewline + 1) : "";
                }
                return result;
            } catch (Exception error) {
                Log.e(TAG, "Failed to read runtime evidence journal", error);
                return "";
            }
        }
    }

    private static void writeEvent(String sessionId, String event, String detail, boolean truncate) {
        if (event == null || !event.matches("[A-Z_]{2,64}")) return;
        Context context = appContext;
        if (context == null) return;
        File file = new File(context.getFilesDir(), FILE_NAME);
        String safeDetail = detail == null ? "" : detail
                .replace('\t', ' ')
                .replace('\r', ' ')
                .replace('\n', ' ');
        if (safeDetail.length() > 240) safeDetail = safeDetail.substring(0, 240);
        String line = System.currentTimeMillis() + "\t" + Process.myPid() + "\t" +
                sessionId + "\t" + event + "\t" + safeDetail + "\n";
        byte[] bytes = line.getBytes(StandardCharsets.UTF_8);

        try {
            File parent = file.getParentFile();
            if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                throw new IllegalStateException("Cannot create runtime evidence directory");
            }
            synchronized (JOURNAL_LOCK) {
                try (RandomAccessFile output = new RandomAccessFile(file, "rw");
                     FileChannel channel = output.getChannel();
                     FileLock ignored = channel.lock()) {
                    if (truncate) {
                        output.setLength(0L);
                        output.seek(0L);
                    } else {
                        compactIfNeeded(output, channel);
                        output.seek(output.length());
                    }
                    writeFully(channel, bytes);
                    channel.force(true);
                }
            }
        } catch (Exception error) {
            Log.e(TAG, "Failed to append runtime event " + event, error);
        }
    }

    /**
     * Keep the journal bounded even if an Activity lifecycle repeatedly emits events.
     * We retain only whole recent lines; the current session request normally remains in
     * the retained portion because a session contains a small, finite number of milestones.
     */
    private static void compactIfNeeded(RandomAccessFile file, FileChannel channel) throws Exception {
        long length = file.length();
        if (length <= MAX_FILE_BYTES) return;
        long offset = Math.max(0L, length - MAX_READ_BYTES);
        file.seek(offset);
        byte[] tail = new byte[(int) (length - offset)];
        file.readFully(tail);
        int start = 0;
        if (offset > 0L) {
            while (start < tail.length && tail[start] != '\n') start++;
            if (start < tail.length) start++;
        }
        file.setLength(0L);
        file.seek(0L);
        if (start < tail.length) {
            byte[] retained = new byte[tail.length - start];
            System.arraycopy(tail, start, retained, 0, retained.length);
            writeFully(channel, retained);
        }
        file.seek(file.length());
    }

    private static void writeFully(FileChannel channel, byte[] bytes) throws Exception {
        ByteBuffer buffer = ByteBuffer.wrap(bytes);
        while (buffer.hasRemaining()) {
            channel.write(buffer);
        }
    }
}
