package com.mongodb.tools.refactorops.intellij;

import com.mongodb.tools.refactorops.RefactorException;
import com.mongodb.tools.refactorops.json.Json;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * Talks to the headless IntelliJ daemon (intellij-refactor): one JSON line per request over a loopback socket whose
 * port the daemon writes to <cacheDir>/daemon.port.
 */
public final class DaemonClient {

    private static final long STARTUP_TIMEOUT_MS = Long.getLong("refactorops.intellij.startupTimeoutMs", 300_000L);
    private static final int READ_TIMEOUT_MS = Integer.getInteger("refactorops.intellij.readTimeoutMs", 660_000);

    private static final Map<Path, java.nio.channels.FileLock> CLIENT_LOCKS = new java.util.HashMap<>();

    private final Path cacheDir;
    private final Path daemonDir;

    public DaemonClient(final Path cacheDir, final Path daemonDir) {
        this.cacheDir = cacheDir;
        this.daemonDir = daemonDir;
    }

    /**
     * Takes <cacheDir>/client.lock for the rest of this process, or refuses when another process holds it: two
     * refactor-ops runs on one cache directory would share one daemon (a single worker) and one shadow worktree.
     */
    public void lockCacheDir() throws RefactorException {
        synchronized (CLIENT_LOCKS) {
            if (CLIENT_LOCKS.containsKey(cacheDir)) {
                return;
            }
            Path lockFile = cacheDir.resolve("client.lock");
            java.nio.channels.FileLock lock;
            try {
                @SuppressWarnings("resource")
                java.nio.channels.FileChannel channel = java.nio.channels.FileChannel.open(lockFile,
                        java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.WRITE);
                lock = channel.tryLock();
            } catch (IOException e) {
                throw new RefactorException("cannot lock " + lockFile, e);
            }
            if (lock == null) {
                throw new RefactorException("another refactor-ops run is using " + cacheDir + " (its daemon and shadow worktree; "
                        + lockFile + " is locked): wait for it to finish, or give this run its own -Drefactorops.intellij.cacheDir");
            }
            CLIENT_LOCKS.put(cacheDir, lock);
        }
    }

    public Map<String, Object> request(final Map<String, Object> request) throws RefactorException {
        ensureRunning();
        return send(request, READ_TIMEOUT_MS);
    }

    /** Asks a running daemon to halt and waits for its process to end; a no-op when none answers. */
    public boolean shutdown() throws RefactorException {
        lockCacheDir();
        if (ping() == null) {
            refuseIfAliveButSilent();
            return false;
        }
        Optional<ProcessHandle> handle = readPid().flatMap(ProcessHandle::of);
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("op", "shutdown");
        send(request, 30_000);
        if (handle.isPresent()) {
            try {
                handle.get().onExit().get(60, TimeUnit.SECONDS);
            } catch (Exception e) {
                throw new RefactorException("daemon pid " + handle.get().pid() + " did not exit after shutdown", e);
            }
        }
        return true;
    }

    private void ensureRunning() throws RefactorException {
        lockCacheDir();
        Map<String, Object> ping = ping();
        if (ping != null) {
            requireMatchingDaemon(ping);
            return;
        }
        refuseIfAliveButSilent();
        Path gradlew = daemonDir.resolve("gradlew");
        if (!Files.isExecutable(gradlew)) {
            throw new RefactorException("cannot start the IntelliJ daemon: " + gradlew + " is missing (set -Drefactorops.intellij.daemonDir)");
        }
        // A daemon.port left by a daemon that is gone stays until the new daemon replaces it (atomically, once it
        // listens).
        List<String> command = new ArrayList<>();
        command.add(gradlew.toString());
        command.add("runIde");
        command.add("--console=plain");
        command.add("-Ddaemon.cacheDir=" + cacheDir);
        if (IdeaInstall.fromEnvironment(System.getenv()) == null) {
            // IDEA_HOME unset: the one standard install of the engine's build, else a refusal naming what was found.
            command.add("-PideaHome=" + IdeaInstall.discover(Path.of(System.getProperty("user.home")), List.of(Path.of("/")),
                    IntellijEngine.IDE_BUILD));
        }
        Process launcher;
        try {
            launcher = new ProcessBuilder(command).directory(daemonDir.toFile()).redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.appendTo(cacheDir.resolve("daemon.log").toFile()))
                    .redirectInput(ProcessBuilder.Redirect.from(new java.io.File("/dev/null")))
                    .start();
        } catch (IOException e) {
            throw new RefactorException("cannot launch " + command, e);
        }
        System.err.println("started the IntelliJ daemon (" + String.join(" ", command) + "); log: " + cacheDir.resolve("daemon.log"));
        long deadline = System.currentTimeMillis() + STARTUP_TIMEOUT_MS;
        while (System.currentTimeMillis() < deadline) {
            Map<String, Object> started = ping();
            if (started != null) {
                requireMatchingDaemon(started);
                return;
            }
            try {
                // Waits for the launcher to exit (a failed start) or for the poll interval to pass.
                if (launcher.waitFor(500, TimeUnit.MILLISECONDS) && ping() == null) {
                    throw new RefactorException("the IntelliJ daemon launcher exited with " + launcher.exitValue()
                            + " before the daemon answered; see " + cacheDir.resolve("daemon.log"));
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new RefactorException("interrupted while starting the daemon", e);
            }
        }
        throw new RefactorException("the IntelliJ daemon did not answer within " + STARTUP_TIMEOUT_MS + "ms; see "
                + cacheDir.resolve("daemon.log"));
    }

    private Map<String, Object> ping() {
        Path portFile = cacheDir.resolve("daemon.port");
        if (!Files.isRegularFile(portFile)) {
            return null;
        }
        try {
            Map<String, Object> request = new LinkedHashMap<>();
            request.put("op", "ping");
            Map<String, Object> response = send(request, 10_000);
            return "ok".equals(response.get("status")) && "intellij-daemon".equals(response.get("name")) ? response : null;
        } catch (RefactorException e) {
            return null;
        }
    }

    // A daemon of another version (an older build still warm) or on another IDE build would produce bytes this engine
    // version does not stand for: refused, never restarted here.
    private void requireMatchingDaemon(final Map<String, Object> ping) throws RefactorException {
        Object version = ping.get("version");
        Object ideBuild = ping.get("ideBuild");
        if (!IntellijEngine.VERSION.equals(version) || !IntellijEngine.IDE_BUILD.equals(ideBuild)) {
            throw new RefactorException("the running IntelliJ daemon is version " + version + " on " + ideBuild + ", but this refactor-ops is "
                    + IntellijEngine.VERSION + " for " + IntellijEngine.IDE_BUILD + ": run 'refactor-ops stop-daemon' and retry"
                    + (IntellijEngine.IDE_BUILD.equals(ideBuild) || ideBuild == null ? "" : " with IDEA_HOME set to an IntelliJ IDEA "
                    + IntellijEngine.IDE_BUILD + " install"));
        }
    }

    // No daemon answered, but daemon.pid names a live process: the daemon is busy (another process's request) or hung.
    private void refuseIfAliveButSilent() throws RefactorException {
        // A reused pid is not the daemon: where the OS shows the command line, it must name this cache directory.
        Optional<ProcessHandle> handle = readPid().flatMap(ProcessHandle::of).filter(ProcessHandle::isAlive)
                .filter(process -> process.info().commandLine().map(line -> line.contains(cacheDir.toString())).orElse(true));
        if (handle.isPresent() && Files.isRegularFile(cacheDir.resolve("daemon.port"))) {
            throw new RefactorException("the IntelliJ daemon of " + cacheDir + " (pid " + handle.get().pid() + ") runs but does not answer: "
                    + "it is busy with another request or hung. Wait and retry; if it stays silent, end that process (kill "
                    + handle.get().pid() + ") and retry");
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> send(final Map<String, Object> request, final int readTimeoutMs) throws RefactorException {
        int port;
        try {
            port = Integer.parseInt(new String(Files.readAllBytes(cacheDir.resolve("daemon.port")), StandardCharsets.UTF_8).trim());
        } catch (IOException | NumberFormatException e) {
            throw new RefactorException("no daemon port in " + cacheDir, e);
        }
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 5_000);
            socket.setSoTimeout(readTimeoutMs);
            BufferedWriter out = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8));
            out.write(Json.write(request));
            out.write('\n');
            out.flush();
            BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            String line = in.readLine();
            if (line == null) {
                throw new RefactorException("the daemon closed the connection without a response to " + request.get("op"));
            }
            Object response = Json.parse(line);
            if (!(response instanceof Map)) {
                throw new RefactorException("malformed daemon response: " + line);
            }
            return (Map<String, Object>) response;
        } catch (IOException e) {
            throw new RefactorException("daemon request '" + request.get("op") + "' failed: " + e, e);
        }
    }

    private Optional<Long> readPid() {
        try {
            return Optional.of(Long.parseLong(new String(Files.readAllBytes(cacheDir.resolve("daemon.pid")), StandardCharsets.UTF_8).trim()));
        } catch (IOException | NumberFormatException e) {
            return Optional.empty();
        }
    }
}
