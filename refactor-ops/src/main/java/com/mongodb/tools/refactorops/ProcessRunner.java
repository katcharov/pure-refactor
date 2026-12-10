package com.mongodb.tools.refactorops;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Runs an external command to completion in the foreground, capturing stdout and stderr, bounded by
 * -Drefactorops.processTimeoutMs (default 1 hour): a command still running then is killed with its descendants and
 * reported (a hung Gradle or git must not hang validate/commit forever).
 */
public final class ProcessRunner {

    private static final long TIMEOUT_MS = Long.getLong("refactorops.processTimeoutMs", 3_600_000L);

    private ProcessRunner() {
    }

    /** Exit code plus captured output. */
    public static final class Result {
        public final int exitCode;
        public final String stdout;
        public final String stderr;

        Result(final int exitCode, final String stdout, final String stderr) {
            this.exitCode = exitCode;
            this.stdout = stdout;
            this.stderr = stderr;
        }

        public boolean ok() {
            return exitCode == 0;
        }
    }

    public static Result run(final Path cwd, final String... command) throws IOException {
        return run(cwd, null, Arrays.asList(command));
    }

    public static Result run(final Path cwd, final Map<String, String> env, final List<String> command) throws IOException {
        ProcessBuilder builder = new ProcessBuilder(new ArrayList<>(command)).directory(cwd.toFile());
        if (env != null) {
            builder.environment().putAll(env);
        }
        Process process = builder.start();
        process.getOutputStream().close();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        IOException[] readFailure = new IOException[1];
        Thread errReader = new Thread(() -> copy(process.getErrorStream(), err, readFailure), "stderr-reader");
        Thread outReader = new Thread(() -> copy(process.getInputStream(), out, readFailure), "stdout-reader");
        errReader.start();
        outReader.start();
        try {
            if (!process.waitFor(TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
                throw new IOException(command + " did not finish within " + TIMEOUT_MS + " ms (-Drefactorops.processTimeoutMs); killed it");
            }
            int exit = process.exitValue();
            errReader.join();
            outReader.join();
            synchronized (readFailure) {
                if (readFailure[0] != null) {
                    throw new IOException("cannot read the output of " + command, readFailure[0]);
                }
            }
            return new Result(exit, out.toString(StandardCharsets.UTF_8.name()), err.toString(StandardCharsets.UTF_8.name()));
        } catch (InterruptedException e) {
            process.descendants().forEach(ProcessHandle::destroyForcibly);
            process.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new IOException("interrupted while running " + command, e);
        }
    }

    private static void copy(final InputStream in, final ByteArrayOutputStream out, final IOException[] failure) {
        byte[] buffer = new byte[8192];
        try {
            int n;
            while ((n = in.read(buffer)) >= 0) {
                synchronized (out) {
                    out.write(buffer, 0, n);
                }
            }
        } catch (IOException e) {
            synchronized (failure) {
                failure[0] = e;
            }
        }
    }
}
