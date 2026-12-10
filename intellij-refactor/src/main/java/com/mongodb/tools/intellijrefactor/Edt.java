package com.mongodb.tools.intellijrefactor;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.project.Project;
import com.mongodb.tools.intellijrefactor.daemon.DaemonException;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/** Work marshalled from the daemon's worker thread to the EDT, with failures rethrown on the caller. */
public final class Edt {

    private Edt() {
    }

    public static void run(final Runnable runnable) {
        ApplicationManager.getApplication().invokeAndWait(runnable);
    }

    /**
     * Runs supplier on the EDT via DumbService.smartInvokeLater, i.e. only once the project is in smart mode, and
     * waits for it (bounded).
     */
    public static <T> T computeWhenSmart(final Project project, final long timeoutMs, final Supplier<T> supplier) {
        AtomicReference<T> result = new AtomicReference<>();
        AtomicReference<RuntimeException> failure = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        DumbService.getInstance(project).smartInvokeLater(() -> {
            try {
                result.set(supplier.get());
            } catch (RuntimeException e) {
                failure.set(e);
            } finally {
                done.countDown();
            }
        });
        try {
            if (!done.await(timeoutMs, TimeUnit.MILLISECONDS)) {
                throw new DaemonException("PROJECT_NOT_READY", "the project did not reach smart mode within " + timeoutMs + "ms");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DaemonException("INTERRUPTED", "interrupted while waiting for smart mode");
        }
        if (failure.get() != null) {
            throw failure.get();
        }
        return result.get();
    }

    public static void saveAllDocuments() {
        run(() -> FileDocumentManager.getInstance().saveAllDocuments());
    }
}
