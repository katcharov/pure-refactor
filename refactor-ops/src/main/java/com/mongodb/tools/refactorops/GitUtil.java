package com.mongodb.tools.refactorops;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Thin wrappers around the git CLI; every failure is a RefactorException. */
public final class GitUtil {

    private GitUtil() {
    }

    public static String git(final Path cwd, final String... args) throws RefactorException {
        List<String> command = new ArrayList<>();
        command.add("git");
        command.addAll(Arrays.asList(args));
        ProcessRunner.Result result;
        try {
            result = ProcessRunner.run(cwd, null, command);
        } catch (IOException e) {
            throw new RefactorException("failed to run " + String.join(" ", command) + " in " + cwd, e);
        }
        if (!result.ok()) {
            throw new RefactorException(String.join(" ", command) + " failed in " + cwd + " (exit " + result.exitCode + "): "
                    + result.stderr.trim() + (result.stdout.isEmpty() ? "" : "\n" + result.stdout.trim()));
        }
        return result.stdout;
    }

    public static String gitTrimmed(final Path cwd, final String... args) throws RefactorException {
        return git(cwd, args).trim();
    }

    public static Path toplevel(final Path dir) throws RefactorException {
        return Path.of(gitTrimmed(dir, "rev-parse", "--show-toplevel"));
    }

    public static String commonDir(final Path dir) throws RefactorException {
        return gitTrimmed(dir, "rev-parse", "--path-format=absolute", "--git-common-dir");
    }

    public static String revParse(final Path dir, final String rev) throws RefactorException {
        return gitTrimmed(dir, "rev-parse", "--verify", "--quiet", rev + "^{commit}");
    }

    public static String commitMessage(final Path dir, final String rev) throws RefactorException {
        return git(dir, "log", "-1", "--format=%B", rev);
    }

    public static boolean isClean(final Path dir) throws RefactorException {
        return gitTrimmed(dir, "status", "--porcelain", "--untracked-files=all").isEmpty();
    }

    /** The tree the working directory would commit: stages everything (git add -A) and writes it. */
    public static String stageAllAndWriteTree(final Path dir) throws RefactorException {
        git(dir, "add", "-A");
        return gitTrimmed(dir, "write-tree");
    }
}
