package com.mongodb.tools.refactorops;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Independent of any engine's opinion of its work: builds what the ops changed, and everything that depends on it,
 * with the worktree's own build.
 */
public final class CompileGate {

    private CompileGate() {
    }

    public static void check(final Path worktree) throws RefactorException {
        check(worktree, List.of());
    }

    /**
     * As check(Path), also compiling the build projects that own additionalFiles (repo-relative; see
     * RefactorEngine.additionalGateFiles): files the ops did not change, whose project must still compile.
     */
    public static void check(final Path worktree, final List<String> additionalFiles) throws RefactorException {
        List<String> changed = changedFiles(worktree);
        if (changed.isEmpty()) {
            return;
        }
        if (Files.isRegularFile(worktree.resolve("gradlew"))) {
            GradleCompileGate.check(worktree, changed, additionalFiles);
            return;
        }
        throw new RefactorException("compile gate: no supported build at " + worktree + " (supported: Gradle, through the "
                + "repo's own ./gradlew); --no-compile skips the gate");
    }

    static List<String> changedFiles(final Path worktree) throws RefactorException {
        List<String> files = new ArrayList<>();
        for (String output : Arrays.asList(
                GitUtil.git(worktree, "diff", "--name-only", "--no-renames", "-z", "HEAD"),
                GitUtil.git(worktree, "ls-files", "--others", "--exclude-standard", "-z"))) {
            for (String file : output.split("\0")) {
                if (!file.isEmpty()) {
                    files.add(file);
                }
            }
        }
        return files;
    }
}
