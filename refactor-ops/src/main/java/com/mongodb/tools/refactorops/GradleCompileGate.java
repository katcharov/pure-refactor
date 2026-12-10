package com.mongodb.tools.refactorops;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

// The compile gate of a Gradle build: one run of the worktree's own wrapper with refactor-gate.init.gradle, which finds
// the projects owning the changed files and every project that depends on them (from the build's own project
// dependencies) and compiles all their source sets.
final class GradleCompileGate {

    static final String INIT_SCRIPT = "refactor-gate.init.gradle";
    static final String TASK = "refactorCompileGate";
    private static final String GATED = "REFACTOR_GATE\t";
    private static final String CHECKED = "REFACTOR_GATE_CHECK\t";

    private GradleCompileGate() {
    }

    static void check(final Path worktree, final List<String> changedFiles) throws RefactorException {
        check(worktree, changedFiles, List.of());
    }

    static void check(final Path worktree, final List<String> changedFiles, final List<String> additionalFiles) throws RefactorException {
        Path dir;
        try {
            dir = Files.createTempDirectory("refactor-ops-gate-");
        } catch (IOException e) {
            throw new RefactorException("compile gate: cannot create a temporary directory", e);
        }
        try {
            Path script = dir.resolve(INIT_SCRIPT);
            Path list = dir.resolve("changed-files.txt");
            Path additional = dir.resolve("additional-files.txt");
            try (InputStream in = GradleCompileGate.class.getResourceAsStream("/" + INIT_SCRIPT)) {
                if (in == null) {
                    throw new RefactorException("compile gate: missing resource " + INIT_SCRIPT);
                }
                Files.copy(in, script, StandardCopyOption.REPLACE_EXISTING);
                List<String> absolute = new ArrayList<>();
                for (String file : changedFiles) {
                    absolute.add(worktree.resolve(file).toAbsolutePath().normalize().toString());
                }
                Files.write(list, absolute, StandardCharsets.UTF_8);
                List<String> extra = new ArrayList<>();
                for (String file : additionalFiles) {
                    extra.add(worktree.resolve(file).toAbsolutePath().normalize().toString());
                }
                Files.write(additional, extra, StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new RefactorException("compile gate: cannot write " + dir, e);
            }
            List<String> command = command(worktree, script, list, additional);
            System.err.println("compile gate: " + String.join(" ", command));
            ProcessRunner.Result result;
            try {
                result = ProcessRunner.run(worktree, null, command);
            } catch (IOException e) {
                throw new RefactorException("compile gate could not run " + command, e);
            }
            List<String> gated = gatedProjects(result.stdout);
            System.err.println("compile gate: " + (gated.isEmpty() ? "no project holds a changed file" : "projects " + gated));
            List<String> checks = checks(result.stdout);
            if (!checks.isEmpty()) {
                System.err.println("compile gate: checks " + checks);
            }
            if (!result.ok()) {
                throw new RefactorException("compile gate FAILED (exit " + result.exitCode + "):\n" + result.stdout + result.stderr);
            }
        } finally {
            deleteQuietly(dir.resolve(INIT_SCRIPT));
            deleteQuietly(dir.resolve("changed-files.txt"));
            deleteQuietly(dir.resolve("additional-files.txt"));
            deleteQuietly(dir);
        }
    }

    static List<String> command(final Path worktree, final Path script, final Path list) {
        return command(worktree, script, list, null);
    }

    static List<String> command(final Path worktree, final Path script, final Path list, final Path additional) {
        List<String> command = new ArrayList<>(Arrays.asList(worktree.resolve("gradlew").toString(), "-q",
                "--init-script", script.toString(), "-PrefactorGateFiles=" + list));
        if (additional != null) {
            command.add("-PrefactorGateAdditionalFiles=" + additional);
        }
        command.add(TASK);
        String tasks = System.getProperty("refactorops.gateTasks", "").trim();
        if (!tasks.isEmpty()) {
            command.add("-PrefactorGateTasks=" + tasks);
        }
        String extra = System.getProperty("refactorops.gradleArgs", "").trim();
        if (!extra.isEmpty()) {
            command.addAll(Arrays.asList(extra.split("\\s+")));
        }
        return command;
    }

    static List<String> gatedProjects(final String stdout) {
        List<String> projects = new ArrayList<>();
        for (String line : stdout.split("\n")) {
            if (line.startsWith(GATED)) {
                projects.add(line.substring(GATED.length()).trim());
            }
        }
        return projects;
    }

    static List<String> checks(final String stdout) {
        List<String> checks = new ArrayList<>();
        for (String line : stdout.split("\n")) {
            if (line.startsWith(CHECKED)) {
                String[] parts = line.substring(CHECKED.length()).trim().split("\t");
                if (parts.length == 2) {
                    checks.add(parts[0] + ":" + parts[1]);
                }
            }
        }
        return checks;
    }

    private static void deleteQuietly(final Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            System.err.println("could not delete " + path + ": " + e);
        }
    }
}
