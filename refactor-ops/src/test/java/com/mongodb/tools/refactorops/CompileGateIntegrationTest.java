package com.mongodb.tools.refactorops;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CompileGateIntegrationTest {

    @Test
    void theGatedProjectsAreTheInitScriptsReport() {
        assertEquals(Arrays.asList(":app", ":core"), GradleCompileGate.gatedProjects("noise\nREFACTOR_GATE\t:app\nREFACTOR_GATE\t:core\n"));
        assertEquals(Collections.emptyList(), GradleCompileGate.gatedProjects(""));
        assertEquals(Arrays.asList(":core:checkstyleMain"), GradleCompileGate.checks("REFACTOR_GATE\t:core\nREFACTOR_GATE_CHECK\t:core\tcheckstyleMain\n"));
    }

    @Test
    void extraCheckTasksReachTheInitScriptOnlyWhenAsked() throws Exception {
        Path script = Path.of("refactor-gate.init.gradle");
        Path list = Path.of("changed.txt");
        assertTrue(GradleCompileGate.command(Path.of("/w"), script, list).stream().noneMatch(a -> a.startsWith("-PrefactorGateTasks")));
        System.setProperty("refactorops.gateTasks", "checkstyleMain checkstyleTest");
        try {
            assertTrue(GradleCompileGate.command(Path.of("/w"), script, list).contains("-PrefactorGateTasks=checkstyleMain checkstyleTest"));
        } finally {
            System.clearProperty("refactorops.gateTasks");
        }
    }

    @Test
    void aWorktreeWithoutASupportedBuildIsRefused(@TempDir final Path dir) throws Exception {
        GitTestRepo repo = new GitTestRepo(dir);
        repo.write("A.java", "class A {}\n");
        repo.commitAll("init");
        assertDoesNotThrow(() -> CompileGate.check(repo.root));
        repo.write("A.java", "class A { }\n");
        RefactorException e = assertThrows(RefactorException.class, () -> CompileGate.check(repo.root));
        assertTrue(e.getMessage().contains("no supported build"), e.getMessage());
    }

    @Test
    void runsTheWorktreesWrapperWithTheChangedFilesAndFailsLoudly(@TempDir final Path dir) throws Exception {
        GitTestRepo repo = new GitTestRepo(dir);
        repo.write("core/src/main/java/A.java", "class A {}\n");
        repo.commitAll("init");
        repo.write("core/src/main/java/A.java", "class A { }\n");
        Path log = dir.resolve("args.txt");
        Path gradlew = repo.root.resolve("gradlew");
        Files.write(gradlew, ("#!/bin/sh\necho \"$@\" > '" + log + "'\nfor a in \"$@\"; do case \"$a\" in -PrefactorGateFiles=*) "
                + "cat \"${a#-PrefactorGateFiles=}\" >> '" + log + "';; esac; done\nexit 3\n").getBytes(StandardCharsets.UTF_8));
        assertTrue(gradlew.toFile().setExecutable(true));
        RefactorException e = assertThrows(RefactorException.class, () -> CompileGate.check(repo.root));
        assertTrue(e.getMessage().contains("exit 3"), e.getMessage());
        List<String> lines = Files.readAllLines(log, StandardCharsets.UTF_8);
        assertTrue(lines.get(0).startsWith("-q --init-script "), lines.get(0));
        assertTrue(lines.get(0).endsWith(" " + GradleCompileGate.TASK), lines.get(0));
        assertEquals(repo.root.resolve("core/src/main/java/A.java").toAbsolutePath().normalize().toString(), lines.get(1));
    }

    // A real Gradle build (this build's own wrapper, no dependencies to download, a buildSrc): a change in :core gates
    // :core and :app, which depends on it, but not the unrelated :libs:util; a change that breaks :app without touching
    // it fails the gate.
    @Test
    void gatesTheChangedProjectsAndEveryProjectThatDependsOnThem(@TempDir final Path dir) throws Exception {
        Assumptions.assumeTrue(Boolean.getBoolean("refactorops.runSlowIntegrationTests"), "slow test not requested");
        GitTestRepo repo = new GitTestRepo(dir);
        repo.write("settings.gradle", "rootProject.name = 'gate'\ninclude 'core', 'app', 'libs:util'\n");
        repo.write(".gitignore", ".gradle/\nbuild/\n");
        repo.write("core/build.gradle", "plugins { id 'java' }\n");
        repo.write("app/build.gradle", "plugins { id 'java' }\ndependencies { implementation project(':core') }\n");
        repo.write("libs/util/build.gradle", "plugins { id 'java' }\n");
        // A nested build: init scripts are applied to it too, without the command line's project properties.
        repo.write("buildSrc/build.gradle", "plugins { id 'java' }\n");
        repo.write("core/src/main/java/core/Core.java", "package core;\n\npublic class Core {\n    public static int answer() {\n"
                + "        return 42;\n    }\n}\n");
        repo.write("app/src/main/java/app/App.java", "package app;\n\npublic class App {\n    int run() {\n"
                + "        return core.Core.answer();\n    }\n}\n");
        repo.write("libs/util/src/main/java/util/Util.java", "package util;\n\npublic class Util {\n}\n");
        Files.createDirectories(repo.root.resolve("gradle/wrapper"));
        for (String file : Arrays.asList("gradlew", "gradle/wrapper/gradle-wrapper.jar", "gradle/wrapper/gradle-wrapper.properties")) {
            Files.copy(Path.of(file), repo.root.resolve(file), StandardCopyOption.COPY_ATTRIBUTES);
        }
        repo.commitAll("init");

        repo.write("core/src/main/java/core/Core.java", "package core;\n\npublic class Core {\n    public static int answer() {\n"
                + "        return 43;\n    }\n}\n");
        assertEquals(Arrays.asList(":app", ":core"), gated(() -> CompileGate.check(repo.root)));

        repo.write("core/src/main/java/core/Core.java", "package core;\n\npublic class Core {\n    public static int reply() {\n"
                + "        return 42;\n    }\n}\n");
        RefactorException e = assertThrows(RefactorException.class, () -> CompileGate.check(repo.root));
        assertTrue(e.getMessage().contains("App.java"), e.getMessage());
    }

    // Files the ops did not change but mention what they changed (Kotlin or Scala sources the engine cannot resolve)
    // gate their projects as a changed file does, and own no check: :libs:util does not compile at all, and fails the
    // gate only when an additional file of it is named.
    @Test
    void additionalFilesGateTheirProjectsToo(@TempDir final Path dir) throws Exception {
        Assumptions.assumeTrue(Boolean.getBoolean("refactorops.runSlowIntegrationTests"), "slow test not requested");
        GitTestRepo repo = new GitTestRepo(dir);
        repo.write("settings.gradle", "rootProject.name = 'gate'\ninclude 'core', 'libs:util'\n");
        repo.write(".gitignore", ".gradle/\nbuild/\n");
        repo.write("core/build.gradle", "plugins { id 'java' }\n");
        repo.write("libs/util/build.gradle", "plugins { id 'java' }\n");
        repo.write("core/src/main/java/core/Core.java", "package core;\n\npublic class Core {\n}\n");
        repo.write("libs/util/src/main/java/util/Util.java", "package util;\n\npublic class Util {\n    int broken() {\n        return missing;\n    }\n}\n");
        repo.write("libs/util/src/main/kotlin/util/Use.kt", "package util\n\nfun use() = 1\n");
        Files.createDirectories(repo.root.resolve("gradle/wrapper"));
        for (String file : Arrays.asList("gradlew", "gradle/wrapper/gradle-wrapper.jar", "gradle/wrapper/gradle-wrapper.properties")) {
            Files.copy(Path.of(file), repo.root.resolve(file), StandardCopyOption.COPY_ATTRIBUTES);
        }
        repo.commitAll("init");
        repo.write("core/src/main/java/core/Core.java", "package core;\n\npublic class Core {\n    // changed\n}\n");
        assertEquals(Arrays.asList(":core"), gated(() -> CompileGate.check(repo.root)));
        RefactorException e = assertThrows(RefactorException.class,
                () -> CompileGate.check(repo.root, Arrays.asList("libs/util/src/main/kotlin/util/Use.kt")));
        assertTrue(e.getMessage().contains("Util.java"), e.getMessage());
    }

    // The optional checks: a task named in refactorops.gateTasks runs in the projects that own a changed file and have
    // it (:core, not :app, which only depends on it) and fails the gate; nothing runs it unless asked.
    @Test
    void runsTheNamedCheckTasksInTheProjectsOwningAChangedFile(@TempDir final Path dir) throws Exception {
        Assumptions.assumeTrue(Boolean.getBoolean("refactorops.runSlowIntegrationTests"), "slow test not requested");
        GitTestRepo repo = new GitTestRepo(dir);
        repo.write("settings.gradle", "rootProject.name = 'gate'\ninclude 'core', 'app'\n");
        repo.write(".gitignore", ".gradle/\nbuild/\n");
        repo.write("core/build.gradle", "plugins { id 'java' }\ntasks.register('lintCheck') {\n    doLast {\n"
                + "        if (file('src/main/java/core/Core.java').text.contains('TODO')) {\n            throw new GradleException('lint: TODO found')\n"
                + "        }\n    }\n}\n");
        repo.write("app/build.gradle", "plugins { id 'java' }\ndependencies { implementation project(':core') }\n");
        repo.write("core/src/main/java/core/Core.java", "package core;\n\npublic class Core {\n}\n");
        repo.write("app/src/main/java/app/App.java", "package app;\n\npublic class App {\n    core.Core core;\n}\n");
        Files.createDirectories(repo.root.resolve("gradle/wrapper"));
        for (String file : Arrays.asList("gradlew", "gradle/wrapper/gradle-wrapper.jar", "gradle/wrapper/gradle-wrapper.properties")) {
            Files.copy(Path.of(file), repo.root.resolve(file), StandardCopyOption.COPY_ATTRIBUTES);
        }
        repo.commitAll("init");
        repo.write("core/src/main/java/core/Core.java", "package core;\n\npublic class Core {\n    // TODO\n}\n");
        assertDoesNotThrow(() -> CompileGate.check(repo.root));
        System.setProperty("refactorops.gateTasks", "lintCheck");
        try {
            RefactorException e = assertThrows(RefactorException.class, () -> CompileGate.check(repo.root));
            assertTrue(e.getMessage().contains("lint: TODO found"), e.getMessage());
            repo.write("core/src/main/java/core/Core.java", "package core;\n\npublic class Core {\n    // fine\n}\n");
            assertDoesNotThrow(() -> CompileGate.check(repo.root));
        } finally {
            System.clearProperty("refactorops.gateTasks");
        }
    }

    private interface Gate {
        void run() throws RefactorException;
    }

    private static List<String> gated(final Gate gate) throws RefactorException {
        PrintStream original = System.err;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        System.setErr(new PrintStream(captured, true));
        try {
            gate.run();
        } finally {
            System.setErr(original);
        }
        String err = new String(captured.toByteArray(), StandardCharsets.UTF_8);
        original.print(err);
        for (String line : err.split("\n")) {
            if (line.startsWith("compile gate: projects [")) {
                return Arrays.asList(line.substring("compile gate: projects [".length(), line.length() - 1).split(", "));
            }
        }
        throw new AssertionError("no gated projects reported:\n" + err);
    }
}
