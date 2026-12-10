package com.mongodb.tools.refactorops;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** validate, apply and commit. */
public final class RefactorOpsHarness {

    private final RefactorEngine engine;
    private final boolean compile;
    private final PrintStream out;

    public RefactorOpsHarness(final RefactorEngine engine, final boolean compile, final PrintStream out) {
        this.engine = engine;
        this.compile = compile;
        this.out = out;
    }

    /** Returns true on PASS (including the trivial pass of an ordinary commit). */
    public boolean validate(final String rev, final Path repo, final boolean keep) throws RefactorException {
        String sha = GitUtil.revParse(repo, rev);
        CommitMessageFormat.Parsed parsed = CommitMessageFormat.parse(GitUtil.commitMessage(repo, sha));
        RefactorOpsBlock block = parsed.getBlock();
        if (block == null && !parsed.hasPrefix()) {
            out.println("PASS " + sha + " (ordinary commit: no refactor-ops block, no '" + CommitMessageFormat.PREFIX.trim() + "' prefix)");
            return true;
        }
        if (block == null) {
            throw new RefactorException(sha + " has the '" + CommitMessageFormat.PREFIX.trim() + "' prefix but no refactor-ops block");
        }
        if (!parsed.hasPrefix()) {
            throw new RefactorException(sha + " has a refactor-ops block but no '" + CommitMessageFormat.PREFIX.trim() + "' prefix");
        }
        checkEngineMatches(block, false);
        String expectedTree = GitUtil.gitTrimmed(repo, "rev-parse", sha + "^{tree}");
        Path root;
        try {
            Path base = Path.of(System.getProperty("refactorops.worktreeRoot", System.getProperty("java.io.tmpdir")));
            Files.createDirectories(base);
            root = Files.createTempDirectory(base.toRealPath(), "refactor-ops-validate-");
        } catch (IOException e) {
            throw new RefactorException("cannot create a worktree directory", e);
        }
        Path worktree = root.resolve("w");
        GitUtil.git(repo, "worktree", "add", "--detach", worktree.toString(), sha + "^");
        boolean pass = false;
        try {
            engine.adoptRecordedConfig(block.getConfigDigest());
            OpReplayer.replay(engine, block.getOps(), worktree);
            checkEngineMatches(block, true);
            reportUnverifiedGroovy(block.getOps(), engine.unverifiedGroovy());
            if (compile) {
                CompileGate.check(worktree, engine.additionalGateFiles());
            }
            String actualTree = GitUtil.stageAllAndWriteTree(worktree);
            if (actualTree.equals(expectedTree)) {
                out.println("PASS " + sha + " (tree " + actualTree + ")");
                pass = true;
            } else {
                out.println("FAIL " + sha + ": replayed tree " + actualTree + " != recorded tree " + expectedTree);
                out.println(GitUtil.git(worktree, "diff", "--cached", "--stat", sha));
                out.println(GitUtil.git(worktree, "diff", "--cached", sha));
            }
            return pass;
        } finally {
            if (keep) {
                out.println("kept replay worktree " + worktree);
            } else {
                GitUtil.git(repo, "worktree", "remove", "--force", worktree.toString());
                try {
                    Files.deleteIfExists(root);
                } catch (IOException e) {
                    out.println("could not delete " + root + ": " + e);
                }
            }
        }
    }

    // Name and version must match before anything runs.
    void checkEngineMatches(final RefactorOpsBlock block, final boolean afterReplay) throws EngineMismatchException {
        if (!engine.name().equals(block.getEngineName()) || !engine.version().equals(block.getEngineVersion())) {
            throw new EngineMismatchException("commit was recorded with " + block.getEngineName() + "@" + block.getEngineVersion()
                    + " but the local engine is " + engine.name() + "@" + engine.version());
        }
        if (block.getConfigDigest() == null) {
            return;
        }
        String digest = engine.configDigest();
        if (!afterReplay && digest.contains("unresolved")) {
            return;
        }
        if (!block.getConfigDigest().equals(digest)) {
            throw new EngineMismatchException("commit was recorded with engine config\n  " + block.getConfigDigest()
                    + "\nbut the local engine reports\n  " + digest);
        }
    }

    private List<RefactorOp> withUnverifiedGroovy(final List<RefactorOp> ops, final List<List<Object>> perOp) {
        List<RefactorOp> result = new java.util.ArrayList<>();
        for (int i = 0; i < ops.size(); i++) {
            result.add(i < perOp.size() && !perOp.get(i).isEmpty() ? ops.get(i).withUnverifiedGroovy(perOp.get(i)) : ops.get(i));
        }
        int total = 0;
        for (RefactorOp op : result) {
            total += op.getUnverifiedGroovy().size();
        }
        if (total > 0) {
            out.println("note: " + total + " Groovy usage(s) the engine could not verify went into the record as info (unverifiedGroovy); "
                    + "run the tests that use them");
        }
        return result;
    }

    // Info only, no part of the replay check: says so when a replay does not produce the Groovy usages the record holds
    // (the same ones, per op, in the same order).
    private void reportUnverifiedGroovy(final List<RefactorOp> recorded, final List<List<Object>> replayed) {
        for (int i = 0; i < recorded.size(); i++) {
            List<Object> now = i < replayed.size() ? replayed.get(i) : java.util.Collections.emptyList();
            if (!recorded.get(i).getUnverifiedGroovy().equals(now)) {
                out.println("note: op " + i + " (" + recorded.get(i).getOp() + "): the unverified Groovy usages differ from the record: recorded "
                        + recorded.get(i).getUnverifiedGroovy() + ", replay " + now + " (info only, not part of the check)");
            }
        }
    }

    public void apply(final List<RefactorOp> ops, final Path dir) throws RefactorException {
        apply(ops, dir, false);
    }

    /** Applies the ops to dir. */
    public void apply(final List<RefactorOp> ops, final Path dir, final boolean relocate) throws RefactorException {
        Path root = GitUtil.toplevel(dir);
        engine.adoptRecordedConfig(null);
        List<RefactorOp> applied = replayRelocating(ops, dir, relocate);
        if (relocate) {
            out.println("ops as applied (ranges re-located where they moved, each with the text it covers):");
            out.println(toJson(applied));
        }
        if (compile) {
            CompileGate.check(root, engine.additionalGateFiles());
        }
        out.println("applied " + ops.size() + " op(s) with " + engine.name() + "@" + engine.version());
    }

    private List<RefactorOp> replayRelocating(final List<RefactorOp> ops, final Path dir, final boolean relocate) throws RefactorException {
        engine.relocateMovedRanges(relocate);
        try {
            OpReplayer.replay(engine, ops, dir);
        } finally {
            engine.relocateMovedRanges(false);
        }
        List<RefactorOp> applied = engine.lastAppliedOps(ops);
        for (int i = 0; i < ops.size() && i < applied.size(); i++) {
            if (!java.util.Arrays.equals(ops.get(i).getRange(), applied.get(i).getRange())) {
                out.println("re-located op " + i + " (" + ops.get(i).getOp() + "): range " + LineIndex.format(ops.get(i).getRange()) + " -> "
                        + LineIndex.format(applied.get(i).getRange()) + ", by its anchor '" + ops.get(i).getAnchor() + "' and text '"
                        + ops.get(i).getText() + "'");
            }
        }
        return applied;
    }

    private static String toJson(final List<RefactorOp> ops) {
        StringBuilder json = new StringBuilder("[\n");
        for (int i = 0; i < ops.size(); i++) {
            json.append("  ").append(ops.get(i).toJson()).append(i + 1 < ops.size() ? ",\n" : "\n");
        }
        return json.append("]").toString();
    }

    /**
     * Applies the ops to the clean tree at repo, independently replays them from HEAD in a throwaway worktree, and
     * commits only if both trees match.
     */
    public String commit(final List<RefactorOp> ops, final String subject, final String body, final Path repo) throws RefactorException {
        return commit(ops, subject, body, repo, false);
    }

    /**
     * commit(List, String, String, Path); every op is recorded with the text its range covers, and with relocate an op
     * whose range no longer covers its text is re-located by its anchor and text first and recorded with the range it
     * ran on.
     */
    public String commit(final List<RefactorOp> ops, final String subject, final String body, final Path repo, final boolean relocate)
            throws RefactorException {
        if (body != null && body.lines().anyMatch(line -> line.trim().startsWith("```refactor-ops"))) {
            throw new RefactorException("the commit body contains a ```refactor-ops fence; the message would have two blocks: "
                    + "quote it differently");
        }
        Path root = GitUtil.toplevel(repo);
        if (!GitUtil.isClean(root)) {
            String dirty = GitUtil.gitTrimmed(root, "status", "--porcelain", "--untracked-files=all");
            String[] lines = dirty.split("\n");
            throw new RefactorException("commit needs a clean working tree at " + root + " (commit, stash or remove these first):\n"
                    + String.join("\n", java.util.Arrays.asList(lines).subList(0, Math.min(lines.length, 20)))
                    + (lines.length > 20 ? "\n... and " + (lines.length - 20) + " more" : ""));
        }
        engine.adoptRecordedConfig(null);
        List<RefactorOp> applied = replayRelocating(ops, root, relocate);
        if (compile) {
            CompileGate.check(root, engine.additionalGateFiles());
        }
        String appliedTree = GitUtil.stageAllAndWriteTree(root);
        List<RefactorOp> recordedOps = withUnverifiedGroovy(applied, engine.unverifiedGroovy());
        RefactorOpsBlock block = new RefactorOpsBlock(RefactorOpsBlock.CURRENT_FORMAT_VERSION, engine.name(), engine.version(),
                engine.configDigest(), recordedOps);
        String message = CommitMessageFormat.format(subject, body, block);
        Path tmp;
        try {
            Path base = Path.of(System.getProperty("refactorops.worktreeRoot", System.getProperty("java.io.tmpdir")));
            Files.createDirectories(base);
            tmp = Files.createTempDirectory(base.toRealPath(), "refactor-ops-commit-");
        } catch (IOException e) {
            throw new RefactorException("cannot create a worktree directory", e);
        }
        Path worktree = tmp.resolve("w");
        GitUtil.git(root, "worktree", "add", "--detach", worktree.toString(), "HEAD");
        String replayedTree;
        try {
            OpReplayer.replay(engine, recordedOps, worktree);
            replayedTree = GitUtil.stageAllAndWriteTree(worktree);
            reportUnverifiedGroovy(recordedOps, engine.unverifiedGroovy());
        } finally {
            GitUtil.git(root, "worktree", "remove", "--force", worktree.toString());
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException e) {
                out.println("could not delete " + tmp + ": " + e);
            }
        }
        if (!replayedTree.equals(appliedTree)) {
            throw new RefactorException("the independent replay produced tree " + replayedTree + " but the applied edits are "
                    + appliedTree + "; NOT committing (the applied edits are left staged in " + root + ")");
        }
        Path messageFile;
        try {
            messageFile = Files.createTempFile("refactor-ops-message-", ".txt");
            Files.write(messageFile, message.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new RefactorException("cannot write the commit message", e);
        }
        try {
            GitUtil.git(root, "commit", "--cleanup=verbatim", "-F", messageFile.toString());
        } finally {
            try {
                Files.deleteIfExists(messageFile);
            } catch (IOException e) {
                out.println("could not delete " + messageFile + ": " + e);
            }
        }
        String sha = GitUtil.revParse(root, "HEAD");
        out.println("committed " + sha + " (tree " + appliedTree + ")");
        return sha;
    }
}
