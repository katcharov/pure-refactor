package com.mongodb.tools.refactorops;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

final class GitTestRepo {

    final Path root;

    GitTestRepo(final Path dir) throws Exception {
        this.root = Files.createDirectories(dir).toRealPath();
        GitUtil.git(root, "init", "-q", "-b", "main");
        GitUtil.git(root, "config", "user.name", "Test");
        GitUtil.git(root, "config", "user.email", "test@example.com");
        GitUtil.git(root, "config", "commit.gpgsign", "false");
    }

    void write(final String relative, final String content) throws IOException {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.write(file, content.getBytes(StandardCharsets.UTF_8));
    }

    String read(final String relative) throws IOException {
        return new String(Files.readAllBytes(root.resolve(relative)), StandardCharsets.UTF_8);
    }

    String commitAll(final String message) throws Exception {
        GitUtil.git(root, "add", "-A");
        GitUtil.git(root, "commit", "-q", "--cleanup=verbatim", "-m", message);
        return GitUtil.revParse(root, "HEAD");
    }
}
