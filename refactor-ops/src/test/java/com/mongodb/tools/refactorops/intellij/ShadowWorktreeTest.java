package com.mongodb.tools.refactorops.intellij;

import com.mongodb.tools.refactorops.GitUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ShadowWorktreeTest {

    @TempDir
    Path tempDir;

    @Test
    void mirrorsEditsDeletionsAndRenames() throws Exception {
        Path repo = Files.createDirectories(tempDir.resolve("repo")).toRealPath();
        GitUtil.git(repo, "init", "-q", "-b", "main");
        GitUtil.git(repo, "config", "user.name", "Test");
        GitUtil.git(repo, "config", "user.email", "test@example.com");
        GitUtil.git(repo, "config", "commit.gpgsign", "false");
        for (String name : new String[] {"Edited", "Deleted", "Renamed"}) {
            write(repo.resolve("src/" + name + ".java"), "class " + name + " {}\n");
        }
        GitUtil.git(repo, "add", "-A");
        GitUtil.git(repo, "commit", "-q", "-m", "base");
        ShadowWorktree shadow = new ShadowWorktree(Files.createDirectories(tempDir.resolve("cache")).toRealPath());
        Path dir = shadow.ensureSynced(repo);

        write(repo.resolve("src/Edited.java"), "class Edited { int x; }\n");
        write(repo.resolve("src/Added.java"), "class Added {}\n");
        Files.delete(repo.resolve("src/Deleted.java"));
        GitUtil.git(repo, "mv", "src/Renamed.java", "src/Moved.java");
        shadow.mirrorInChangedSourceFiles(repo);

        assertEquals("class Edited { int x; }\n", read(dir.resolve("src/Edited.java")));
        assertTrue(Files.isRegularFile(dir.resolve("src/Added.java")));
        assertFalse(Files.exists(dir.resolve("src/Deleted.java")), "a file the caller deleted is gone from the shadow");
        assertFalse(Files.exists(dir.resolve("src/Renamed.java")), "a rename's source is gone");
        assertTrue(Files.isRegularFile(dir.resolve("src/Moved.java")), "a rename's target is there");
    }

    private static void write(final Path file, final String content) throws Exception {
        Files.createDirectories(file.getParent());
        Files.write(file, content.getBytes(StandardCharsets.UTF_8));
    }

    private static String read(final Path file) throws Exception {
        return new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
    }
}
