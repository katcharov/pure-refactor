package com.mongodb.tools.intellijrefactor;

import com.intellij.openapi.application.PathManager;
import com.intellij.psi.stubs.StubIndex;
import com.intellij.psi.stubs.StubIndexImpl;
import com.intellij.util.indexing.FileBasedIndex;
import com.intellij.util.indexing.FileBasedIndexImpl;
import com.intellij.util.indexing.FileBasedIndexExtension;
import com.intellij.util.indexing.IndexingStamp;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Whether the IDE sandbox's index can be trusted, across daemon processes. The daemon always ends with Runtime.halt
 * (see CLAUDE.md).
 */
public final class SandboxState {

    static final String FILE_NAME = "refactor-daemon.state";
    static final String CLEAN = "clean";
    static final String RUNNING = "running";
    private static final long DEFAULT_FLUSH_TIMEOUT_MS = 30_000;

    private static volatile String pendingRecovery;

    private SandboxState() {
    }

    /** If beginSession found an unclean last session, asks IntelliJ to rebuild every index now (once). */
    public static void recoverIndexesIfPending() {
        String previous = pendingRecovery;
        if (previous == null) {
            return;
        }
        pendingRecovery = null;
        long start = System.currentTimeMillis();
        FileBasedIndexImpl indexes = (FileBasedIndexImpl) FileBasedIndex.getInstance();
        indexes.waitUntilIndicesAreInitialized();
        int count = 0;
        for (FileBasedIndexExtension<?, ?> extension : FileBasedIndexExtension.EXTENSION_POINT_NAME.getExtensionList()) {
            indexes.requestRebuild(extension.getName(), new Exception("refactor daemon: previous session did not end "
                    + "cleanly (record: " + previous + ")"));
            count++;
        }
        DaemonLog.log("sandbox state: requested IntelliJ's own rebuild of " + count + " indexes in "
                + (System.currentTimeMillis() - start) + "ms");
    }

    private static Path file() {
        return Path.of(PathManager.getSystemPath(), FILE_NAME);
    }

    /** Recovers from an unclean last session (loudly), then records that a session is running. */
    public static void beginSession() {
        Path file = file();
        String previous = "missing";
        try {
            if (Files.exists(file)) {
                previous = Files.readString(file).trim();
            }
        } catch (IOException e) {
            previous = "unreadable (" + e + ")";
        }
        if (CLEAN.equals(previous)) {
            DaemonLog.log("sandbox state: the previous daemon ended cleanly (" + file + ")");
        } else {
            DaemonLog.log("sandbox state: UNCLEAN - the previous daemon session did not end cleanly (record: " + previous
                    + " in " + file + "); IntelliJ will be asked to rebuild all its indexes (once) before the first "
                    + "project opens, instead of trusting flags whose index data may be missing");
            pendingRecovery = previous;
        }
        write(RUNNING);
    }

    /**
     * Flushes the index storages (bounded by daemon.flushTimeoutMs, default 30 s), records a clean end if that
     * completed, and halts.
     */
    public static void haltAfterFlush(final int status) {
        long timeoutMs = Long.getLong("daemon.flushTimeoutMs", DEFAULT_FLUSH_TIMEOUT_MS);
        long start = System.currentTimeMillis();
        Throwable[] failure = {null};
        Thread flusher = new Thread(() -> {
            try {
                IndexingStamp.flushCaches();
                ((FileBasedIndexImpl) FileBasedIndex.getInstance()).flushIndexes();
                ((StubIndexImpl) StubIndex.getInstance()).flush();
            } catch (Throwable t) {
                failure[0] = t;
            }
        }, "refactor-daemon-flush");
        flusher.setDaemon(true);
        flusher.start();
        try {
            flusher.join(timeoutMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (flusher.isAlive()) {
            DaemonLog.log("sandbox state: flushing the indexes did not finish within " + timeoutMs
                    + "ms; the record stays '" + RUNNING + "' and the next start rebuilds the index");
        } else if (failure[0] != null) {
            DaemonLog.log("sandbox state: flushing the indexes failed (" + failure[0] + "); the record stays '" + RUNNING
                    + "' and the next start rebuilds the index");
        } else {
            write(CLEAN);
            DaemonLog.log("sandbox state: indexes flushed in " + (System.currentTimeMillis() - start) + "ms; recorded '" + CLEAN + "'");
        }
        Runtime.getRuntime().halt(status);
    }

    private static void write(final String value) {
        try {
            Files.writeString(file(), value);
        } catch (IOException e) {
            DaemonLog.log("sandbox state: cannot write " + file() + ": " + e);
        }
    }
}
