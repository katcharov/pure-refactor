package com.mongodb.tools.refactorops.intellij;

import com.mongodb.tools.refactorops.CommitMessageFormat;
import com.mongodb.tools.refactorops.GitUtil;
import com.mongodb.tools.refactorops.RefactorOp;
import com.mongodb.tools.refactorops.RefactorOpsBlock;
import com.mongodb.tools.refactorops.RefactorOpsHarness;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

// Boots a real daemon against a minimal single-project Gradle Java build with no dependencies (so nothing beyond the
// Gradle distribution is downloaded): records a rename plus an extract_method with commit (compile gate on), then
// validates the new commit with a fresh engine.
class IntellijEngineIntegrationTest {

    private static final String GREETER = "package org.example.internal;\n"
            + "\n"
            + "public class Greeter {\n"
            + "\n"
            + "    public String greet(final String name) {\n"
            + "        String trimmed = name.trim();\n"
            + "        return \"Hello, \" + trimmed + \"!\";\n"
            + "    }\n"
            + "}\n";

    private static final String OPS = "["
            + "{\"op\":\"rename\",\"file\":\"src/main/java/org/example/internal/Greeter.java\",\"anchor\":\"Greeter#greet(String)\","
            + "\"range\":[5,19,5,23],\"newName\":\"welcome\"},"
            + "{\"op\":\"extract_method\",\"file\":\"src/main/java/org/example/internal/Greeter.java\",\"anchor\":\"Greeter#welcome(String)\","
            + "\"range\":[7,16,7,40],\"name\":\"format\"}]";

    @Test
    void recordsAndValidatesOnAMinimalGradleProject(@TempDir final Path dir) throws Exception {
        Assumptions.assumeTrue(Boolean.getBoolean("refactorops.runSlowIntegrationTests"), "slow test not requested");
        Path daemonDir = Path.of("../intellij-refactor").toAbsolutePath().normalize();
        Assumptions.assumeTrue(Files.isExecutable(daemonDir.resolve("gradlew")), "no ../intellij-refactor/gradlew");
        Path caches = Files.createDirectories(Path.of(System.getProperty("refactorops.intellij.cacheDirForTest",
                "build/intellij-test-cache")));
        Path cache = Files.createTempDirectory(caches.toAbsolutePath(), "run-");
        Path repo = sampleProject(dir.resolve("sample"));
        PrintStream out = new PrintStream(System.out, true);

        IntellijEngine engine = new IntellijEngine(cache, daemonDir);
        engine.stopDaemon();
        try {
            List<RefactorOp> ops = RefactorOp.listFromJson(OPS);
            String sha = new RefactorOpsHarness(engine, true, out).commit(ops, "Extract the greeting's format", null, repo);
            String greeter = new String(Files.readAllBytes(repo.resolve("src/main/java/org/example/internal/Greeter.java")),
                    StandardCharsets.UTF_8);
            assertTrue(greeter.contains("public String welcome(final String name) {"), greeter);
            assertTrue(greeter.contains("return format(trimmed);"), greeter);
            assertTrue(greeter.contains(" String format(String trimmed) {"), greeter);

            RefactorOpsBlock block = CommitMessageFormat.parse(GitUtil.commitMessage(repo, sha)).getBlock();
            assertEquals("intellij", block.getEngineName());
            assertTrue(block.getConfigDigest().startsWith("model=static;lang=JDK_"), block.getConfigDigest());
            assertTrue(block.getConfigDigest().matches(".*;unnecessary-return=inspection-fix;rparen-after-delete=join-lines;lambda-scope=interior;block-blank-lines=formatter-skip-empty;realign-after-delete=formatter;foreign-overriders=kotlin;groovy-layout=on;conditional-to-if=braces;inline-static-imports=source;jdk=JDK_[0-9_]+;classpath=e3b0c44298fc1c14"),
                    "the project JDK is stated: " + block.getConfigDigest());
            assertTrue(block.getConfigDigest().replaceFirst(";jdk=JDK_[0-9_]+;", ";").endsWith(";nullable=org.example.lang.Nullable;notnull=org.example.lang.NonNull;"
                    + "extract-annotations=off;"
                    + "method-parameters-wrap=code-style;lparen-newline=code-style;imports=unused-in-changed-files;code-style=op-file;constants=jls-15.29;inline-parameter=handler;non-java=ide-rewrite;kotlin-roots=on;api-guard=internal-packages;produced-style=inspection-fixes;groovy-unverified=info;unnecessary-return=inspection-fix;rparen-after-delete=join-lines;lambda-scope=interior;block-blank-lines=formatter-skip-empty;realign-after-delete=formatter;foreign-overriders=kotlin;groovy-layout=on;conditional-to-if=braces;inline-static-imports=source;classpath=e3b0c44298fc1c14"), block.getConfigDigest());

            IntellijEngine fresh = new IntellijEngine(cache, daemonDir);
            assertTrue(new RefactorOpsHarness(fresh, true, out).validate(sha, repo, false));
        } finally {
            engine.stopDaemon();
        }
    }

    // A record can be made without the compile gate (commit --no-compile, the harness' compile=false), the fast way to
    // replay many commits when compile and checkstyle run at the tip; the record is the same, and validate still
    // compiles by default.
    @Test
    void aRecordMadeWithoutTheCompileGateStillValidatesWithIt(@TempDir final Path dir) throws Exception {
        Assumptions.assumeTrue(Boolean.getBoolean("refactorops.runSlowIntegrationTests"), "slow test not requested");
        Path daemonDir = Path.of("../intellij-refactor").toAbsolutePath().normalize();
        Assumptions.assumeTrue(Files.isExecutable(daemonDir.resolve("gradlew")), "no ../intellij-refactor/gradlew");
        Path caches = Files.createDirectories(Path.of(System.getProperty("refactorops.intellij.cacheDirForTest",
                "build/intellij-test-cache")));
        Path cache = Files.createTempDirectory(caches.toAbsolutePath(), "run-");
        Path repo = sampleProject(dir.resolve("sample"));
        java.io.ByteArrayOutputStream captured = new java.io.ByteArrayOutputStream();
        PrintStream out = new PrintStream(captured, true);

        IntellijEngine engine = new IntellijEngine(cache, daemonDir);
        engine.stopDaemon();
        try {
            String sha = new RefactorOpsHarness(engine, false, out).commit(RefactorOp.listFromJson(OPS), "Extract the greeting's format",
                    null, repo);
            assertTrue(captured.toString().contains("committed " + sha), captured.toString());
            RefactorOpsBlock block = CommitMessageFormat.parse(GitUtil.commitMessage(repo, sha)).getBlock();
            assertEquals(2, block.getOps().size());

            captured.reset();
            assertTrue(new RefactorOpsHarness(new IntellijEngine(cache, daemonDir), true, out).validate(sha, repo, false), captured.toString());
        } finally {
            engine.stopDaemon();
        }
    }

    private static Path sampleProject(final Path dir) throws Exception {
        Path root = Files.createDirectories(dir).toRealPath();
        write(root.resolve("settings.gradle"), "rootProject.name = 'sample'\n");
        write(root.resolve("build.gradle"), "plugins {\n    id 'java'\n}\n");
        write(root.resolve(".gitignore"), ".gradle/\nbuild/\n");
        // root = true: without it IntelliJ also applies any .editorconfig above the shadow worktree (e.g. that of a
        // checkout this tool sits inside), and the generated code would depend on where the test runs.
        write(root.resolve(".editorconfig"), "root = true\n");
        write(root.resolve("src/main/java/org/example/internal/Greeter.java"), GREETER);
        write(root.resolve("src/main/java/javax/annotation/meta/When.java"),
                "package javax.annotation.meta;\n\npublic enum When { ALWAYS, UNKNOWN, MAYBE, NEVER }\n");
        write(root.resolve("src/main/java/javax/annotation/meta/TypeQualifierNickname.java"),
                "package javax.annotation.meta;\n\npublic @interface TypeQualifierNickname {\n}\n");
        write(root.resolve("src/main/java/javax/annotation/Nonnull.java"), "package javax.annotation;\n\n"
                + "import javax.annotation.meta.When;\n\npublic @interface Nonnull {\n    When when() default When.ALWAYS;\n}\n");
        write(root.resolve("src/main/java/org/example/lang/Nullable.java"), "package org.example.lang;\n\n"
                + "import javax.annotation.Nonnull;\nimport javax.annotation.meta.TypeQualifierNickname;\nimport javax.annotation.meta.When;\n\n"
                + "@Nonnull(when = When.MAYBE)\n@TypeQualifierNickname\npublic @interface Nullable {\n}\n");
        write(root.resolve("src/main/java/org/example/lang/NonNull.java"), "package org.example.lang;\n\n"
                + "import javax.annotation.Nonnull;\nimport javax.annotation.meta.TypeQualifierNickname;\n\n"
                + "@Nonnull\n@TypeQualifierNickname\npublic @interface NonNull {\n}\n");
        Files.createDirectories(root.resolve("gradle/wrapper"));
        for (String file : List.of("gradlew", "gradle/wrapper/gradle-wrapper.jar", "gradle/wrapper/gradle-wrapper.properties")) {
            Files.copy(Path.of(file), root.resolve(file), StandardCopyOption.COPY_ATTRIBUTES);
        }
        GitUtil.git(root, "init", "-q", "-b", "main");
        GitUtil.git(root, "config", "user.name", "Test");
        GitUtil.git(root, "config", "user.email", "test@example.com");
        GitUtil.git(root, "config", "commit.gpgsign", "false");
        GitUtil.git(root, "add", "-A");
        GitUtil.git(root, "commit", "-q", "-m", "Add Greeter");
        return root;
    }

    private static void write(final Path file, final String content) throws Exception {
        Files.createDirectories(file.getParent());
        Files.write(file, content.getBytes(StandardCharsets.UTF_8));
    }
}
