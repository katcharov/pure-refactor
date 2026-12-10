package com.mongodb.tools.refactorops.intellij;

import com.mongodb.tools.refactorops.GitUtil;
import com.mongodb.tools.refactorops.RefactorException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.List;

/**
 * The detached git worktree (<cacheDir>/shadow) the daemon actually operates on: IntelliJ never runs against the
 * directory the caller points at.
 */
public final class ShadowWorktree {

    private final Path cacheDir;
    private final Path dir;

    public ShadowWorktree(final Path cacheDir) {
        this.cacheDir = cacheDir;
        this.dir = cacheDir.resolve("shadow");
    }

    public Path dir() {
        return dir;
    }

    /** Brings the shadow to repoRoot's HEAD commit, clean, and returns its real path. */
    public Path ensureSynced(final Path repoRoot) throws RefactorException {
        String sha = GitUtil.gitTrimmed(repoRoot, "rev-parse", "HEAD");
        if (!Files.exists(dir)) {
            GitUtil.git(repoRoot, "worktree", "add", "--detach", dir.toString(), sha);
        } else {
            String shadowCommon;
            try {
                shadowCommon = GitUtil.commonDir(dir);
            } catch (RefactorException e) {
                throw new RefactorException("the shadow worktree " + dir + " is not a usable git worktree (was its repository "
                        + "deleted?); remove it or use another -Drefactorops.intellij.cacheDir", e);
            }
            String repoCommon = GitUtil.commonDir(repoRoot);
            if (!shadowCommon.equals(repoCommon)) {
                throw new RefactorException("the shadow worktree " + dir + " belongs to another repository (" + shadowCommon
                        + ", not " + repoCommon + "); remove it (git worktree remove) or use another -Drefactorops.intellij.cacheDir");
            }
            GitUtil.git(dir, "checkout", "--quiet", "--detach", "--force", sha);
            GitUtil.git(dir, "reset", "--quiet", "--hard", sha);
            GitUtil.git(dir, "clean", "-q", "-fdx");
        }
        String actual = GitUtil.gitTrimmed(dir, "rev-parse", "HEAD");
        if (!actual.equals(sha) || !GitUtil.isClean(dir)) {
            throw new RefactorException("the shadow worktree " + dir + " is not clean at " + sha + " after syncing");
        }
        try {
            Files.write(cacheDir.resolve("shadow.sha"), sha.getBytes(StandardCharsets.UTF_8));
            return dir.toRealPath();
        } catch (IOException e) {
            throw new RefactorException("cannot record the shadow's commit", e);
        }
    }

    /**
     * Mirrors the caller's uncommitted source changes (Java, Groovy, Kotlin, Scala) into the shadow: modified and
     * untracked files are copied, deleted ones deleted, a staged rename both (so an op never sees, nor copies back, a
     * file the caller deleted).
     */
    public void mirrorInChangedSourceFiles(final Path repoRoot) throws RefactorException {
        String status = GitUtil.git(repoRoot, "status", "--porcelain", "-z", "--untracked-files=all");
        List<String> entries = Arrays.asList(status.split("\0"));
        for (int i = 0; i < entries.size(); i++) {
            String entry = entries.get(i);
            if (entry.length() < 4) {
                continue;
            }
            String code = entry.substring(0, 2);
            String path = entry.substring(3);
            if (code.contains("R") || code.contains("C")) {
                // -z: a rename or copy is followed by its source path as an entry of its own.
                String source = i + 1 < entries.size() ? entries.get(++i) : null;
                if (code.contains("R") && source != null && isSource(source)) {
                    deleteInShadowIfGone(repoRoot, source);
                }
            }
            if (!isSource(path)) {
                continue;
            }
            if (code.contains("D")) {
                deleteInShadowIfGone(repoRoot, path);
            } else {
                copyIfDifferent(repoRoot.resolve(path), dir.resolve(path));
            }
        }
    }

    private void deleteInShadowIfGone(final Path repoRoot, final String path) throws RefactorException {
        if (Files.exists(repoRoot.resolve(path))) {
            return;
        }
        try {
            Files.deleteIfExists(dir.resolve(path));
        } catch (IOException e) {
            throw new RefactorException("cannot delete " + dir.resolve(path) + " in the shadow", e);
        }
    }

    private static final java.util.Set<String> SOURCE_EXTENSIONS = java.util.Set.of(".java", ".groovy", ".gvy", ".gy", ".gsh", ".kt", ".scala", ".sc");

    private static boolean isSource(final String path) {
        return SOURCE_EXTENSIONS.stream().anyMatch(path::endsWith);
    }

    public void mirrorOut(final String relativePath, final Path repoRoot) throws RefactorException {
        copyIfDifferent(dir.resolve(relativePath), repoRoot.resolve(relativePath));
    }

    /**
     * Removes from the caller's tree a file an op deleted in the shadow (a top-level class's file after Safe Delete).
     */
    public void mirrorOutDeletion(final String relativePath, final Path repoRoot) throws RefactorException {
        try {
            Files.deleteIfExists(repoRoot.resolve(relativePath));
        } catch (IOException e) {
            throw new RefactorException("cannot delete " + repoRoot.resolve(relativePath), e);
        }
    }

    static void copyIfDifferent(final Path from, final Path to) throws RefactorException {
        try {
            if (!Files.isRegularFile(from)) {
                return;
            }
            if (Files.isRegularFile(to) && Arrays.equals(Files.readAllBytes(from), Files.readAllBytes(to))) {
                return;
            }
            Files.createDirectories(to.getParent());
            Files.copy(from, to, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new RefactorException("cannot copy " + from + " to " + to, e);
        }
    }
}
