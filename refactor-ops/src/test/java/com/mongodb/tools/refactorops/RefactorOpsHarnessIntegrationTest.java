package com.mongodb.tools.refactorops;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RefactorOpsHarnessIntegrationTest {

    private static final String OPS = "[{\"op\":\"rename\",\"file\":\"src/Greeter.java\",\"anchor\":\"Greeter#oldName()\","
            + "\"range\":[3,19,3,25],\"newName\":\"newName\"}]";

    private final ByteArrayOutputStream output = new ByteArrayOutputStream();

    private RefactorOpsHarness harness(final RefactorEngine engine) {
        return new RefactorOpsHarness(engine, false, new PrintStream(output, true));
    }

    private GitTestRepo repoWithGreeter(final Path dir) throws Exception {
        System.setProperty("refactorops.worktreeRoot", dir.resolve("worktrees").toString());
        GitTestRepo repo = new GitTestRepo(dir.resolve("repo"));
        repo.write("src/Greeter.java", EchoEngineAnchorResolutionTest.GREETER);
        repo.commitAll("Add Greeter");
        return repo;
    }

    @Test
    void commitThenValidatePasses(@TempDir final Path dir) throws Exception {
        GitTestRepo repo = repoWithGreeter(dir);
        String sha = harness(new EchoEngine()).commit(RefactorOp.listFromJson(OPS), "Rename oldName to newName", null, repo.root);
        String message = GitUtil.commitMessage(repo.root, sha);
        assertTrue(message.startsWith("PureRefactor: Rename oldName to newName\n\nRefactor-Ops-Version: 1\nRefactor-Engine: echo@1\n"));
        assertTrue(repo.read("src/Greeter.java").contains("public String newName()"));
        assertTrue(harness(new EchoEngine()).validate(sha, repo.root, false));
        assertTrue(output.toString(StandardCharsets.UTF_8.name()).contains("PASS " + sha));
        assertEquals(1, GitUtil.gitTrimmed(repo.root, "worktree", "list").split("\n").length, "replay worktrees are removed");
    }

    @Test
    void validateFailsWhenTheCommitContainsMoreThanTheOps(@TempDir final Path dir) throws Exception {
        GitTestRepo repo = repoWithGreeter(dir);
        List<RefactorOp> ops = RefactorOp.listFromJson(OPS);
        new EchoEngine().apply(ops.get(0), repo.root);
        repo.write("src/Greeter.java", repo.read("src/Greeter.java").replace("\"hi\"", "\"hello\""));
        RefactorOpsBlock block = new RefactorOpsBlock(1, "echo", "1", "literal", ops);
        String sha = repo.commitAll(CommitMessageFormat.format("Rename", null, block));
        assertFalse(harness(new EchoEngine()).validate(sha, repo.root, false));
        assertTrue(output.toString(StandardCharsets.UTF_8.name()).contains("FAIL " + sha));
    }

    @Test
    void ordinaryCommitPassesAndHalfClaimsFail(@TempDir final Path dir) throws Exception {
        GitTestRepo repo = repoWithGreeter(dir);
        assertTrue(harness(new EchoEngine()).validate("HEAD", repo.root, false));
        repo.write("a.txt", "a");
        String prefixOnly = repo.commitAll("PureRefactor: no block\n");
        assertThrows(RefactorException.class, () -> harness(new EchoEngine()).validate(prefixOnly, repo.root, false));
    }

    @Test
    void engineMismatchIsRefused(@TempDir final Path dir) throws Exception {
        GitTestRepo repo = repoWithGreeter(dir);
        List<RefactorOp> ops = RefactorOp.listFromJson(OPS);
        new EchoEngine().apply(ops.get(0), repo.root);
        String sha = repo.commitAll(CommitMessageFormat.format("Rename", null, new RefactorOpsBlock(1, "echo", "2", "literal", ops)));
        assertThrows(EngineMismatchException.class, () -> harness(new EchoEngine()).validate(sha, repo.root, false));
    }

    @Test
    void silentNoOpIsAFailure(@TempDir final Path dir) throws Exception {
        GitTestRepo repo = repoWithGreeter(dir);
        assertThrows(NoOpFailureException.class, () -> harness(new SilentNoOpTestEngine()).apply(RefactorOp.listFromJson(OPS), repo.root));
    }

    @Test
    void anchorThatDoesNotContainTheRangeIsAMismatch(@TempDir final Path dir) throws Exception {
        GitTestRepo repo = repoWithGreeter(dir);
        String ops = OPS.replace("Greeter#oldName()", "Greeter#other(int,String)");
        assertThrows(AnchorMismatchException.class, () -> harness(new EchoEngine()).apply(RefactorOp.listFromJson(ops), repo.root));
    }
}
