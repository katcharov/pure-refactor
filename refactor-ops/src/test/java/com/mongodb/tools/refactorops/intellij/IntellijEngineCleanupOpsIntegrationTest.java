package com.mongodb.tools.refactorops.intellij;

import com.mongodb.tools.refactorops.GitUtil;
import com.mongodb.tools.refactorops.RefactorException;
import com.mongodb.tools.refactorops.RefactorOp;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IntellijEngineCleanupOpsIntegrationTest {

    private static final String DIR = "src/main/java/org/example/";

    private static Path repo;
    private static IntellijEngine engine;

    @TempDir
    static Path tempDir;

    @BeforeAll
    static void boot() throws Exception {
        Assumptions.assumeTrue(Boolean.getBoolean("refactorops.runSlowIntegrationTests"), "slow test not requested");
        Path daemonDir = Path.of("../intellij-refactor").toAbsolutePath().normalize();
        Assumptions.assumeTrue(Files.isExecutable(daemonDir.resolve("gradlew")), "no ../intellij-refactor/gradlew");
        Path caches = Files.createDirectories(Path.of(System.getProperty("refactorops.intellij.cacheDirForTest",
                "build/intellij-test-cache")));
        Path cache = Files.createTempDirectory(caches.toAbsolutePath(), "cleanup-");
        repo = sampleProject(tempDir.resolve("sample"));
        engine = new IntellijEngine(cache, daemonDir);
        engine.stopDaemon();
        baseline();
    }

    // What every case here runs with unless it says otherwise: the settings as they were before the api-guard, produced-
    // style and groovy-unverified settings existed (a record states them or it does not), so the older cases keep
    // asserting the older behaviour; the cases of those settings adopt CURRENT.
    private static final String BASELINE = "model=static;imports=unused-in-changed-files;code-style=op-file;constants=jls-15.29;"
            + "inline-parameter=handler;non-java=ide-rewrite;kotlin-roots=on";

    private static final String CURRENT = BASELINE + ";api-guard=internal-packages;produced-style=inspection-fixes;groovy-unverified=info;unnecessary-return=inspection-fix;rparen-after-delete=join-lines;lambda-scope=interior;block-blank-lines=formatter-skip-empty;realign-after-delete=formatter;foreign-overriders=kotlin;groovy-layout=on;conditional-to-if=braces;inline-static-imports=source";

    private static void baseline() throws RefactorException {
        engine.adoptRecordedConfig(BASELINE);
    }

    @AfterAll
    static void stop() throws Exception {
        if (engine != null) {
            engine.stopDaemon();
        }
    }

    @Test
    void safeDeletesAnUnusedMethodAndTheImportOnlyItUsed() throws Exception {
        commit("Foo", "package org.example;\n\nimport java.util.List;\nimport java.util.Map;\n\npublic class Foo {\n\n"
                + "    int kept() {\n        return 1;\n    }\n\n"
                + "    List<String> unused() {\n        return null;\n    }\n}\n");
        apply("Foo", "safe_delete", "unused", 0, 6, "");
        String foo = read("Foo");
        assertFalse(foo.contains("unused()"), foo);
        assertFalse(foo.contains("import java.util.List;"), foo);
        assertFalse(foo.contains("import java.util.Map;"), "an import that was already unused goes too, in a file the op changed\n" + foo);
        assertTrue(foo.contains("int kept()"), foo);
    }

    @Test
    void refusesToSafeDeleteAUsedMethod() throws Exception {
        commit("Foo", "package org.example;\n\npublic class Foo {\n\n    int used() {\n        return 1;\n    }\n\n"
                + "    int user() {\n        return used();\n    }\n}\n");
        String message = refused("Foo", "safe_delete", "used()", 0, 4, "");
        assertTrue(message.contains("REFACTORING_CONFLICT"), message);
        assertTrue(message.contains("not safe to delete"), message);
        assertTrue(read("Foo").contains("int used()"), "nothing was changed");
    }

    @Test
    void refusesAJavadocLinkToTheDeletedMethod() throws Exception {
        commit("Foo", "package org.example;\n\npublic class Foo {\n\n    /** See {@link #unused()}. */\n    int doc() {\n        return 1;\n    }\n\n"
                + "    int unused() {\n        return 1;\n    }\n}\n");
        String message = refused("Foo", "safe_delete", "unused() {", 0, 6, "");
        assertTrue(message.contains("REFACTORING_CONFLICT"), message);
    }

    @Test
    void safeDeletesAnUnusedFieldAndRefusesAUsedOne() throws Exception {
        commit("Foo", "package org.example;\n\npublic class Foo {\n\n    private int unusedField = 3;\n    private int usedField = 4;\n\n"
                + "    int get() {\n        return usedField;\n    }\n}\n");
        String message = refused("Foo", "safe_delete", "usedField = 4", 0, 9, "");
        assertTrue(message.contains("REFACTORING_CONFLICT"), message);
        apply("Foo", "safe_delete", "unusedField", 0, 11, "");
        String foo = read("Foo");
        assertFalse(foo.contains("unusedField"), foo);
        assertTrue(foo.contains("usedField = 4"), foo);
    }

    @Test
    void safeDeletesAWriteOnlyFieldAndItsAssignments() throws Exception {
        commit("Foo", "package org.example;\n\npublic class Foo {\n\n    private int mode;\n    private final int other;\n\n"
                + "    Foo(final int mode, final int other) {\n        this.mode = mode;\n        this.other = other;\n    }\n\n"
                + "    void reset() {\n        mode = 0;\n    }\n\n    int other() {\n        return other;\n    }\n}\n");
        apply("Foo", "safe_delete", "mode;", 0, 4, "");
        String foo = read("Foo");
        assertFalse(foo.contains("this.mode") || foo.contains("mode = 0") || foo.contains("private int mode"), foo);
        assertTrue(foo.contains("this.other = other;") && foo.contains("void reset()"), foo);
    }

    // A call IntelliJ's side effect analysis shows to be pure goes with the assignment (its Safe Delete test alone would
    // refuse).
    @Test
    void safeDeletesAWriteOnlyFieldWhoseAssignmentCallsAPureMethod() throws Exception {
        commit("Foo", "package org.example;\n\npublic class Foo {\n\n    private int mode;\n\n"
                + "    static boolean timedOut(final int value) {\n        return value == 7;\n    }\n\n"
                + "    void reset(final int value) {\n        mode = Math.abs(value);\n        mode = timedOut(value) ? 1 : 0;\n    }\n}\n");
        apply("Foo", "safe_delete", "mode;", 0, 4, "");
        String foo = read("Foo");
        assertFalse(foo.contains("mode"), foo);
        assertTrue(foo.contains("void reset(final int value) {\n    }"), foo);
    }

    // An assignment whose right-hand side IntelliJ cannot show to be safe to drop is not deleted with the field.
    @Test
    void refusesToSafeDeleteAWriteOnlyFieldWhoseAssignmentHasSideEffects() throws Exception {
        commit("Foo", "package org.example;\n\npublic class Foo {\n\n    private int mode;\n    private int calls;\n\n"
                + "    int next() {\n        return ++calls;\n    }\n\n    void reset() {\n        mode = next();\n    }\n}\n");
        String message = refused("Foo", "safe_delete", "mode;", 0, 4, "");
        assertTrue(message.contains("REFACTORING_CONFLICT") && message.contains("not safe to delete"), message);
        assertTrue(read("Foo").contains("mode = next();"), "nothing was changed");
    }

    @Test
    void safeDeletesANestedClassAndRefusesAUsedOne() throws Exception {
        commit("Foo", "package org.example;\n\npublic class Foo {\n\n    static class Gone {\n    }\n\n    static class Stays {\n    }\n\n"
                + "    Stays make() {\n        return new Stays();\n    }\n}\n");
        assertRefused(refused("Foo", "safe_delete", "Stays {", 0, 5, ""), "REFACTORING_CONFLICT");
        apply("Foo", "safe_delete", "Gone", 0, 4, "");
        String foo = read("Foo");
        assertFalse(foo.contains("Gone"), foo);
        assertTrue(foo.contains("static class Stays"), foo);
    }

    // A top-level class nothing uses, whose only constructor is private (a utility class whose methods were inlined).
    @Test
    void safeDeletesAnUnusedTopLevelClassWithOnlyAPrivateConstructor() throws Exception {
        commit("Helper", "package org.example;\n\n/**\n * Not API.\n */\npublic final class Helper {\n    private Helper() {\n        //NOP\n    }\n\n}\n",
                "Foo", "package org.example;\n\npublic class Foo {\n\n    int one() {\n        return 1;\n    }\n}\n");
        apply("Helper", "safe_delete", "Helper {", 0, 6, "");
        assertFalse(Files.exists(repo.resolve(DIR + "Helper.java")), "the file went with its only class");
        assertTrue(read("Foo").contains("int one()"), "other files stay");
    }

    @Test
    void refusesToSafeDeleteAClassWithAPrivateConstructorWhenSomethingStillUsesIt() throws Exception {
        commit("Helper", "package org.example;\n\npublic final class Helper {\n    static final int N = 1;\n\n    private Helper() {\n    }\n}\n",
                "Foo", "package org.example;\n\npublic class Foo {\n\n    int one() {\n        return Helper.N;\n    }\n}\n");
        assertRefused(refused("Helper", "safe_delete", "Helper {", 0, 6, ""), "REFACTORING_CONFLICT");
        assertTrue(Files.exists(repo.resolve(DIR + "Helper.java")), "nothing was changed");
    }

    @Test
    void safeDeletesAnUnreadParameterAndItsArgumentsEverywhere() throws Exception {
        commit("Foo", "package org.example;\n\nimport java.util.List;\n\npublic class Foo {\n\n"
                + "    int work(final int used, final int unread) {\n        return used;\n    }\n}\n",
                "Caller", "package org.example;\n\nimport java.util.List;\n\npublic class Caller {\n\n"
                + "    int call(final Foo foo) {\n        int a = foo.work(1, 2);\n"
                + "        int b = foo.work(a, a + 1);\n        return a + b;\n    }\n}\n");
        apply("Foo", "safe_delete", "unread", 0, 6, "");
        String foo = read("Foo");
        assertTrue(foo.contains("int work(final int used) {"), foo);
        String caller = read("Caller");
        assertTrue(caller.contains("foo.work(1);"), caller);
        assertTrue(caller.contains("foo.work(a);"), caller);
        assertFalse(caller.contains("import java.util.List;"), "an import that was already unused goes too, in a file the op changed\n" + caller);
    }

    @Test
    void refusesToSafeDeleteAParameterThatIsRead() throws Exception {
        commit("Foo", "package org.example;\n\npublic class Foo {\n\n    int work(final int used) {\n        return used;\n    }\n}\n");
        String message = refused("Foo", "safe_delete", "used)", 0, 4, "");
        assertTrue(message.contains("REFACTORING_CONFLICT"), message);
        assertTrue(read("Foo").contains("int work(final int used)"), "nothing was changed");
    }

    @Test
    void refusesToSafeDeleteAParameterWhoseArgumentHasSideEffects() throws Exception {
        commit("Counter", "package org.example;\n\npublic class Counter {\n\n    private int n;\n\n"
                + "    int next() {\n        n++;\n        return n;\n    }\n}\n",
                "Foo", "package org.example;\n\npublic class Foo {\n\n    int work(final int unread) {\n        return 1;\n    }\n\n"
                + "    int call(final Counter counter) {\n        return work(counter.next());\n    }\n}\n");
        String message = refused("Foo", "safe_delete", "unread", 0, 6, "");
        assertTrue(message.contains("REFACTORING_CONFLICT"), message);
        assertTrue(read("Foo").contains("work(counter.next())"), "nothing was changed");
    }

    @Test
    void acceptsArgumentsIntelliJClassifiesAsSideEffectFree() throws Exception {
        commit("Settings", "package org.example;\n\npublic class Settings {\n\n    private long ms = 5;\n\n"
                + "    long getMs() {\n        return ms;\n    }\n}\n",
                "Foo", "package org.example;\n\npublic class Foo {\n\n"
                + "    int work(final long unread) {\n        return 1;\n    }\n\n"
                + "    int call(final Settings settings) {\n        return work(settings.getMs());\n    }\n}\n");
        apply("Foo", "safe_delete", "unread", 0, 6, "");
        String foo = read("Foo");
        assertTrue(foo.contains("int work() {"), foo);
        assertTrue(foo.contains("return work();"), foo);
    }

    private static final String OVERLOADED = "package org.example;\n\npublic class Foo {\n\n"
            + "    public void commit() {\n        commit(true);\n    }\n\n"
            + "    void retry() {\n        commit(false);\n    }\n\n"
            + "    private void commit(final boolean reset) {\n        System.out.println(\"commit\");\n    }\n}\n";

    // An unused parameter whose removal would collide with an overload is refused (IntelliJ's conflict); renaming the
    // method first, then removing the parameter, is the native sequence.
    @Test
    void anUnusedParameterThatWouldCollideWithAnOverloadGoesAfterARename() throws Exception {
        commit("Foo", OVERLOADED);
        String collision = refused("Foo", "remove_parameter", "reset)", 0, 5, "");
        assertTrue(collision.contains("REFACTORING_CONFLICT"), collision);
        assertEquals(OVERLOADED, read("Foo"), "nothing was changed");
        apply("Foo", "rename", "commit(final", 0, 6, ",\"newName\":\"doCommit\"");
        apply("Foo", "remove_parameter", "reset)", 0, 5, "");
        assertTrue(read("Foo").contains("    public void commit() {\n        doCommit();\n    }\n\n    void retry() {\n        doCommit();\n"
                + "    }\n\n    private void doCommit() {\n"), read("Foo"));
    }

    @Test
    void removesAParameterAndArgumentsThatIntelliJClassifiesAsPure() throws Exception {
        commit("Settings", "package org.example;\n\nimport java.util.concurrent.TimeUnit;\n\npublic class Settings {\n\n"
                + "    private Long ms = 5L;\n\n    long getMs() {\n        return ms;\n    }\n\n"
                + "    public Long getTimeout(final TimeUnit unit) {\n        return ms == null ? null : unit.convert(ms, TimeUnit.MILLISECONDS);\n    }\n}\n",
                "Foo", "package org.example;\n\nimport java.util.List;\nimport java.util.Map;\n\npublic class Foo {\n\n"
                + "    /**\n     * Works.\n     *\n     * @param used the used one\n     * @param unread the unread one\n     */\n"
                + "    int work(final int used, final List<String> unread) {\n        return used;\n    }\n\n"
                + "    int call(final Settings settings) {\n        return work(1, null) + work(2, null);\n    }\n}\n",
                "Caller", "package org.example;\n\nimport java.util.concurrent.TimeUnit;\n\npublic class Caller {\n\n"
                + "    long call(final Settings settings) {\n        return settings.getMs() + settings.getTimeout(TimeUnit.SECONDS);\n    }\n}\n");
        apply("Foo", "remove_parameter", "List<String> unread", 13, 6, "");
        String foo = read("Foo");
        assertTrue(foo.contains("int work(final int used) {"), foo);
        assertTrue(foo.contains("work(1) + work(2)"), foo);
        assertFalse(foo.contains("@param unread"), foo);
        assertTrue(foo.contains("@param used"), foo);
        assertFalse(foo.contains("import java.util.List;"), "the import only the parameter used is deleted\n" + foo);
        assertFalse(foo.contains("import java.util.Map;"), "an import that was already unused goes too, in a file the op changed\n" + foo);
    }

    @Test
    void removesAParameterWhoseArgumentIsAGetterCall() throws Exception {
        commit("Holder", "package org.example;\n\npublic class Holder {\n\n    private int value = 1;\n\n    int getValue() {\n        return value;\n    }\n}\n",
                "Foo", "package org.example;\n\npublic class Foo {\n\n"
                + "    int work(final int used, final Object unread) {\n        return used;\n    }\n\n"
                + "    int call(final Holder holder) {\n        return work(1, holder.getValue());\n    }\n}\n");
        apply("Foo", "remove_parameter", "unread", 0, 6, "");
        assertTrue(read("Foo").contains("return work(1);"), read("Foo"));
    }

    // IntelliJ's purity inference does not show getTimeout pure: its body calls TimeUnit.convert, which IntelliJ does
    // not know to be pure.
    @Test
    void refusesAGetterArgumentIntelliJCannotShowToBePure() throws Exception {
        commit("Settings", "package org.example;\n\nimport java.util.concurrent.TimeUnit;\n\npublic class Settings {\n\n"
                + "    private Long ms = 5L;\n\n"
                + "    public Long getTimeout(final TimeUnit unit) {\n        return ms == null ? null : unit.convert(ms, TimeUnit.MILLISECONDS);\n    }\n}\n",
                "Foo", "package org.example;\n\nimport java.util.concurrent.TimeUnit;\n\npublic class Foo {\n\n"
                + "    int work(final Object unread) {\n        return 1;\n    }\n\n"
                + "    int call(final Settings settings) {\n        return work(settings.getTimeout(TimeUnit.MILLISECONDS));\n    }\n}\n");
        String message = refused("Foo", "remove_parameter", "unread", 0, 6, "");
        assertTrue(message.contains("side effects"), message);
    }

    @Test
    void refusesToRemoveAParameterWhoseArgumentHasSideEffects() throws Exception {
        commit("Counter", "package org.example;\n\npublic class Counter {\n\n    private int n;\n\n"
                + "    int next() {\n        n++;\n        return n;\n    }\n}\n",
                "Foo", "package org.example;\n\npublic class Foo {\n\n    int work(final int unread) {\n        return 1;\n    }\n\n"
                + "    int call(final Counter counter) {\n        return work(counter.next());\n    }\n}\n");
        String message = refused("Foo", "remove_parameter", "unread", 0, 6, "");
        assertTrue(message.contains("side effects"), message);
        assertTrue(read("Foo").contains("work(counter.next())"), "nothing was changed");
    }

    @Test
    void refusesToRemoveAParameterThatIsRead() throws Exception {
        commit("Foo", "package org.example;\n\npublic class Foo {\n\n    int work(final int used) {\n        return used;\n    }\n}\n");
        String message = refused("Foo", "remove_parameter", "used)", 0, 4, "");
        assertTrue(message.contains("is referenced"), message);
        assertTrue(read("Foo").contains("int work(final int used)"), "nothing was changed");
    }

    @Test
    void removesAParameterFromTheBaseMethodAndItsOverriders() throws Exception {
        commit("Base", "package org.example;\n\npublic class Base {\n\n    int run(final int unread) {\n        return 0;\n    }\n}\n",
                "Impl", "package org.example;\n\npublic class Impl extends Base {\n\n    @Override\n    int run(final int unread) {\n        return 1;\n    }\n\n"
                + "    int go() {\n        return run(3);\n    }\n}\n");
        String message = refused("Impl", "remove_parameter", "unread", 0, 6, "");
        assertTrue(message.contains("target the base method"), message);
        apply("Base", "remove_parameter", "unread", 0, 6, "");
        assertTrue(read("Base").contains("int run() {"), read("Base"));
        assertTrue(read("Impl").contains("int run() {"), read("Impl"));
        assertTrue(read("Impl").contains("return run();"), read("Impl"));
    }

    @Test
    void refusesToRemoveAParameterAnOverriderReads() throws Exception {
        commit("Base", "package org.example;\n\npublic class Base {\n\n    int run(final int p) {\n        return 0;\n    }\n}\n",
                "Impl", "package org.example;\n\npublic class Impl extends Base {\n\n    @Override\n    int run(final int p) {\n        return p;\n    }\n}\n");
        String message = refused("Base", "remove_parameter", "p)", 0, 1, "");
        assertTrue(message.contains("is referenced"), message);
        assertTrue(read("Base").contains("int run(final int p)"), "nothing was changed");
    }

    @Test
    void refusesAMethodWithOverridersUnlessAskedAndDeletesThemWhenAsked() throws Exception {
        commit("Base", "package org.example;\n\npublic abstract class Base {\n\n    abstract int run();\n}\n",
                "Impl", "package org.example;\n\npublic class Impl extends Base {\n\n    @Override\n    int run() {\n        return 1;\n    }\n}\n");
        String message = refused("Base", "safe_delete", "run()", 0, 3, "");
        assertTrue(message.contains("includeOverriders"), message);
        apply("Base", "safe_delete", "run()", 0, 3, ",\"includeOverriders\":true");
        assertFalse(read("Base").contains("run()"), read("Base"));
        assertFalse(read("Impl").contains("run()"), read("Impl"));
    }

    @Test
    void refusesToSafeDeleteAnOverridingMethod() throws Exception {
        commit("Base", "package org.example;\n\npublic class Base {\n\n    int run() {\n        return 0;\n    }\n}\n",
                "Impl", "package org.example;\n\npublic class Impl extends Base {\n\n    @Override\n    int run() {\n        return 1;\n    }\n}\n");
        String message = refused("Impl", "safe_delete", "run()", 0, 3, "");
        assertTrue(message.contains("target the base method"), message);
    }

    @Test
    void refusesAParameterInAHierarchyUnlessAskedAndDeletesItEverywhereWhenAsked() throws Exception {
        commit("Base", "package org.example;\n\npublic class Base {\n\n    int run(final int unread) {\n        return 0;\n    }\n}\n",
                "Impl", "package org.example;\n\npublic class Impl extends Base {\n\n    @Override\n    int run(final int unread) {\n        return 1;\n    }\n\n"
                + "    int go() {\n        return run(3);\n    }\n}\n");
        String message = refused("Impl", "safe_delete", "unread", 0, 6, "");
        assertTrue(message.contains("includeOverriders"), message);
        apply("Impl", "safe_delete", "unread", 0, 6, ",\"includeOverriders\":true");
        assertTrue(read("Base").contains("int run() {"), read("Base"));
        assertTrue(read("Impl").contains("int run() {"), read("Impl"));
        assertTrue(read("Impl").contains("return run();"), read("Impl"));
    }

    private static final String MODE = "package org.example;\n\npublic enum Mode {\n    CURSOR_LIFETIME, ITERATION\n}\n";

    // isOn() is side-effect free by IntelliJ's analysis (a simple getter), bump() is not.
    private static final String FLAGS = "    int flag;\n    boolean on;\n\n    boolean x() {\n        return flag > 0;\n    }\n\n"
            + "    boolean isOn() {\n        return on;\n    }\n\n"
            + "    boolean bump() {\n        flag++;\n        return flag > 1;\n    }\n\n";

    private void simplifyCase(final String body, final String needle, final int delta, final int length) throws Exception {
        commit("Mode", MODE, "Foo", "package org.example;\n\npublic class Foo {\n\n" + FLAGS + body + "}\n");
        apply("Foo", "simplify_literal_condition", needle, delta, length, "");
    }

    @Test
    void simplifiesIfFalseToItsElseBranch() throws Exception {
        simplifyCase("    int m() {\n        if (false) {\n            return 1;\n        } else {\n            return 2;\n        }\n    }\n", "if (false)", 0, 2);
        String foo = read("Foo");
        assertTrue(foo.contains("int m() {\n        return 2;\n    }"), foo);
        assertFalse(foo.contains("return 1"), foo);
    }

    @Test
    void deletesTheImportOnlyTheRemovedBranchUsed() throws Exception {
        commit("Foo", "package org.example;\n\nimport java.util.List;\nimport java.util.Map;\n\npublic class Foo {\n\n"
                + "    int m() {\n        if (false) {\n            List<String> gone = null;\n            return gone.size();\n        }\n        return 2;\n    }\n}\n");
        apply("Foo", "simplify_literal_condition", "if (false)", 0, 2, "");
        String foo = read("Foo");
        assertFalse(foo.contains("import java.util.List;"), foo);
        assertFalse(foo.contains("import java.util.Map;"), "an import that was already unused goes too, in a file the op changed\n" + foo);
        assertTrue(foo.contains("return 2;"), foo);
    }

    @Test
    void simplifiesIfTrueToItsThenBranch() throws Exception {
        simplifyCase("    int m() {\n        if (true) {\n            flag = 1;\n        }\n        return flag;\n    }\n", "if (true)", 0, 2);
        String foo = read("Foo");
        assertTrue(foo.contains("int m() {\n        flag = 1;\n        return flag;\n    }"), foo);
    }

    @Test
    void removesAnIfWithAFalseConditionAndNoElse() throws Exception {
        simplifyCase("    int m() {\n        if (false) {\n            flag = 1;\n        }\n        return flag;\n    }\n", "if (false)", 0, 2);
        assertTrue(read("Foo").contains("int m() {\n        return flag;\n    }"), read("Foo"));
    }

    @Test
    void simplifiesAConditionalExpressionWithALiteralCondition() throws Exception {
        simplifyCase("    int m(final int a, final int b) {\n        return true ? a : b;\n    }\n", "? a", 0, 1);
        assertTrue(read("Foo").contains("return a;"), read("Foo"));
    }

    @Test
    void dropsANeutralLiteralOperand() throws Exception {
        simplifyCase("    boolean m() {\n        return x() && true;\n    }\n", "true;", 0, 1);
        assertTrue(read("Foo").contains("return x();"), read("Foo"));
    }

    @Test
    void simplifiesAnEnumComparisonCondition() throws Exception {
        simplifyCase("    int m() {\n        if (Mode.CURSOR_LIFETIME == Mode.ITERATION) {\n            return 1;\n        }\n        return 2;\n    }\n",
                "if (Mode.CURSOR", 0, 2);
        String foo = read("Foo");
        assertTrue(foo.contains("int m() {\n        return 2;\n    }"), foo);
    }

    @Test
    void simplifiesNullEqualsNull() throws Exception {
        simplifyCase("    int m() {\n        if (null == null) {\n            return 1;\n        }\n        return 2;\n    }\n", "if (null", 0, 2);
        String foo = read("Foo");
        assertTrue(foo.contains("int m() {\n        return 1;\n    }"), foo);
    }

    @Test
    void simplifiesAJlsConstantExpression() throws Exception {
        simplifyCase("    int m() {\n        if ((long) -1 > (long) -1) {\n            return 1;\n        }\n        return 2;\n    }\n",
                "if ((long", 0, 2);
        String foo = read("Foo");
        assertTrue(foo.contains("int m() {\n        return 2;\n    }"), foo);
    }

    @Test
    void simplifiesAConstantVariableAmongOtherOperandsAndNullUnderACast() throws Exception {
        simplifyCase("    int m() {\n        final int limit = 1;\n        if (limit > 0) {\n            return 1;\n        }\n        return 2;\n    }\n",
                "if (limit", 0, 2);
        assertTrue(read("Foo").contains("int m() {\n        final int limit = 1;\n        return 1;\n    }"), read("Foo"));
        simplifyCase("    int m() {\n        if ((Mode) null == null) {\n            return 1;\n        }\n        return 2;\n    }\n", "if ((Mode", 0, 2);
        assertTrue(read("Foo").contains("int m() {\n        return 1;\n    }"), read("Foo"));
        simplifyCase("    int m() {\n        if (x() && (long) -1 > (long) -1) {\n            return 1;\n        }\n        return 2;\n    }\n",
                "if (x()", 0, 2);
        assertTrue(read("Foo").contains("int m() {\n        x();\n        return 2;\n    }"), "x() runs before the constant: kept as a statement\n" + read("Foo"));
    }

    @Test
    void refusesWhatIsNotAConstantExpressionEvenWhenDataFlowKnowsIt() throws Exception {
        assertTrue(refusedSimplify("    int m() {\n        int n = 1;\n        if (n > 0) {\n            return 1;\n        }\n        return 2;\n    }\n",
                "if (n", 0, 2).contains("alone decide"));
        assertTrue(refusedSimplify("    int m() {\n        if (Boolean.TRUE) {\n            return 1;\n        }\n        return 2;\n    }\n",
                "if (Boolean", 0, 2).contains("alone decide"));
    }

    // A record made before constants= replays the literal grammar alone.
    @Test
    void aRecordWithoutTheConstantsSettingRefusesAJlsConstant() throws Exception {
        engine.adoptRecordedConfig("model=static;imports=unused-in-changed-files;code-style=op-file");
        try {
            assertTrue(refusedSimplify("    int m() {\n        if ((long) -1 > (long) -1) {\n            return 1;\n        }\n        return 2;\n    }\n",
                    "if ((long", 0, 2).contains("alone decide"));
            assertTrue(refusedSimplify("    int m() {\n        if ((Mode) null == null) {\n            return 1;\n        }\n        return 2;\n    }\n",
                    "if ((Mode", 0, 2).contains("alone decide"));
        } finally {
            baseline();
        }
    }

    @Test
    void simplifiesALiteralOperandStartingAtItsFirstCharacter() throws Exception {
        simplifyCase("    int m() {\n        if (Mode.CURSOR_LIFETIME != Mode.ITERATION && x()) {\n            return 1;\n        }\n        return 2;\n    }\n",
                "Mode.CURSOR_LIFETIME !=", 0, 1);
        assertTrue(read("Foo").contains("if (x()) {"), read("Foo"));
    }

    @Test
    void removesAWhileLoopWithAFalseCondition() throws Exception {
        simplifyCase("    int m() {\n        while (false) {\n            flag++;\n        }\n        return flag;\n    }\n", "while (false)", 0, 5);
        assertTrue(read("Foo").contains("int m() {\n        return flag;\n    }"), read("Foo"));
    }

    @Test
    void refusesANonLiteralCondition() throws Exception {
        assertTrue(refusedSimplify("    int m() {\n        if (x()) {\n            return 1;\n        }\n        return 2;\n    }\n", "if (x", 0, 2)
                .contains("alone decide"));
    }

    // isOn() runs, but IntelliJ finds it side-effect free (a simple getter): the "Pointless boolean expression" fix
    // drops it.
    @Test
    void dropsASideEffectFreeOperandThatRuns() throws Exception {
        simplifyCase("    boolean m() {\n        return isOn() || true;\n    }\n", "true;", 0, 1);
        assertTrue(read("Foo").contains("boolean m() {\n        return true;\n    }"), read("Foo"));
    }

    @Test
    void keepsTheSideEffectsOfAnOperandThatRunsAsAStatement() throws Exception {
        simplifyCase("    int m() {\n        if (bump() && false) {\n            return 1;\n        }\n        return 2;\n    }\n",
                "false)", 0, 1);
        String foo = read("Foo");
        assertTrue(foo.contains("int m() {\n        bump();\n        return 2;\n    }"), foo);
    }

    @Test
    void dropsAnOperandThatNeverRunsWithTheRangeOnTheIf() throws Exception {
        simplifyCase("    int m() {\n        if (false && bump()) {\n            return 1;\n        } else {\n            return 2;\n        }\n    }\n",
                "if (false", 0, 2);
        String foo = read("Foo");
        assertTrue(foo.contains("int m() {\n        return 2;\n    }"), foo);
        assertFalse(foo.contains("bump();\n        return 2"), foo);
    }

    @Test
    void dropsAnOperandThatNeverRunsPointingAtTheLiteral() throws Exception {
        simplifyCase("    int m() {\n        if (false && bump()) {\n            return 1;\n        }\n        return 2;\n    }\n",
                "false &&", 0, 1);
        assertTrue(read("Foo").contains("int m() {\n        return 2;\n    }"), read("Foo"));
    }

    @Test
    void simplifiesAConditionalExpressionDecidedByALiteralOperand() throws Exception {
        simplifyCase("    int m(final int a, final int b) {\n        return bump() || true ? a : b;\n    }\n", "? a", 0, 1);
        assertTrue(read("Foo").contains("int m(final int a, final int b) {\n        bump();\n        return a;\n    }"), read("Foo"));
    }

    @Test
    void simplifiesObjectsEqualsOfTwoNulls() throws Exception {
        commit("Foo", "package org.example;\n\nimport java.util.Objects;\n\npublic class Foo {\n\n    int flag;\n\n"
                + "    boolean m(final Foo that) {\n        return flag == that.flag && Objects.equals(null, null);\n    }\n}\n");
        apply("Foo", "simplify_literal_condition", "Objects.equals(null", 0, 1, "");
        String foo = read("Foo");
        assertTrue(foo.contains("return flag == that.flag;"), foo);
        assertFalse(foo.contains("import java.util.Objects;"), "the import the op made unused is deleted\n" + foo);
    }

    @Test
    void refusesAConditionTheLiteralsDoNotDecide() throws Exception {
        String message = refusedSimplify("    int m() {\n        if (x() && true) {\n            return 1;\n        }\n        return 2;\n    }\n",
                "if (x", 0, 2);
        assertTrue(message.contains("alone decide"), message);
    }

    @Test
    void keepsTheSideEffectsOfAFieldInitializerInAnInitializerBlock() throws Exception {
        simplifyCase("    boolean field = bump() && false;\n", "false;", 0, 1);
        assertTrue(read("Foo").contains("    boolean field;\n\n    {\n        bump();\n        field = false;\n    }\n"), read("Foo"));
    }

    // A nullable Boolean operand: the inspection reports nothing (dropping it would drop its unboxing).
    @Test
    void refusesWhenTheInspectionOffersNoSimplification() throws Exception {
        String message = refusedSimplify("    Boolean maybe;\n\n    int m() {\n        if (maybe && false) {\n            return 1;\n        }\n"
                + "        return 2;\n    }\n", "if (maybe", 0, 2);
        assertTrue(message.contains("offers no simplification"), message);
    }

    @Test
    void refusesWhatIntelliJSaysMayChangeSemantics() throws Exception {
        String message = refusedSimplify("    static int n;\n\n    static boolean tick() {\n        n++;\n        return n > 1;\n    }\n\n"
                + "    Foo(final boolean b) {\n    }\n\n    Foo() {\n        this(tick() || true);\n    }\n", "true);", 0, 1);
        assertTrue(message.contains("(may change semantics)"), message);
        assertTrue(read("Foo").contains("this(tick() || true);"), "nothing changed");
    }

    @Test
    void refusesALiteralComparisonAmongOtherOperands() throws Exception {
        String message = refusedSimplify("    int m() {\n        if (bump() && null != null) {\n            return 1;\n        }\n        return 2;\n    }\n",
                "if (bump", 0, 2);
        assertTrue(message.contains("simplify it on its own first"), message);
    }

    @Test
    void refusesAnEnumComparisonOfTwoEnums() throws Exception {
        commit("Mode", MODE, "Other", "package org.example;\n\npublic enum Other {\n    A\n}\n", "Foo",
                "package org.example;\n\npublic class Foo {\n\n    int m(final Mode mode) {\n        if (mode == Mode.ITERATION) {\n            return 1;\n        }\n        return 2;\n    }\n}\n");
        String message = refused("Foo", "simplify_literal_condition", "if (mode", 0, 2, "");
        assertTrue(message.contains("alone decide"), message);
    }

    // null == Mode.ITERATION is not a JLS 15.29 constant expression (null is not a constant, an enum constant is not a
    // constant variable); IntelliJ calls it "always false" from data flow (enum constants are never null).
    @Test
    void refusesANullComparedWithAnEnumConstant() throws Exception {
        commit("Mode", MODE, "Foo", "package org.example;\n\npublic class Foo {\n\n    int m() {\n        return null == Mode.ITERATION ? 1 : 2;\n    }\n}\n");
        String message = refused("Foo", "simplify_literal_condition", "null == Mode.ITERATION ?", 0, 1, "");
        assertTrue(message.contains("only from the allowed literals"), message);
        assertTrue(read("Foo").contains("null == Mode.ITERATION"), "unchanged");
    }

    @Test
    void refusesAWhileTrue() throws Exception {
        String message = refusedSimplify("    int m() {\n        while (true) {\n            flag++;\n        }\n    }\n", "while (true)", 0, 5);
        assertTrue(message.contains("nothing to simplify"), message);
    }

    @Test
    void refusesToInlineAMethodAGroovyFileCalls() throws Exception {
        commit("Foo", "package org.example;\n\npublic class Foo {\n\n    int used() {\n        return 1;\n    }\n\n"
                + "    int user() {\n        return used();\n    }\n}\n",
                "Use.groovy", "package org.example\n\nclass Use {\n\n    int go(Foo foo) {\n        foo.used()\n    }\n}\n");
        String message = refused("Foo", "inline_method", "used() {", 0, 4, "");
        assertTrue(message.contains("is used outside Java"), message);
        assertTrue(message.contains("src/main/java/org/example/Use.groovy:6"), message);
        assertTrue(read("Foo").contains("int used()"), "nothing was changed");
    }

    // Inline Method's own conflict ("used in javadoc"), which a processor run without a dialog used to skip silently.
    @Test
    void refusesInlineMethodConflicts() throws Exception {
        commit("Foo", "package org.example;\n\npublic class Foo {\n\n    /** Calls {@link #used()}. */\n    int user() {\n        return used();\n    }\n\n"
                + "    int used() {\n        return 1;\n    }\n}\n");
        String message = refused("Foo", "inline_method", "used() {", 0, 4, "");
        assertTrue(message.contains("REFACTORING_CONFLICT") && message.contains("used in javadoc"), message);
        assertTrue(read("Foo").contains("int used()"), "nothing was changed");
    }

    @Test
    void inlineMethodKeepingTheDeclarationKeepsAJavadocReference() throws Exception {
        commit("Foo", "package org.example;\n\npublic class Foo {\n\n    /**\n     * Calls {@link #used()}.\n     *\n     * @see #used()\n     */\n"
                + "    int user() {\n        return used();\n    }\n\n    int used() {\n        return 1;\n    }\n}\n");
        apply("Foo", "inline_method", "used() {", 0, 4, ",\"keepDeclaration\":true");
        String foo = read("Foo");
        assertTrue(foo.contains("     * Calls {@link #used()}.\n     *\n     * @see #used()\n     */\n    int user() {\n        return 1;\n    }\n"), foo);
        assertTrue(foo.contains("    int used() {\n        return 1;\n    }\n"), foo);
    }

    // A constructor whose body is only this(...): IntelliJ inlines it into every new/this/super call.
    @Test
    void inlinesADelegatingConstructorIntoEveryCaller() throws Exception {
        commit("Foo", "package org.example;\n\npublic class Foo {\n\n    private final int a;\n    private final int b;\n\n"
                + "    Foo(final int a, final int b) {\n        this.a = a;\n        this.b = b;\n    }\n\n"
                + "    Foo(final int a) {\n        this(a, -1);\n    }\n\n"
                + "    Foo() {\n        this(7);\n    }\n}\n",
                "Sub", "package org.example;\n\npublic class Sub extends Foo {\n\n    Sub() {\n        super(2);\n    }\n}\n",
                "Use", "package org.example;\n\npublic class Use {\n\n    Foo make() {\n        return new Foo(1);\n    }\n}\n");
        apply("Foo", "inline_method", "Foo(final int a) {", 0, 3, "");
        String foo = read("Foo");
        assertFalse(foo.contains("Foo(final int a) {"), foo);
        assertTrue(foo.contains("this(7, -1);"), foo);
        assertTrue(read("Sub").contains("super(2, -1);"), read("Sub"));
        assertTrue(read("Use").contains("return new Foo(1, -1);"), read("Use"));
    }

    private static final String METHOD_REFERENCE_CTX = "package org.example;\n\nimport java.util.function.UnaryOperator;\n\npublic class Ctx {\n\n    private final boolean flag;\n\n"
            + "    public Ctx(final boolean flag) {\n        this.flag = flag;\n    }\n\n"
            + "    Ctx later() {\n        if (flag) {\n            return this;\n        }\n        return new Ctx(true);\n    }\n\n"
            + "    Ctx over(final UnaryOperator<Ctx> operator) {\n        return operator.apply(this);\n    }\n\n"
            + "    Ctx viaReference() {\n        return over(Ctx::later);\n    }\n\n"
            + "    Ctx viaCall() {\n        return later();\n    }\n}\n";

    @Test
    void inlinesAMethodIntoAMethodReferenceAndACall() throws Exception {
        commit("Ctx", METHOD_REFERENCE_CTX);
        apply("Ctx", "inline_method", "later", 0, 5, "");
        String ctx = read("Ctx");
        assertFalse(ctx.contains("later"), ctx);
        assertFalse(ctx.contains("::"), ctx);
        assertTrue(ctx.contains("ctx -> "), ctx);
    }

    // The range on the name in Type::name inlines that reference only (as for a call) and keeps the method.
    @Test
    void inlinesOneMethodReferenceWhenTheRangeIsOnIt() throws Exception {
        commit("Ctx", METHOD_REFERENCE_CTX);
        apply("Ctx", "inline_method", "Ctx::later", 5, 5, "");
        String ctx = read("Ctx");
        assertFalse(ctx.contains("::"), ctx);
        assertTrue(ctx.contains("Ctx later()") && ctx.contains("return later();"), ctx);
        assertTrue(ctx.contains("over(ctx -> "), ctx);
    }

    @Test
    void refusesAMethodReferenceWhoseQualifierHasSideEffects() throws Exception {
        commit("Ctx", "package org.example;\n\nimport java.util.function.Supplier;\n\npublic class Ctx {\n\n    int n;\n\n"
                + "    Ctx next() {\n        n++;\n        return this;\n    }\n\n"
                + "    int value() {\n        return n + 1;\n    }\n\n"
                + "    Supplier<Integer> supplier() {\n        return next()::value;\n    }\n}\n");
        String message = refused("Ctx", "inline_method", "value", 0, 5, "");
        assertTrue(message.contains("REFACTORING_CONFLICT"), message);
        assertTrue(read("Ctx").contains("int value()"), "nothing was changed");
    }

    // The range on a call's method name inlines that call only and keeps the method ("Inline this only").
    @Test
    void inlinesOneCallWhenTheRangeIsOnTheCall() throws Exception {
        commit("Foo", "package org.example;\n\npublic class Foo {\n\n    static int twice(final int x) {\n        return x * 2;\n    }\n\n"
                + "    int a() {\n        return twice(1);\n    }\n\n    int b() {\n        return twice(2);\n    }\n}\n");
        apply("Foo", "inline_method", "twice(1)", 0, 5, "");
        String foo = read("Foo");
        assertTrue(foo.contains("return 1 * 2;"), foo);
        assertTrue(foo.contains("return twice(2);"), foo);
        assertTrue(foo.contains("static int twice(final int x)"), foo);
    }

    private static final String WRAP = "package org.example;\n\npublic class Wrap {\n\n"
            + "    static RuntimeException wrap(final RuntimeException e, final boolean timeout) {\n"
            + "        if (timeout) {\n            return new IllegalStateException(e);\n        }\n        return e;\n    }\n\n"
            + "    RuntimeException a(final RuntimeException e) {\n        return wrap(e, false);\n    }\n\n"
            + "    RuntimeException b(final RuntimeException e) {\n        return wrap(e, %s);\n    }\n}\n";

    @Test
    void inlinesAParameterEveryCallPassesTheSameConstant() throws Exception {
        commit("Wrap", String.format(WRAP, "false"));
        apply("Wrap", "inline_parameter", "timeout)", 0, 7, "");
        String wrap = read("Wrap");
        assertTrue(wrap.contains("static RuntimeException wrap(final RuntimeException e) {\n        if (false) {"), wrap);
        assertTrue(wrap.contains("return wrap(e);"), wrap);
        assertFalse(wrap.contains("timeout"), wrap);
    }

    @Test
    void refusesToInlineAParameterTheCallsPassDifferentValuesTo() throws Exception {
        commit("Wrap", String.format(WRAP, "true"));
        String message = refused("Wrap", "inline_parameter", "timeout)", 0, 7, "");
        assertTrue(message.contains("Cannot find constant initializer") && message.contains("same value"), message);
        assertTrue(read("Wrap").contains("wrap(e, true)"), "nothing changed");
    }

    private static final String CTX = "package org.example;\n\npublic class Ctx {\n\n    private final Long timeout;\n    private final int size;\n\n"
            + "    public Ctx(final int size, final Long timeout) {\n        this.size = size;\n        this.timeout = timeout;\n    }\n\n"
            + "    Ctx() {\n        this(0, null);\n    }\n\n"
            + "    static Ctx of() {\n        return new Ctx(1, null);\n    }\n\n"
            + "    static Ctx other() {\n        return new Ctx(2, %s);\n    }\n}\n";

    // The handler's own steps work for a constructor (the "same value" inspection does not offer it).
    @Test
    void inlinesAConstructorParameterEveryCallPassesNullTo() throws Exception {
        commit("Ctx", String.format(CTX, "null"));
        apply("Ctx", "inline_parameter", "timeout) {", 0, 7, "");
        String ctx = read("Ctx");
        assertTrue(ctx.contains("public Ctx(final int size) {\n        this.size = size;\n        this.timeout = null;\n    }"), ctx);
        assertTrue(ctx.contains("Ctx() {\n        this(0);\n    }"), ctx);
        assertTrue(ctx.contains("return new Ctx(1);"), ctx);
    }

    @Test
    void refusesAConstructorParameterTheCallsPassDifferentValuesTo() throws Exception {
        commit("Ctx", String.format(CTX, "5L"));
        String message = refused("Ctx", "inline_parameter", "timeout) {", 0, 7, "");
        assertTrue(message.contains("same value"), message);
    }

    // Public, called from another class: the inspection reports only methods that are not entry points.
    @Test
    void inlinesAParameterOfAPublicMethodEveryCallPassesNullTo() throws Exception {
        commit("Crypt", "package org.example;\n\npublic class Crypt {\n\n    public String encrypt(final String data, final Object timeout) {\n"
                + "        return data + (timeout == null ? \"\" : timeout);\n    }\n}\n",
                "User", "package org.example;\n\npublic class User {\n\n    String go(final Crypt crypt) {\n        return crypt.encrypt(\"a\", null)"
                + " + crypt.encrypt(\"b\", null);\n    }\n}\n");
        apply("Crypt", "inline_parameter", "timeout)", 0, 7, "");
        assertTrue(read("Crypt").contains("public String encrypt(final String data) {\n        return data + (null == null ? \"\" : null);"), read("Crypt"));
        assertTrue(read("User").contains("crypt.encrypt(\"a\") + crypt.encrypt(\"b\")"), read("User"));
    }

    @Test
    void inlinesTheSameNonConstantPureExpressionEveryCallPasses() throws Exception {
        commit("Work", "package org.example;\n\npublic class Work {\n\n    int base;\n\n    int work(final int x) {\n        return x + x;\n    }\n\n"
                + "    int a() {\n        return work(base);\n    }\n\n    int b() {\n        return work(base);\n    }\n}\n");
        apply("Work", "inline_parameter", "x) {", 0, 1, "");
        String work = read("Work");
        assertTrue(work.contains("int work() {\n        final int x = base;\n        return x + x;\n    }"), work);
        assertTrue(work.contains("return work();"), work);
    }

    @Test
    void refusesToMoveAnExpressionWithSideEffectsIntoTheMethod() throws Exception {
        commit("Work", "package org.example;\n\npublic class Work {\n\n    int base;\n\n    int next() {\n        return base++;\n    }\n\n"
                + "    int work(final int x) {\n        return x + x;\n    }\n\n"
                + "    int a() {\n        return work(next());\n    }\n\n    int b() {\n        return work(next());\n    }\n}\n");
        String message = refused("Work", "inline_parameter", "x) {", 0, 1, "");
        assertTrue(message.contains("SideEffectChecker"), message);
        assertTrue(read("Work").contains("work(next())"), "nothing changed");
    }

    // A record made before inline-parameter= replays the "same value" inspection's pieces.
    @Test
    void aRecordWithoutTheInlineParameterSettingUsesTheInspection() throws Exception {
        engine.adoptRecordedConfig("model=static;imports=unused-in-changed-files;code-style=op-file;constants=jls-15.29");
        try {
            commit("Ctx", String.format(CTX, "null"));
            assertRefused(refused("Ctx", "inline_parameter", "timeout) {", 0, 7, ""), "does not report 'timeout'");
            commit("Wrap", String.format(WRAP, "true"));
            assertRefused(refused("Wrap", "inline_parameter", "timeout)", 0, 7, ""), "does not report 'timeout'");
            commit("Wrap", String.format(WRAP, "false"));
            apply("Wrap", "inline_parameter", "timeout)", 0, 7, "");
            assertTrue(read("Wrap").contains("return wrap(e);"), read("Wrap"));
        } finally {
            baseline();
        }
    }

    @Test
    void refusesToInlineAParameterOfAMethodInAHierarchy() throws Exception {
        commit("Base", "package org.example;\n\npublic class Base {\n\n    int m(final int x) {\n        return x;\n    }\n\n"
                + "    int use() {\n        return m(1);\n    }\n}\n",
                "Sub", "package org.example;\n\npublic class Sub extends Base {\n\n    @Override\n    int m(final int x) {\n        return 2;\n    }\n}\n");
        String message = refused("Base", "inline_parameter", "x) {", 0, 1, "");
        assertTrue(message.contains("hierarch"), message);
    }

    @Test
    void replacesAnIfReturnAndTheFollowingReturnWithAConditional() throws Exception {
        commit("Foo", "package org.example;\n\npublic class Foo {\n\n    static Long start(final Long ms) {\n"
                + "        if (ms != null) {\n            return ms + 1;\n        }\n        return null;\n    }\n}\n");
        apply("Foo", "if_to_conditional", "if (ms", 0, 2, "");
        String foo = read("Foo");
        assertTrue(foo.contains("static Long start(final Long ms) {\n        return ms != null ? ms + 1 : null;\n    }"), foo);
    }

    @Test
    void refusesAnIfIntelliJCannotTurnIntoAConditional() throws Exception {
        commit("Foo", "package org.example;\n\npublic class Foo {\n\n    int n;\n\n    void m(final boolean c) {\n"
                + "        if (c) {\n            n++;\n            n++;\n        }\n    }\n}\n");
        String message = refused("Foo", "if_to_conditional", "if (c", 0, 2, "");
        assertTrue(message.contains("offers no"), message);
    }

    @Test
    void refusesAnIfIntelliJWouldTurnIntoABooleanExpression() throws Exception {
        commit("Foo", "package org.example;\n\npublic class Foo {\n\n    boolean m(final boolean c, final boolean d) {\n"
                + "        if (c) {\n            return d;\n        }\n        return false;\n    }\n}\n");
        String message = refused("Foo", "if_to_conditional", "if (c", 0, 2, "");
        assertTrue(message.contains("not 'Replace 'if else' with '?:''"), message);
    }

    // Phase A's startTimeout(null) inside this(...): a method with an if/return body cannot be inlined where no
    // statement can go, a one-expression body can. if_to_conditional, then inline_method, then
    // simplify_literal_condition on the null != null that inlining leaves, one op after the other in the same tree (the
    // middle state passes null to a long parameter and would not compile; only the end is gated).
    @Test
    void chainsIfToConditionalInlineAndSimplifyInsideThisCall() throws Exception {
        commit("Foo", "package org.example;\n\nimport javax.annotation.Nullable;\n\npublic class Foo {\n\n    private final String deadline;\n\n"
                + "    Foo(@Nullable final String deadline) {\n        this.deadline = deadline;\n    }\n\n"
                + "    Foo() {\n        this(start(null));\n    }\n\n"
                + "    Foo(final long ms) {\n        this(start(ms));\n    }\n\n"
                + "    static String start(final Long ms) {\n        if (ms != null) {\n            return describe(ms);\n        }\n"
                + "        return null;\n    }\n\n"
                + "    static String describe(final long ms) {\n        return ms + \"ms\";\n    }\n}\n");
        apply("Foo", "if_to_conditional", "if (ms", 0, 2, "");
        apply("Foo", "inline_method", "start(final", 0, 5, "");
        String inlined = read("Foo");
        assertTrue(inlined.contains("this(null != null ? describe(null) : null);"), inlined);
        apply("Foo", "simplify_literal_condition", "null != null ?", 0, 1, "");
        String foo = read("Foo");
        assertTrue(foo.contains("Foo() {\n        this(null);\n    }"), foo);
        assertTrue(foo.contains("this((Long) ms != null ? describe(ms) : null);"), "IntelliJ keeps the boxing of the long\n" + foo);
    }

    @Test
    void inlinesAnAliasKeepingTheInitializersName() throws Exception {
        commit("Ctx", "package org.example;\n\npublic class Ctx {\n}\n",
                "Foo", "package org.example;\n\npublic class Foo {\n\n    int use(final Ctx c) {\n        return 1;\n    }\n\n"
                + "    int m(final Ctx b) {\n        final Ctx a = b;\n        return use(a) + use(a);\n    }\n}\n");
        apply("Foo", "inline_variable", "a = b", 0, 1, "");
        String foo = read("Foo");
        assertTrue(foo.contains("int m(final Ctx b) {\n        return use(b) + use(b);\n    }"), foo);
    }

    // The alias chooser is answered only when the variable it would keep is not changed before the alias's last use.
    @Test
    void refusesToInlineAnAliasWhoseInitializerIsReassigned() throws Exception {
        commit("Ctx", "package org.example;\n\npublic class Ctx {\n}\n",
                "Foo", "package org.example;\n\npublic class Foo {\n\n    int use(final Ctx c) {\n        return 1;\n    }\n\n"
                + "    int m(Ctx b, final Ctx other) {\n        final Ctx a = b;\n        b = other;\n        return use(a) + use(b);\n    }\n}\n");
        String message = refused("Foo", "inline_variable", "a = b", 0, 1, "");
        assertTrue(message.contains("REFACTORING_CONFLICT") && message.contains("would need a decision"), message);
        assertTrue(read("Foo").contains("final Ctx a = b;"), "nothing was changed");
    }

    // Phase A's getTimeout: null == null ? null : convert(null) in a return, which SimplifyBooleanExpressionFix does not
    // offer to collapse to its null branch (a return of a reference type is a NullabilityProblemKind context); as an if
    // statement it does.
    @Test
    void chainsConditionalToIfAndSimplifyForANullBranchInAReturn() throws Exception {
        commit("Foo", "package org.example;\n\nimport java.util.concurrent.TimeUnit;\n\nimport static java.util.concurrent.TimeUnit.MILLISECONDS;\n\n"
                + "public class Foo {\n\n    Long get(final TimeUnit unit) {\n        Long ms = null;\n"
                + "        return ms == null ? null : unit.convert(ms, MILLISECONDS);\n    }\n}\n");
        apply("Foo", "inline_variable", "ms = null", 0, 2, "");
        String inlined = read("Foo");
        assertTrue(inlined.contains("return null == null ? null : unit.convert(null, MILLISECONDS);"), inlined);
        assertRefused(refused("Foo", "simplify_literal_condition", "null == null ?", 0, 1, ""), "not available");
        apply("Foo", "conditional_to_if", "? null :", 0, 1, "");
        String ifs = read("Foo");
        assertTrue(ifs.contains("if (null == null)"), ifs);
        apply("Foo", "simplify_literal_condition", "if (null", 0, 2, "");
        String foo = read("Foo");
        assertTrue(foo.contains("Long get(final TimeUnit unit) {\n        return null;\n    }"), foo);
        assertFalse(foo.contains("MILLISECONDS"), "the static import it no longer uses goes\n" + foo);
    }

    private static final String CONDITIONAL_ASSIGNMENT = "package org.example;\n\npublic class Foo {\n\n"
            + "    int pick(final boolean c) {\n        int x;\n        x = c ? 1 : 2;\n        return x;\n    }\n\n"
            + "    Long get(final Long ms) {\n        return null == null ? null : ms;\n    }\n}\n";

    // conditional-to-if=braces: both branches of the if statement conditional_to_if creates get braces from IntelliJ's
    // "Control flow statement without braces" fix; simplify_literal_condition of such an if still leaves the branch's
    // statements.
    @Test
    void conditionalToIfPutsBracesAroundBothBranches() throws Exception {
        engine.adoptRecordedConfig(CURRENT);
        try {
            commit("Foo", CONDITIONAL_ASSIGNMENT);
            apply("Foo", "conditional_to_if", "? 1", 0, 1, "");
            apply("Foo", "conditional_to_if", "? null", 0, 1, "");
            String ifs = read("Foo");
            assertTrue(ifs.contains("        if (c) {\n            x = 1;\n        } else {\n            x = 2;\n        }\n"), ifs);
            apply("Foo", "simplify_literal_condition", "if (null", 0, 2, "");
            String foo = read("Foo");
            assertTrue(foo.contains("    Long get(final Long ms) {\n        return null;\n    }"), foo);
        } finally {
            baseline();
        }
        engine.adoptRecordedConfig(CURRENT.replace(";conditional-to-if=braces", ""));
        try {
            commit("Foo", CONDITIONAL_ASSIGNMENT);
            apply("Foo", "conditional_to_if", "? 1", 0, 1, "");
            String ifs = read("Foo");
            assertTrue(ifs.contains("        if (c) x = 1;\n        else x = 2;\n"), ifs);
        } finally {
            baseline();
        }
    }

    @Test
    void refusesAConditionalWhereNoStatementCanGo() throws Exception {
        commit("Foo", "package org.example;\n\npublic class Foo {\n\n    Foo(final String s) {\n    }\n\n"
                + "    Foo(final boolean b) {\n        this(b ? \"x\" : \"y\");\n    }\n}\n");
        String message = refused("Foo", "conditional_to_if", "? \"x\"", 0, 1, "");
        assertTrue(message.contains("offers no"), message);
    }

    // IntelliJ does not offer to leave a ?:'s null branch as the argument of a parameter not annotated @Nullable.
    @Test
    void refusesToLeaveANullArgumentForAParameterNotAnnotatedNullable() throws Exception {
        commit("Foo", "package org.example;\n\npublic class Foo {\n\n    Foo(final String s) {\n    }\n\n"
                + "    Foo() {\n        this(null != null ? \"x\" : null);\n    }\n}\n");
        String message = refused("Foo", "simplify_literal_condition", "null != null ?", 0, 1, "");
        assertTrue(message.contains("not annotated @Nullable"), message);
    }

    @Test
    void inlinesAConstantFieldEverywhereAndDeletesIt() throws Exception {
        commit("Foo", "package org.example;\n\npublic class Foo {\n\n    static final int LIMIT = 5;\n\n"
                + "    int a() {\n        return LIMIT;\n    }\n}\n",
                "Other", "package org.example;\n\npublic class Other {\n\n    int b() {\n        return Foo.LIMIT + 1;\n    }\n}\n");
        apply("Foo", "inline_field", "LIMIT", 0, 5, "");
        assertFalse(read("Foo").contains("LIMIT"), read("Foo"));
        assertTrue(read("Foo").contains("return 5;"), read("Foo"));
        assertTrue(read("Other").contains("return 5 + 1;"), read("Other"));
    }

    @Test
    void refusesToInlineAFieldThatIsWrittenElsewhere() throws Exception {
        commit("Foo", "package org.example;\n\npublic class Foo {\n\n    private int limit = 5;\n\n"
                + "    void setLimit(final int value) {\n        limit = value;\n    }\n\n    int a() {\n        return limit;\n    }\n}\n");
        String message = refused("Foo", "inline_field", "limit =", 0, 5, "");
        assertTrue(message.contains("is written"), message);
        assertTrue(read("Foo").contains("private int limit = 5;"), "nothing was changed");
    }

    @Test
    void refusesToInlineAFieldWithoutInitializerOrUse() throws Exception {
        commit("Foo", "package org.example;\n\npublic class Foo {\n\n    int bare;\n    int unused = 3;\n}\n");
        assertRefused(refused("Foo", "inline_field", "bare", 0, 4, ""), "no initializer");
        assertRefused(refused("Foo", "inline_field", "unused", 0, 6, ""), "never used");
    }

    private static final String SILLY = "package org.example;\n\npublic class Foo {\n\n    int count;\n    volatile int seen;\n    int[] values = new int[2];\n\n"
            + "    int run(final int other) {\n        count = count;\n        this.count = this.count;\n        values[0] = values[0];\n"
            + "        count = other;\n        seen = seen;\n        int y = (count = count);\n        return y;\n    }\n}\n";

    @Test
    void removesSelfAssignmentsIntelliJReports() throws Exception {
        commit("Foo", SILLY);
        apply("Foo", "remove_self_assignment", "count = count;", 6, 1, "");
        apply("Foo", "remove_self_assignment", "this.count = this.count;", 11, 1, "");
        apply("Foo", "remove_self_assignment", "values[0] = values[0];", 10, 1, "");
        String foo = read("Foo");
        assertFalse(foo.contains("count = count;\n        this") || foo.contains("this.count = this.count") || foo.contains("values[0] = values[0]"), foo);
        assertTrue(foo.contains("count = other;") && foo.contains("seen = seen;") && foo.contains("(count = count)"), foo);
    }

    @Test
    void refusesWhatIsNotASelfAssignmentOrCannotJustGo() throws Exception {
        commit("Foo", SILLY);
        assertRefused(refused("Foo", "remove_self_assignment", "count = other;", 6, 1, ""), "does not report");
        assertRefused(refused("Foo", "remove_self_assignment", "seen = seen;", 5, 1, ""), "volatile");
        assertRefused(refused("Foo", "remove_self_assignment", "(count = count)", 7, 1, ""), "value is used");
        assertRefused(refused("Foo", "remove_self_assignment", "count = count;", 0, 5, ""), "RANGE_NOT_RESOLVED");
        assertTrue(read("Foo").equals(SILLY), "nothing was changed");
    }

    private static final String EMPTY_IFS = "package org.example;\n\npublic class Foo {\n\n    boolean flag;\n    int calls;\n\n"
            + "    boolean next() {\n        return ++calls > 0;\n    }\n\n    boolean pure() {\n        return flag;\n    }\n\n"
            + "    void run() {\n        if (flag) {\n        }\n        if (pure()) {\n        }\n        if (next()) {\n        }\n"
            + "        if (flag) {\n        } else {\n            calls = 1;\n        }\n        if (flag) {\n            // kept for later\n        }\n    }\n}\n";

    @Test
    void removesAnEmptyIfWhoseConditionHasNoSideEffects() throws Exception {
        commit("Foo", EMPTY_IFS);
        apply("Foo", "remove_empty_if", "if (flag) {\n        }\n        if (pure", 0, 2, "");
        apply("Foo", "remove_empty_if", "if (pure()) {", 0, 2, "");
        String foo = read("Foo");
        assertFalse(foo.contains("if (pure())"), foo);
        assertEquals(1, foo.split("if \\(flag\\) \\{\\n        \\} else", -1).length - 1, foo);
        assertTrue(foo.contains("if (next())") && foo.contains("kept for later"), foo);
    }

    @Test
    void refusesAnEmptyIfIntelliJWouldNotJustDelete() throws Exception {
        commit("Foo", EMPTY_IFS);
        assertRefused(refused("Foo", "remove_empty_if", "if (next())", 0, 2, ""), "may have side effects");
        assertRefused(refused("Foo", "remove_empty_if", "if (flag) {\n        } else", 0, 2, ""), "else branch");
        assertRefused(refused("Foo", "remove_empty_if", "if (flag) {\n            // kept", 0, 2, ""), "contains a comment");
        assertEquals(EMPTY_IFS, read("Foo"), "nothing was changed");
    }

    private static final String GROOVY_FOO = "package org.example;\n\npublic class Foo {\n\n"
            + "    int work(final int used, final int unread) {\n        return used;\n    }\n\n"
            + "    int getLimit() {\n        return 1;\n    }\n}\n";

    private static String groovySpec(final String body) {
        return "package org.example\n\nclass Spec {\n\n" + body + "}\n";
    }

    @Test
    void removesAParameterAndTheArgumentOfATypedGroovyCall() throws Exception {
        commit("Foo", GROOVY_FOO, "Spec.groovy", groovySpec("    int run(final Foo foo) {\n        return foo.work(1, 2)\n    }\n"));
        apply("Foo", "remove_parameter", "unread", 0, 6, "");
        assertTrue(read("Foo").contains("int work(final int used) {"), read("Foo"));
        assertTrue(readFile("Spec.groovy").contains("return foo.work(1)\n"), readFile("Spec.groovy"));
    }

    @Test
    void safeDeletesAnUnreadParameterAndTheArgumentOfATypedGroovyCall() throws Exception {
        commit("Foo", GROOVY_FOO, "Spec.groovy", groovySpec("    int run(final Foo foo) {\n        return foo.work(1, 2)\n    }\n"));
        apply("Foo", "safe_delete", "unread", 0, 6, "");
        assertTrue(readFile("Spec.groovy").contains("return foo.work(1)\n"), readFile("Spec.groovy"));
    }

    @Test
    void reordersParametersAndTheArgumentsOfATypedGroovyCall() throws Exception {
        commit("Foo", GROOVY_FOO, "Spec.groovy", groovySpec("    int run(final Foo foo) {\n        return foo.work(1, 2)\n    }\n"));
        apply("Foo", "change_signature", "work", 0, 4, ",\"order\":[\"unread\",\"used\"]");
        assertTrue(readFile("Spec.groovy").contains("return foo.work(2, 1)\n"), readFile("Spec.groovy"));
    }

    @Test
    void renamesAMethodAndItsTypedGroovyCall() throws Exception {
        commit("Foo", GROOVY_FOO, "Spec.groovy", groovySpec("    int run(final Foo foo) {\n        return foo.work(1, 2)\n    }\n"));
        apply("Foo", "rename", "work", 0, 4, ",\"newName\":\"labour\"");
        assertTrue(readFile("Spec.groovy").contains("return foo.labour(1, 2)\n"), readFile("Spec.groovy"));
    }

    // An untyped call is a mention no processor resolves: the member's identifier in a Groovy file, not a reference.
    @Test
    void refusesAnUntypedGroovyCallItCouldNotRewrite() throws Exception {
        commit("Foo", GROOVY_FOO, "Spec.groovy", groovySpec("    int run(def foo) {\n        return foo.work(1, 2)\n    }\n"));
        String message = refused("Foo", "remove_parameter", "unread", 0, 6, "");
        assertTrue(message.contains("Spec.groovy:6") && message.contains("Groovy code that could reach it"), message);
        assertRefused(refused("Foo", "rename", "work", 0, 4, ",\"newName\":\"labour\""), "Spec.groovy:6");
        assertTrue(read("Foo").contains("int work(final int used, final int unread)"), "nothing was changed");
    }

    // A constructor's identifier is its class's name, so the class name in Groovy is a mention only where a call
    // follows.
    @Test
    void removesAConstructorParameterAndTheArgumentOfAGroovyNew() throws Exception {
        commit("Ctx", "package org.example;\n\npublic class Ctx {\n\n    Ctx(final int size, final Long unread) {\n    }\n}\n",
                "Spec.groovy", groovySpec("    Ctx make() {\n        return new Ctx(1, null)\n    }\n\n    Ctx typed(final Ctx c) {\n        return c\n    }\n"));
        apply("Ctx", "remove_parameter", "unread", 0, 6, "");
        assertTrue(readFile("Spec.groovy").contains("return new Ctx(1)\n"), readFile("Spec.groovy"));
    }

    // A Groovy call that IntelliJ resolves to another overload is not a mention of the member being changed.
    @Test
    void aGroovyNewOfAnotherConstructorOverloadIsNotAMention() throws Exception {
        commit("Ctx", "package org.example;\n\npublic class Ctx {\n\n    public Ctx(final int size) {\n        this(size, null, \"\");\n    }\n\n"
                        + "    Ctx(final int size, final Long unread, final String name) {\n    }\n}\n",
                "Spec.groovy", groovySpec("    Ctx make() {\n        return new Ctx(1)\n    }\n"));
        apply("Ctx", "remove_parameter", "unread", 0, 6, "");
        assertTrue(readFile("Spec.groovy").contains("return new Ctx(1)\n"), readFile("Spec.groovy"));
    }

    @Test
    void refusesToInlineAMethodAGroovyInteractionUses() throws Exception {
        commit("Foo", GROOVY_FOO, "Spec.groovy", groovySpec("    int run(final Foo foo) {\n        return foo.getLimit()\n    }\n"));
        String message = refused("Foo", "inline_method", "getLimit", 0, 8, "");
        assertTrue(message.contains("is used outside Java") && message.contains("Spec.groovy:6"), message);
    }

    private static final String CRYPT = "package org.example;\n\npublic class Crypt {\n\n    public String encrypt(final String data, final Object timeout) {\n"
            + "        return data + (timeout == null ? \"\" : timeout);\n    }\n}\n";

    private static final String CRYPT_USER = "package org.example;\n\npublic class User {\n\n    String go(final Crypt crypt) {\n"
            + "        return crypt.encrypt(\"a\", null) + crypt.encrypt(\"b\", null);\n    }\n}\n";

    @Test
    void inlinesAParameterWhoseGroovyCallersPassTheSameConstantOrAWildcard() throws Exception {
        commit("Crypt", CRYPT, "User", CRYPT_USER, "Spec.groovy", groovySpec("    def run(Crypt crypt) {\n"
                + "        1 * crypt.encrypt('a', null) >> 'x'\n        1 * crypt.encrypt(_, _) >> 'y'\n"
                + "        0 * crypt.encrypt('c', null)\n    }\n"));
        apply("Crypt", "inline_parameter", "timeout)", 0, 7, "");
        String crypt = read("Crypt");
        assertTrue(crypt.contains("public String encrypt(final String data) {") && crypt.contains("(null == null ?"), crypt);
        assertTrue(read("User").contains("crypt.encrypt(\"a\") + crypt.encrypt(\"b\")"), read("User"));
        String spec = readFile("Spec.groovy");
        assertTrue(spec.contains("1 * crypt.encrypt('a') >> 'x'") && spec.contains("1 * crypt.encrypt(_) >> 'y'")
                && spec.contains("0 * crypt.encrypt('c')"), spec);
    }

    @Test
    void refusesToInlineAParameterWhenAGroovyCallerPassesAnotherValue() throws Exception {
        String spec = groovySpec("    def run(Crypt crypt) {\n        1 * crypt.encrypt('a', null) >> 'x'\n"
                + "        1 * crypt.encrypt('b', 5) >> 'y'\n    }\n");
        commit("Crypt", CRYPT, "User", CRYPT_USER, "Spec.groovy", spec);
        String message = refused("Crypt", "inline_parameter", "timeout)", 0, 7, "");
        assertTrue(message.contains("Spec.groovy:7") && message.contains("passes 5 where every Java call passes null"), message);
        assertTrue(!message.contains("Spec.groovy:6"), message);
        assertEquals(spec, readFile("Spec.groovy"));
        assertTrue(read("Crypt").contains("final Object timeout"), "nothing was changed");
    }

    @Test
    void refusesToInlineAParameterWhenAGroovyUsageIsNotACall() throws Exception {
        commit("Crypt", CRYPT, "User", CRYPT_USER, "Spec.groovy", groovySpec("    def run(Crypt crypt) {\n        def pointer = crypt.&encrypt\n    }\n"));
        String message = refused("Crypt", "inline_parameter", "timeout)", 0, 7, "");
        assertTrue(message.contains("Spec.groovy:6") && message.contains("not a call"), message);
    }

    @Test
    void refusesToInlineAParameterWhenAnUntypedGroovyCallCouldReachIt() throws Exception {
        commit("Crypt", CRYPT, "User", CRYPT_USER, "Spec.groovy", groovySpec("    def run(def crypt) {\n        crypt.encrypt('a', null)\n    }\n"));
        String message = refused("Crypt", "inline_parameter", "timeout)", 0, 7, "");
        assertTrue(message.contains("Spec.groovy:6") && message.contains("Groovy code that could reach it"), message);
    }

    // A record made before non-java= refuses every Groovy usage of the method, as inline_parameter always did.
    @Test
    void aRecordWithoutTheNonJavaSettingRefusesAGroovyCallerOfAnInlinedParameter() throws Exception {
        engine.adoptRecordedConfig("model=static;imports=unused-in-changed-files;code-style=op-file;constants=jls-15.29;inline-parameter=handler");
        try {
            commit("Crypt", CRYPT, "User", CRYPT_USER, "Spec.groovy", groovySpec("    def run(Crypt crypt) {\n        1 * crypt.encrypt('a', null)\n    }\n"));
            String message = refused("Crypt", "inline_parameter", "timeout)", 0, 7, "");
            assertTrue(message.contains("is used outside Java") && message.contains("Spec.groovy:6"), message);
        } finally {
            baseline();
        }
    }

    // A Groovy declaration of the same name (a method, a local) introduces a name; it is not a use of the member.
    @Test
    void aGroovyDeclarationOfTheSameNameIsNotAMention() throws Exception {
        commit("Foo", GROOVY_FOO, "Other.groovy", "package org.example\n\nclass Other {\n\n    int work(a, b) {\n        def unread = a\n"
                + "        return unread\n    }\n}\n");
        apply("Foo", "remove_parameter", "unread", 0, 6, "");
        assertTrue(read("Foo").contains("int work(final int used) {"), read("Foo"));
    }

    @Test
    void aGroovyVariableOfTheSameNameIsNotAMention() throws Exception {
        commit("Foo", GROOVY_FOO, "Other.groovy", "package org.example\n\nclass Other {\n\n    def work = 0\n\n    int local() {\n"
                + "        def work = 1\n        work = 2\n        return work\n    }\n\n"
                + "    int param(int work) {\n        work = work + 1\n        return work\n    }\n\n"
                + "    int field() {\n        work = 3\n        return this.work\n    }\n}\n");
        apply("Foo", "remove_parameter", "unread", 0, 6, "");
        assertTrue(read("Foo").contains("int work(final int used) {"), read("Foo"));
    }

    // A qualifier Groovy types as something unrelated to the declaring class cannot reach the member; an untyped one
    // could.
    @Test
    void aGroovyCallOnAnUnrelatedTypedQualifierIsNotAMention() throws Exception {
        commit("Foo", GROOVY_FOO, "Other.groovy", "package org.example\n\nclass Other {\n\n"
                + "    def run(String text, List<String> list) {\n        text.work(1, 2)\n        list.work(3, 4)\n    }\n}\n");
        apply("Foo", "remove_parameter", "unread", 0, 6, "");
        assertTrue(read("Foo").contains("int work(final int used) {"), read("Foo"));
    }

    @Test
    void refusesAGroovyCallOnAQualifierThatCouldBeTheDeclaringType() throws Exception {
        commit("Foo", GROOVY_FOO, "Other.groovy", "package org.example\n\nclass Other {\n\n"
                + "    def run(String text, Object any) {\n        text.work(1, 2)\n        any.work(3, 4)\n    }\n}\n");
        String message = refused("Foo", "remove_parameter", "unread", 0, 6, "");
        assertTrue(message.contains("Other.groovy:7") && !message.contains("Other.groovy:6"), message);
    }

    // A Groovy comment or string (a Spock feature name) is not code.
    @Test
    void aGroovyCommentOrStringMentionIsNotAMention() throws Exception {
        commit("Foo", GROOVY_FOO, "Other.groovy", "package org.example\n\n// work is mentioned here\nclass Other {\n\n"
                + "    def 'should work with two arguments'() {\n        expect:\n        'work' == \"work ${1}\".substring(0, 4)\n    }\n}\n");
        apply("Foo", "remove_parameter", "unread", 0, 6, "");
        assertTrue(read("Foo").contains("int work(final int used) {"), read("Foo"));
    }

    // Groovy ignores access levels and types, so only a file that can name the class or sits in its package can reach
    // it.
    @Test
    void anUntypedGroovyCallInAnUnrelatedPackageIsNotAMention() throws Exception {
        baseline();
        commit("Foo", GROOVY_FOO, "other/Unrelated.groovy", "package org.unrelated\n\nclass Unrelated {\n\n"
                + "    int run(def thing) {\n        return thing.work(1, 2)\n    }\n}\n");
        apply("Foo", "remove_parameter", "unread", 0, 6, "");
        assertTrue(read("Foo").contains("int work(final int used) {"), read("Foo"));
        assertEquals(List.of(), engine.additionalGateFiles(), "Groovy is never a gate file");
    }

    @Test
    void anUntypedGroovyCallInAFileThatImportsTheClassIsAMention() throws Exception {
        commit("Foo", GROOVY_FOO, "other/Importer.groovy", "package org.unrelated\n\nimport org.example.Foo\n\nclass Importer {\n\n"
                + "    int run(def thing) {\n        return thing.work(1, 2)\n    }\n}\n");
        String message = refused("Foo", "remove_parameter", "unread", 0, 6, "");
        assertTrue(message.contains("Importer.groovy:8"), message);
    }

    @Test
    void anUntypedGroovyCallInAFileThatNamesASubtypeIsAMention() throws Exception {
        commit("Foo", GROOVY_FOO, "Sub", "package org.sub;\n\npublic class Sub extends org.example.Foo {\n}\n",
                "other/Namer.groovy", "package org.unrelated\n\nclass Namer {\n\n    Object make() {\n        return new org.sub.Sub()\n    }\n\n"
                + "    int run(def thing) {\n        return thing.work(1, 2)\n    }\n}\n");
        String message = refused("Foo", "remove_parameter", "unread", 0, 6, "");
        assertTrue(message.contains("Namer.groovy:10"), message);
    }

    // Kotlin is resolved by IntelliJ's own (K2) reference search where it can, and then rewritten like Groovy; a mention
    // it does not resolve, and every Scala one (no Scala plugin), is no refusal: the compile gate compiles the project
    // of the file instead.
    @Test
    void aKotlinUsageIsRewrittenAndAScalaMentionGatesItsFile() throws Exception {
        baseline();
        commit("Foo", GROOVY_FOO, "Use.kt", "package org.example\n\nclass Use(private val foo: Foo) {\n    fun run() = foo.work(1, 2)\n}\n",
                "Wrapper.scala", "package org.example\n\nclass Wrapper(foo: Foo) {\n  /** Calls work. */\n  def run(): Int = foo.work(1, 2)\n}\n",
                "Unrelated.kt", "package org.example\n\nfun unrelated() = 1\n");
        apply("Foo", "remove_parameter", "unread", 0, 6, "");
        assertTrue(read("Foo").contains("int work(final int used) {"), read("Foo"));
        assertTrue(readFile("Use.kt").contains("fun run() = foo.work(1)\n"), readFile("Use.kt"));
        assertEquals(List.of(DIR + "Wrapper.scala"), engine.additionalGateFiles());
    }

    @Test
    void refusesToInlineAMethodAKotlinFileCalls() throws Exception {
        commit("Foo", GROOVY_FOO, "Use.kt", "package org.example\n\nclass Use(private val foo: Foo) {\n    fun run() = foo.getLimit()\n}\n");
        String message = refused("Foo", "inline_method", "getLimit", 0, 8, "");
        assertTrue(message.contains("is used outside Java") && message.contains("Use.kt:4"), message);
    }

    // Base and its overriders, in an internal package (the public-API guard does not stop the deletion).
    private static final String HOOKED = "package org.example.internal;\n\npublic class Base {\n\n    public void hook() {\n    }\n\n"
            + "    public int kept() {\n        return 1;\n    }\n}\n";
    private static final String HOOKED_BASE = DIR + "internal/Base.java";

    @Test
    void safeDeleteWithOverridersDeletesAKotlinOverrider() throws Exception {
        engine.adoptRecordedConfig(CURRENT);
        try {
            commit("internal/Base", HOOKED, "internal/Sub.kt", "package org.example.internal\n\nclass Sub : Base() {\n"
                    + "    override fun hook() {\n    }\n\n    fun other() = kept()\n}\n");
            String without = refusedAt(HOOKED_BASE, "Base", "safe_delete", "hook", 0, 4, "");
            assertTrue(without.contains("overriding/implementing method(s)") && without.contains("org.example.internal.Sub"), without);
            applyAt(HOOKED_BASE, "Base", "safe_delete", "hook", 0, 4, ",\"includeOverriders\":true");
            assertFalse(readAt(HOOKED_BASE).contains("hook"), readAt(HOOKED_BASE));
            // Kotlin's Safe Delete leaves the blank line that followed the function (Java's blank-line handling is Java
            // only).
            assertEquals("package org.example.internal\n\nclass Sub : Base() {\n\n    fun other() = kept()\n}\n",
                    readFile("internal/Sub.kt"));
        } finally {
            baseline();
        }
    }

    @Test
    void safeDeleteRefusesAMethodAScalaFileMayOverride() throws Exception {
        engine.adoptRecordedConfig(CURRENT);
        try {
            commit("internal/Base", HOOKED, "internal/Sub.scala", "package org.example.internal\n\nclass Sub extends Base {\n"
                    + "  override def hook(): Unit = {}\n}\n");
            String message = refusedAt(HOOKED_BASE, "Base", "safe_delete", "hook", 0, 4, "");
            assertTrue(message.contains("a Scala file declares 'def hook'") && message.contains("Sub.scala:4"), message);
            assertEquals(HOOKED, readAt(HOOKED_BASE), "nothing was changed");
        } finally {
            baseline();
        }
    }

    @Test
    void theScalaGuardRefusesOnlyTypesThatExtendTheMethodsClass() throws Exception {
        engine.adoptRecordedConfig(CURRENT);
        try {
            commit("internal/Base", HOOKED, "internal/Other.scala", "package org.example.internal\n\n// class Fake extends Base { def hook() }\n"
                    + "class Other(base: Base) {\n  def hook(): Unit = {}\n}\n");
            applyAt(HOOKED_BASE, "Base", "safe_delete", "hook", 0, 4, ",\"includeOverriders\":true");
            assertFalse(readAt(HOOKED_BASE).contains("hook"), readAt(HOOKED_BASE));
        } finally {
            baseline();
        }
        engine.adoptRecordedConfig(CURRENT);
        try {
            commit("internal/Base", HOOKED, "internal/Mixed.scala", "package org.example.internal\n\ntrait Hooks {\n  def hook(): Unit = {}\n}\n\n"
                    + "class Mixed extends Base with Hooks\n");
            String message = refusedAt(HOOKED_BASE, "Base", "safe_delete", "hook", 0, 4, ",\"includeOverriders\":true");
            assertTrue(message.contains("a Scala file declares 'def hook'") && message.contains("Mixed.scala:4"), message);
        } finally {
            baseline();
        }
    }

    // A record made before foreign-overriders= leaves the Kotlin overrider in place and only gates a Scala one.
    @Test
    void aRecordWithoutTheForeignOverridersSettingLeavesAKotlinOverrider() throws Exception {
        engine.adoptRecordedConfig(CURRENT.replace(";foreign-overriders=kotlin", ""));
        try {
            commit("internal/Base", HOOKED, "internal/Sub.kt", "package org.example.internal\n\nclass Sub : Base() {\n"
                    + "    override fun hook() {\n    }\n}\n");
            applyAt(HOOKED_BASE, "Base", "safe_delete", "hook", 0, 4, ",\"includeOverriders\":true");
            assertTrue(readFile("internal/Sub.kt").contains("override fun hook()"), readFile("internal/Sub.kt"));
            commit("internal/Base", HOOKED, "internal/Sub.scala", "package org.example.internal\n\nclass Sub extends Base {\n"
                    + "  override def hook(): Unit = {}\n}\n");
            applyAt(HOOKED_BASE, "Base", "safe_delete", "hook", 0, 4, "");
            assertFalse(readAt(HOOKED_BASE).contains("hook"), readAt(HOOKED_BASE));
        } finally {
            baseline();
        }
    }

    private static final String KOTLIN_USE = "../../../kotlin/org/example/Use.kt";

    // A Kotlin-only source directory is a source root of the model, so IntelliJ resolves the Kotlin file in it.
    @Test
    void aKotlinFileInAKotlinOnlySourceDirectoryIsResolvedAndRewritten() throws Exception {
        baseline();
        commit("Foo", GROOVY_FOO, KOTLIN_USE, "package org.example\n\nclass Use(private val foo: Foo) {\n    fun run() = foo.work(1, 2)\n}\n");
        apply("Foo", "remove_parameter", "unread", 0, 6, "");
        assertTrue(readFile(KOTLIN_USE).contains("fun run() = foo.work(1)\n"), readFile(KOTLIN_USE));
        assertEquals(List.of(), engine.additionalGateFiles());
    }

    // A record made before kotlin-roots= replays the model of then: the Kotlin file sees nothing, so it is only gated.
    @Test
    void aRecordWithoutTheKotlinRootsSettingOnlyGatesAKotlinOnlySourceDirectory() throws Exception {
        engine.adoptRecordedConfig("model=static;imports=unused-in-changed-files;code-style=op-file;constants=jls-15.29;"
                + "inline-parameter=handler;non-java=ide-rewrite");
        try {
            commit("Foo", GROOVY_FOO, KOTLIN_USE, "package org.example\n\nclass Use(private val foo: Foo) {\n    fun run() = foo.work(1, 2)\n}\n");
            apply("Foo", "remove_parameter", "unread", 0, 6, "");
            assertTrue(readFile(KOTLIN_USE).contains("fun run() = foo.work(1, 2)\n"), readFile(KOTLIN_USE));
            assertEquals(List.of("src/main/kotlin/org/example/Use.kt"), engine.additionalGateFiles());
        } finally {
            baseline();
        }
    }

    @Test
    void aKotlinMentionOfAnotherWordInTheSameFileGatesNothing() throws Exception {
        baseline();
        commit("Foo", GROOVY_FOO, "Use.kt", "package org.example\n\nclass Use(private val foo: Foo) {\n    fun run() = foo.working(1, 2)\n}\n");
        apply("Foo", "remove_parameter", "unread", 0, 6, "");
        assertEquals(List.of(), engine.additionalGateFiles());
    }

    // A record made before non-java= refuses every resolved usage outside Java (and does not look for mentions).
    @Test
    void aRecordWithoutTheNonJavaSettingRefusesAResolvedGroovyUsage() throws Exception {
        engine.adoptRecordedConfig("model=static;imports=unused-in-changed-files;code-style=op-file;constants=jls-15.29;inline-parameter=handler");
        try {
            commit("Foo", GROOVY_FOO, "Spec.groovy", groovySpec("    int run(final Foo foo) {\n        return foo.work(1, 2)\n    }\n"));
            String message = refused("Foo", "remove_parameter", "unread", 0, 6, "");
            assertTrue(message.contains("is used outside Java") && message.contains("Spec.groovy:6"), message);
            assertTrue(read("Foo").contains("int work(final int used, final int unread)"), "nothing was changed");
        } finally {
            baseline();
        }
    }

    private static String readFile(final String name) throws Exception {
        return new String(Files.readAllBytes(repo.resolve(DIR + name)), StandardCharsets.UTF_8);
    }

    // Every op, extract_method included: every unused import of every file it changed, and only of those.
    @Test
    void deletesEveryUnusedImportOfTheFilesTheOpChangedOnly() throws Exception {
        commit("Foo", "package org.example;\n\nimport java.util.List;\nimport java.util.Map;\nimport java.util.Set;\n\npublic class Foo {\n\n"
                + "    Set<String> keep;\n\n    int m(final int a) {\n        return a + 1;\n    }\n}\n",
                "Other", "package org.example;\n\nimport java.util.List;\n\npublic class Other {\n}\n");
        apply("Foo", "extract_method", "a + 1", 0, 5, ",\"name\":\"next\"");
        String foo = read("Foo");
        assertTrue(foo.contains("return next(a);"), foo);
        assertFalse(foo.contains("import java.util.List;"), foo);
        assertFalse(foo.contains("import java.util.Map;"), foo);
        assertTrue(foo.contains("import java.util.Set;\n\npublic class Foo"), "a used import stays, nothing is reordered\n" + foo);
        assertTrue(read("Other").contains("import java.util.List;"), "a file the op did not change is left alone");
    }

    // An import an op adds goes where IntelliJ's code style puts it: the project's ij_java_imports_layout (see
    // sampleProject: java.** first), the way a developer's IDE would add it; Util's imports, unused once the method is
    // gone, go.
    @Test
    void anAddedImportFollowsTheProjectsImportLayout() throws Exception {
        commitAddedImportCase();
        apply("Util", "inline_method", "make", 0, 4, "");
        String foo = read("Foo");
        assertTrue(foo.contains("package org.example;\n\nimport java.util.ArrayList;\nimport java.util.List;\n\n"
                + "import org.example.sub.Thing;\n\npublic class Foo"), foo);
        assertFalse(read("Util").contains("import"), read("Util"));
    }

    // A record made before code-style= replays the lookup of then: IntelliJ's default layout, not the project's.
    @Test
    void aRecordWithoutTheCodeStyleSettingPlacesTheImportAsBefore() throws Exception {
        commitAddedImportCase();
        engine.adoptRecordedConfig("model=static;imports=unused-in-changed-files");
        try {
            apply("Util", "inline_method", "make", 0, 4, "");
        } finally {
            baseline();
        }
        String foo = read("Foo");
        assertTrue(foo.contains("package org.example;\n\nimport org.example.sub.Thing;\n\nimport java.util.ArrayList;\n"
                + "import java.util.List;\n\npublic class Foo"), foo);
    }

    private static void commitAddedImportCase() throws Exception {
        commit("sub/Thing.java", "package org.example.sub;\n\npublic class Thing {\n\n    public static Thing of() {\n"
                        + "        return new Thing();\n    }\n}\n",
                "Util", "package org.example;\n\nimport org.example.sub.Thing;\n\nimport java.util.ArrayList;\nimport java.util.List;\n\n"
                        + "public class Util {\n\n    static List<Thing> make() {\n        List<Thing> made = new ArrayList<>();\n"
                        + "        made.add(Thing.of());\n        return made;\n    }\n}\n",
                "Foo", "package org.example;\n\nimport java.util.List;\n\npublic class Foo {\n\n    int size() {\n"
                        + "        List<?> list = Util.make();\n        return list.size();\n    }\n}\n");
    }

    // A record made before the setting (no imports= in its config) replays each op's import handling of then.
    @Test
    void aRecordWithoutTheImportsSettingKeepsTheImportsThatWereUnused() throws Exception {
        commit("Foo", "package org.example;\n\nimport java.util.List;\nimport java.util.Map;\n\npublic class Foo {\n\n"
                + "    int kept() {\n        return 1;\n    }\n\n"
                + "    List<String> unused() {\n        return null;\n    }\n}\n");
        engine.adoptRecordedConfig("model=static");
        try {
            apply("Foo", "safe_delete", "unused", 0, 6, "");
        } finally {
            baseline();
        }
        String foo = read("Foo");
        assertFalse(foo.contains("import java.util.List;"), foo);
        assertTrue(foo.contains("import java.util.Map;"), "an import that was already unused is left alone\n" + foo);
    }

    private static final String API = "package org.example;\n\npublic class Api {\n\n"
            + "    public int getLimit() {\n        return 1;\n    }\n\n"
            + "    public int work(final int used, final int unread) {\n        return used;\n    }\n\n"
            + "    public static final int LIMIT = 3;\n\n"
            + "    protected int shielded() {\n        return 2;\n    }\n\n"
            + "    int local() {\n        return 4;\n    }\n\n"
            + "    private int hidden() {\n        return 5;\n    }\n\n"
            + "    public static class Nested {\n\n        public int deep() {\n            return 6;\n        }\n    }\n\n"
            + "    static class Hidden {\n\n        public int shallow() {\n            return 7;\n        }\n    }\n}\n";

    @Test
    void theGuardRefusesEveryOpThatDeletesRenamesOrChangesAPublicMember() throws Exception {
        engine.adoptRecordedConfig(CURRENT);
        try {
            commit("Api", API);
            for (String[] op : new String[][] {
                {"safe_delete", "getLimit", ""}, {"rename", "getLimit", ",\"newName\":\"limit\""}, {"inline_method", "getLimit", ""},
                {"safe_delete", "shielded", ""}, {"rename", "LIMIT", ",\"newName\":\"MAX\""}, {"inline_field", "LIMIT", ""},
                {"remove_parameter", "unread", ""}, {"change_signature", "work(", ",\"order\":[\"unread\",\"used\"]"},
                {"safe_delete", "unread", ""}, {"inline_parameter", "unread", ""}, {"safe_delete", "deep", ""},
                {"rename", "Nested", ",\"newName\":\"Inner\""}, {"safe_delete", "Nested", ""}}) {
                String needle = op[1].equals("work(") ? "work" : op[1];
                int length = needle.length();
                String message = refused("Api", op[0], needle, 0, length, op[2]);
                assertTrue(message.contains("public API: ") && message.contains("; remove or change it by hand"), op[0] + " " + op[1] + ": " + message);
                assertEquals(API, read("Api"), "nothing was changed by " + op[0] + " " + op[1]);
            }
            String message = refused("Api", "safe_delete", "getLimit", 0, 8, "");
            assertTrue(message.contains("method org.example.Api#getLimit()"), message);
        } finally {
            baseline();
        }
    }

    @Test
    void theGuardAllowsWhatIsNotPublicApi() throws Exception {
        engine.adoptRecordedConfig(CURRENT);
        try {
            commit("Api", API);
            apply("Api", "safe_delete", "local", 0, 5, "");
            apply("Api", "safe_delete", "hidden", 0, 6, "");
            apply("Api", "safe_delete", "shallow", 0, 7, "");
            String api = read("Api");
            assertFalse(api.contains("local()") || api.contains("hidden()") || api.contains("shallow()"), api);
            assertTrue(api.contains("getLimit()") && api.contains("deep()"), api);
        } finally {
            baseline();
        }
    }

    @Test
    void theGuardAllowsAPublicMemberInAnInternalPackageAndInATestSourceSet() throws Exception {
        engine.adoptRecordedConfig(CURRENT);
        try {
            String internal = "package org.example.internal;\n\npublic class Api {\n\n    public int getLimit() {\n        return 1;\n    }\n\n"
                    + "    public int work(final int used, final int unread) {\n        return used;\n    }\n}\n";
            commit("internal/Api.java", internal, "../../../../test/java/org/example/ApiTest.java",
                    "package org.example;\n\npublic class ApiTest {\n\n    public int getLimit() {\n        return 1;\n    }\n}\n");
            applyAt("src/main/java/org/example/internal/Api.java", "Api", "safe_delete", "getLimit", 0, 8, "");
            applyAt("src/main/java/org/example/internal/Api.java", "Api", "remove_parameter", "unread", 0, 6, "");
            applyAt("src/test/java/org/example/ApiTest.java", "ApiTest", "safe_delete", "getLimit", 0, 8, "");
            assertFalse(readAt("src/main/java/org/example/internal/Api.java").contains("getLimit"));
            assertFalse(readAt("src/test/java/org/example/ApiTest.java").contains("getLimit"));
        } finally {
            baseline();
        }
    }

    @Test
    void theGuardLeavesInliningACallOfAPublicMethodAlone() throws Exception {
        engine.adoptRecordedConfig(CURRENT);
        try {
            commit("Api", API, "User", "package org.example;\n\nclass User {\n\n    int go(final Api api) {\n        return api.getLimit();\n    }\n}\n");
            apply("User", "inline_method", "getLimit", 0, 8, "");
            assertTrue(read("User").contains("return 1;"), read("User"));
            assertTrue(read("Api").contains("public int getLimit()"), "the declaration stays");
        } finally {
            baseline();
        }
    }

    @Test
    void inlinesEveryCallAndKeepsAPublicMethod() throws Exception {
        engine.adoptRecordedConfig(CURRENT);
        try {
            commit("Api", API, "User", "package org.example;\n\nclass User {\n\n    int go(final Api api) {\n        return api.getLimit() + api.getLimit();\n    }\n}\n");
            apply("Api", "inline_method", "getLimit", 0, 8, ",\"keepDeclaration\":true");
            assertTrue(read("User").contains("return 1 + 1;"), read("User"));
            assertTrue(read("Api").contains("public int getLimit()"), "the declaration stays");
            commit("Api", API, "User", "package org.example;\n\nclass User {\n\n    int go(final Api api) {\n        return api.getLimit();\n    }\n}\n");
            String message = refused("User", "inline_method", "getLimit", 0, 8, ",\"keepDeclaration\":true");
            assertTrue(message.contains("keepDeclaration applies to the method's declaration"), message);
        } finally {
            baseline();
        }
    }

    @Test
    void keepingTheDeclarationLeavesGroovyCallersOfItAlone() throws Exception {
        commit("Api", API, "User", "package org.example;\n\nclass User {\n\n    int go(final Api api) {\n        return api.getLimit();\n    }\n}\n",
                "Spec.groovy", groovySpec("    int run(final Api api) {\n        return api.getLimit()\n    }\n"));
        apply("Api", "inline_method", "getLimit", 0, 8, ",\"keepDeclaration\":true");
        assertTrue(read("User").contains("return 1;"), read("User"));
        assertTrue(readFile("Spec.groovy").contains("return api.getLimit()"), readFile("Spec.groovy"));
        assertTrue(read("Api").contains("public int getLimit()"), "the declaration stays");
    }

    // A record made before api-guard= guards nothing.
    @Test
    void aRecordWithoutTheApiGuardSettingDeletesAPublicMember() throws Exception {
        commit("Api", API);
        apply("Api", "safe_delete", "getLimit", 0, 8, "");
        assertFalse(read("Api").contains("getLimit"), read("Api"));
    }

    private static final String LAMBDAS = "package org.example;\n\nimport java.util.function.Function;\n\npublic class Foo {\n\n"
            + "    Function<String, String> changed = s -> {\n        final String t = s.trim();\n        return t;\n    };\n\n"
            + "    Function<String, String> untouched = s -> {\n        return s.trim();\n    };\n}\n";

    @Test
    void anOpsLambdaBecomesAnExpressionLambdaAndAMethodReference() throws Exception {
        engine.adoptRecordedConfig(CURRENT);
        try {
            commit("Foo", LAMBDAS);
            apply("Foo", "inline_variable", "t = s", 0, 1, "");
            String foo = read("Foo");
            assertTrue(foo.contains("Function<String, String> changed = String::trim;"), foo);
            assertTrue(foo.contains("Function<String, String> untouched = s -> {\n        return s.trim();\n    };"),
                    "a lambda the op did not change is left as it was\n" + foo);
        } finally {
            baseline();
        }
    }

    private static final String NEXT_TO_A_LAMBDA = "package org.example;\n\nimport java.util.function.Supplier;\n\npublic class Foo {\n\n"
            + "    static int run(final Supplier<Long> max, final Object unread) {\n        return 1;\n    }\n\n"
            + "    long get() {\n        return 2;\n    }\n\n"
            + "    int call() {\n        return run(() -> get(), null);\n    }\n}\n";

    // Deleting the argument right after a lambda does not change the lambda (lambda-scope=interior): no fix runs on it.
    @Test
    void aDeletionRightAfterALambdaLeavesTheLambdaAsItWas() throws Exception {
        engine.adoptRecordedConfig(CURRENT);
        try {
            commit("Foo", NEXT_TO_A_LAMBDA);
            apply("Foo", "remove_parameter", "unread", 0, 6, "");
            String foo = read("Foo");
            assertTrue(foo.contains("return run(() -> get());"), foo);
        } finally {
            baseline();
        }
    }

    // A record made before lambda-scope= counts a deletion at the lambda's end as changing it, as it did then.
    @Test
    void aRecordWithoutTheLambdaScopeSettingStillFixesTheLambdaNextToADeletion() throws Exception {
        engine.adoptRecordedConfig(CURRENT.replace(";lambda-scope=interior", ""));
        try {
            commit("Foo", NEXT_TO_A_LAMBDA);
            apply("Foo", "remove_parameter", "unread", 0, 6, "");
            String foo = read("Foo");
            assertTrue(foo.contains("return run(this::get);"), foo);
        } finally {
            baseline();
        }
    }

    @Test
    void inliningIntoAStatementLambdaLeavesAnExpressionLambdaOrAMethodReference() throws Exception {
        engine.adoptRecordedConfig(CURRENT);
        try {
            commit("Foo", "package org.example;\n\nimport java.util.function.Function;\n\npublic class Foo {\n\n"
                    + "    static String name(final String s) {\n        return s.trim();\n    }\n\n"
                    + "    Function<String, String> byMethod = x -> {\n        return name(x);\n    };\n\n"
                    + "    Function<String, Integer> sized = x -> {\n        return name(x).length();\n    };\n}\n");
            apply("Foo", "inline_method", "name(final", 0, 4, "");
            String foo = read("Foo");
            assertTrue(foo.contains("Function<String, String> byMethod = String::trim;"), foo);
            assertTrue(foo.contains("Function<String, Integer> sized = x -> x.trim().length();"), foo);
        } finally {
            baseline();
        }
    }

    // A record made before produced-style= leaves what the processor produced.
    @Test
    void aRecordWithoutTheProducedStyleSettingLeavesTheStatementLambda() throws Exception {
        commit("Foo", LAMBDAS);
        apply("Foo", "inline_variable", "t = s", 0, 1, "");
        assertTrue(read("Foo").contains("Function<String, String> changed = s -> {\n        return s.trim();\n    };"), read("Foo"));
    }

    private static final String TRAILING_RETURN = "package org.example;\n\npublic class Foo {\n\n"
            + "    void run(final Runnable r) {\n        if (true) {\n            r.run();\n            return;\n        }\n"
            + "        r.run();\n    }\n\n"
            + "    void untouched(final Runnable r) {\n        r.run();\n        return;\n    }\n}\n";

    @Test
    void theRedundantReturnAnOpLeftGoesAndAnUntouchedOneStays() throws Exception {
        engine.adoptRecordedConfig(CURRENT);
        try {
            commit("Foo", TRAILING_RETURN);
            apply("Foo", "simplify_literal_condition", "if (true)", 0, 2, "");
            String foo = read("Foo");
            assertTrue(foo.contains("    void run(final Runnable r) {\n        r.run();\n    }\n"), foo);
            assertTrue(foo.contains("    void untouched(final Runnable r) {\n        r.run();\n        return;\n    }"),
                    "a return the op did not produce is left as it was\n" + foo);
        } finally {
            baseline();
        }
    }

    // A record made before unnecessary-return= keeps the return the op left.
    @Test
    void aRecordWithoutTheUnnecessaryReturnSettingKeepsTheReturn() throws Exception {
        engine.adoptRecordedConfig(CURRENT.replace(";unnecessary-return=inspection-fix", ""));
        try {
            commit("Foo", TRAILING_RETURN);
            apply("Foo", "simplify_literal_condition", "if (true)", 0, 2, "");
            assertTrue(read("Foo").contains("    void run(final Runnable r) {\n        r.run();\n        return;\n    }\n"), read("Foo"));
        } finally {
            baseline();
        }
    }

    private static final String LONE_RPAREN = "package org.example;\n\nimport java.util.function.Supplier;\n\npublic class Foo {\n\n"
            + "    static int make(final int a,\n                    final Supplier<String> s,\n                    final Object unread\n    ) {\n        return a;\n    }\n\n"
            + "    static int helper(final Object unread) {\n        return 1;\n    }\n\n"
            + "    int one(final String text) {\n        return make(1,\n                text::trim,\n                null);\n    }\n\n"
            + "    int two() {\n        return Math.abs(helper(\n                null));\n    }\n\n"
            + "    int handWritten(final String text) {\n        return make(2,\n                text::trim,\n                null\n        );\n    }\n\n"
            + "    int commented(final String text) {\n        return make(3,\n                text::trim, // trimmed\n                null);\n    }\n\n"
            + "    int longLine() {\n        return make(5, \"xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx\"::trim,\n                null);\n    }\n}\n";

    private static void assertLoneRparenJoined(final String foo) {
        assertTrue(foo.contains("        return make(1,\n                text::trim);\n"), "joined to the last argument\n" + foo);
        assertTrue(foo.contains("        return Math.abs(helper());\n"), "joined to the opening parenthesis\n" + foo);
    }

    private static void assertLoneRparenLeft(final String foo) {
        assertTrue(foo.contains("        return make(2,\n                text::trim\n        );\n"),
                "a ')' that was on its own line before the op stays\n" + foo);
        assertTrue(foo.contains("text::trim // trimmed\n") && !foo.contains("text::trim // trimmed)") && !foo.contains("/* trimmed"),
                "a comment before the ')' keeps it on its own line\n" + foo);
        assertTrue(foo.contains("        return make(5, \"xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx\"::trim\n"),
                "a join that would pass the right margin is left\n" + foo);
    }

    // remove_parameter: Join Lines joins the ')' the deletion of the last argument left on its own line, and only that
    // one.
    @Test
    void removeParameterJoinsTheRparenTheDeletedLastArgumentLeftAlone() throws Exception {
        engine.adoptRecordedConfig(CURRENT);
        try {
            commit("Foo", LONE_RPAREN);
            apply("Foo", "remove_parameter", "unread\n", 0, 6, "");
            apply("Foo", "remove_parameter", "unread)", 0, 6, "");
            String foo = read("Foo");
            assertLoneRparenJoined(foo);
            assertLoneRparenLeft(foo);
            assertTrue(foo.contains("    static int make(final int a,\n                    final Supplier<String> s\n    ) {"),
                    "the parameter list's hand-written lone ')' stays\n" + foo);
        } finally {
            baseline();
        }
    }

    @Test
    void removeParameterJoinsTheRparenOfTheParameterList() throws Exception {
        engine.adoptRecordedConfig(CURRENT);
        try {
            commit("Foo", "package org.example;\n\npublic class Foo {\n\n"
                    + "    int work(final int used,\n             final Object unread) {\n        return used;\n    }\n\n"
                    + "    int call() {\n        return work(1, null);\n    }\n}\n");
            apply("Foo", "remove_parameter", "unread", 0, 6, "");
            String foo = read("Foo");
            assertTrue(foo.contains("    int work(final int used) {\n"), foo);
            assertTrue(foo.contains("return work(1);"), foo);
        } finally {
            baseline();
        }
    }

    @Test
    void inlineParameterJoinsTheRparenTheDeletedLastArgumentLeftAlone() throws Exception {
        engine.adoptRecordedConfig(CURRENT);
        try {
            commit("Foo", LONE_RPAREN);
            apply("Foo", "inline_parameter", "unread\n", 0, 6, "");
            apply("Foo", "inline_parameter", "unread)", 0, 6, "");
            String foo = read("Foo");
            assertLoneRparenJoined(foo);
            assertLoneRparenLeft(foo);
        } finally {
            baseline();
        }
    }

    @Test
    void safeDeleteOfAParameterJoinsTheRparenTheDeletedLastArgumentLeftAlone() throws Exception {
        engine.adoptRecordedConfig(CURRENT);
        try {
            commit("Foo", LONE_RPAREN);
            apply("Foo", "safe_delete", "unread\n", 0, 6, "");
            apply("Foo", "safe_delete", "unread)", 0, 6, "");
            String foo = read("Foo");
            assertLoneRparenJoined(foo);
            assertLoneRparenLeft(foo);
        } finally {
            baseline();
        }
    }

    // A record made before rparen-after-delete= keeps the ')' on its own line, as IntelliJ's deletion left it.
    @Test
    void aRecordWithoutTheRparenSettingKeepsTheLoneRparen() throws Exception {
        engine.adoptRecordedConfig(CURRENT.replace(";rparen-after-delete=join-lines", ""));
        try {
            commit("Foo", LONE_RPAREN);
            apply("Foo", "remove_parameter", "unread\n", 0, 6, "");
            apply("Foo", "remove_parameter", "unread)", 0, 6, "");
            String foo = read("Foo");
            assertTrue(foo.contains("        return make(1,\n                text::trim\n        );\n"), foo);
            assertTrue(foo.contains("        return Math.abs(helper(\n        ));\n"), foo);
        } finally {
            baseline();
        }
    }

    // A record made with another project JDK is refused, not replayed with this daemon's.
    @Test
    void refusesARecordOfAnotherProjectJdk() throws Exception {
        engine.adoptRecordedConfig(CURRENT + ";jdk=JDK_1_3");
        try {
            commit("Foo", "package org.example;\n\npublic class Foo {\n\n    int size(final String s) {\n"
                    + "        return s.trim().length();\n    }\n}\n");
            String message = refused("Foo", "extract_variable", "s.trim()", 0, 8, ",\"name\":\"trimmed\"");
            assertTrue(message.contains("PROJECT_MODEL_MISMATCH") && message.contains("JDK_1_3"), message);
        } finally {
            baseline();
        }
    }

    private static final String EDITORCONFIG = "root = true\n\n[*.java]\nij_java_imports_layout = java.**,|,*,|,$*\n";

    private static void commitEditorconfig(final String extra) throws Exception {
        write(repo.resolve(".editorconfig"), EDITORCONFIG + extra);
        GitUtil.git(repo, "add", "-A");
        GitUtil.git(repo, "commit", "-q", "--allow-empty", "-m", "editorconfig");
    }

    // extract_variable declares a local of the expression's type before the statement, final as the project's
    // .editorconfig says; a warm daemon follows a changed .editorconfig of the next commit.
    @Test
    void extractsAVariableFinalAsTheEditorconfigSaysAndFollowsItsChange() throws Exception {
        String source = "package org.example;\n\npublic class Foo {\n\n    int size(final String s) {\n"
                + "        return s.trim().length();\n    }\n}\n";
        try {
            commitEditorconfig("ij_java_generate_final_locals = true\n");
            commit("Foo", source);
            apply("Foo", "extract_variable", "s.trim()", 0, 8, ",\"name\":\"trimmed\"");
            assertTrue(read("Foo").contains("        final String trimmed = s.trim();\n        return trimmed.length();\n"), read("Foo"));
            commitEditorconfig("ij_java_generate_final_locals = false\n");
            commit("Foo", source);
            apply("Foo", "extract_variable", "s.trim()", 0, 8, ",\"name\":\"trimmed\"");
            assertTrue(read("Foo").contains("        String trimmed = s.trim();\n        return trimmed.length();\n"), read("Foo"));
        } finally {
            commitEditorconfig("");
        }
    }

    @Test
    void refusesARangeThatIsNotExactlyOneExpression() throws Exception {
        commit("Foo", "package org.example;\n\npublic class Foo {\n\n    int size(final String s) {\n"
                + "        return s.trim().length();\n    }\n}\n");
        String message = refused("Foo", "extract_variable", "s.trim()", 0, 7, ",\"name\":\"trimmed\"");
        assertTrue(message.contains("RANGE_NOT_RESOLVED"), message);
        assertTrue(read("Foo").contains("return s.trim().length();"), "nothing was changed");
    }

    private static Map<String, Object> usage(final String file, final long line, final String kind) {
        Map<String, Object> usage = new LinkedHashMap<>();
        usage.put("file", file);
        usage.put("line", line);
        usage.put("kind", kind);
        return usage;
    }

    private static final String SPEC = "src/main/java/org/example/Spec.groovy";

    @Test
    void anUntypedGroovyCallDoesNotRefuseAndIsRecorded() throws Exception {
        engine.adoptRecordedConfig(CURRENT);
        try {
            commit("Foo", GROOVY_FOO, "Spec.groovy", groovySpec("    int run(def foo) {\n        return foo.work(1, 2)\n    }\n"));
            apply("Foo", "remove_parameter", "unread", 0, 6, "");
            assertTrue(read("Foo").contains("int work(final int used) {"), read("Foo"));
            assertEquals(List.of(List.of(usage(SPEC, 6, "call"))), engine.unverifiedGroovy());
            apply("Foo", "rename", "work", 0, 4, ",\"newName\":\"labour\"");
            assertEquals(List.of(List.of(usage(SPEC, 6, "call"))), engine.unverifiedGroovy());
        } finally {
            baseline();
        }
    }

    @Test
    void inliningAMethodAGroovySpecUsesGoesAheadAndTellsSpockInteractionsApart() throws Exception {
        engine.adoptRecordedConfig(CURRENT);
        try {
            commit("Foo", GROOVY_FOO, "Spec.groovy", groovySpec("    int run(final Foo foo) {\n        1 * foo.getLimit() >> 2\n"
                    + "        foo.getLimit() >> 3\n        _ * foo.getLimit()\n        return foo.getLimit()\n    }\n"));
            apply("Foo", "inline_method", "getLimit", 0, 8, "");
            assertFalse(read("Foo").contains("getLimit"), read("Foo"));
            assertEquals(List.of(List.of(usage(SPEC, 6, "spock-interaction"), usage(SPEC, 7, "spock-interaction"),
                    usage(SPEC, 8, "spock-interaction"), usage(SPEC, 9, "call"))), engine.unverifiedGroovy());
            assertTrue(readFile("Spec.groovy").contains("1 * foo.getLimit() >> 2"), "the Groovy file is left as it was");
        } finally {
            baseline();
        }
    }

    @Test
    void inliningAFieldAGroovyFileUsesGoesAheadAndIsRecorded() throws Exception {
        engine.adoptRecordedConfig(CURRENT);
        try {
            commit("Foo", "package org.example;\n\npublic class Foo {\n\n    static final int LIMIT = 3;\n\n    int use() {\n        return LIMIT;\n    }\n}\n",
                    "Spec.groovy", groovySpec("    int run() {\n        return Foo.LIMIT\n    }\n"));
            apply("Foo", "inline_field", "LIMIT", 0, 5, "");
            assertFalse(read("Foo").contains("LIMIT"), read("Foo"));
            assertEquals(List.of(List.of(usage(SPEC, 6, "reference"))), engine.unverifiedGroovy());
        } finally {
            baseline();
        }
    }

    @Test
    void inliningAParameterWhoseGroovyCallerPassesAnotherValueGoesAheadAndIsRecorded() throws Exception {
        engine.adoptRecordedConfig(CURRENT);
        try {
            commit("Crypt", CRYPT.replace("public String encrypt", "String encrypt"), "User", CRYPT_USER, "Spec.groovy", groovySpec("    def run(Crypt crypt) {\n"
                    + "        1 * crypt.encrypt('a', null) >> 'x'\n        1 * crypt.encrypt('b', 5) >> 'y'\n"
                    + "        def pointer = crypt.&encrypt\n    }\n"));
            apply("Crypt", "inline_parameter", "timeout)", 0, 7, "");
            assertTrue(read("Crypt").contains("String encrypt(final String data) {"), read("Crypt"));
            assertEquals(List.of(List.of(usage(SPEC, 7, "spock-interaction"), usage(SPEC, 8, "reference"))), engine.unverifiedGroovy());
        } finally {
            baseline();
        }
    }

    // Kotlin is statically compiled and gated, not info: the inline ops still refuse its resolved usages.
    @Test
    void aKotlinUsageStillRefusesTheInlineOps() throws Exception {
        engine.adoptRecordedConfig(CURRENT);
        try {
            commit("Foo", GROOVY_FOO, "Use.kt", "package org.example\n\nclass Use(private val foo: Foo) {\n    fun run() = foo.getLimit()\n}\n");
            assertRefused(refused("Foo", "inline_method", "getLimit", 0, 8, ""), "is used outside Java");
        } finally {
            baseline();
        }
    }

    @Test
    void theRecordHoldsTheUnverifiedGroovyUsagesAndAReplayProducesThemAgain() throws Exception {
        commit("Foo", GROOVY_FOO, "Spec.groovy", groovySpec("    int run(def foo) {\n        return foo.work(1, 2)\n    }\n"));
        String source = read("Foo");
        int start = source.indexOf("unread");
        String ops = "[{\"op\":\"remove_parameter\",\"file\":\"" + DIR + "Foo.java\",\"anchor\":\"Foo\",\"range\":[" + line(source, start) + ","
                + column(source, start) + "," + line(source, start + 5) + "," + column(source, start + 5) + "]}]";
        java.io.ByteArrayOutputStream captured = new java.io.ByteArrayOutputStream();
        java.io.PrintStream out = new java.io.PrintStream(captured, true);
        try {
            String sha = new com.mongodb.tools.refactorops.RefactorOpsHarness(engine, false, out)
                    .commit(RefactorOp.listFromJson(ops), "Remove an unread parameter", null, repo);
            com.mongodb.tools.refactorops.RefactorOpsBlock block = com.mongodb.tools.refactorops.CommitMessageFormat
                    .parse(GitUtil.commitMessage(repo, sha)).getBlock();
            assertTrue(block.getConfigDigest().contains("groovy-unverified=info"), block.getConfigDigest());
            assertEquals(List.of(usage(SPEC, 6, "call")), block.getOps().get(0).getUnverifiedGroovy());
            assertTrue(GitUtil.commitMessage(repo, sha).contains("\"unverifiedGroovy\""), GitUtil.commitMessage(repo, sha));
            captured.reset();
            assertTrue(new com.mongodb.tools.refactorops.RefactorOpsHarness(engine, false, out).validate(sha, repo, false), captured.toString());
            assertFalse(captured.toString().contains("differ from the record"), captured.toString());
            assertEquals(List.of(List.of(usage(SPEC, 6, "call"))), engine.unverifiedGroovy());
        } finally {
            baseline();
        }
    }

    // A record made before groovy-unverified= refuses such a usage.
    @Test
    void aRecordWithoutTheGroovyUnverifiedSettingRefusesAnUntypedGroovyCall() throws Exception {
        commit("Foo", GROOVY_FOO, "Spec.groovy", groovySpec("    int run(def foo) {\n        return foo.work(1, 2)\n    }\n"));
        assertRefused(refused("Foo", "remove_parameter", "unread", 0, 6, ""), "Groovy code that could reach it");
    }

    private String refusedSimplify(final String body, final String needle, final int delta, final int length) throws Exception {
        commit("Mode", MODE, "Foo", "package org.example;\n\npublic class Foo {\n\n" + FLAGS + body + "}\n");
        return refused("Foo", "simplify_literal_condition", needle, delta, length, "");
    }

    private static void assertRefused(final String message, final String expected) {
        assertTrue(message.contains(expected), "expected '" + expected + "' in: " + message);
    }

    private static final String BLANK_LINES = "package org.example;\n\npublic class Foo {\n\n"
            + "    int first() {\n        int t = 5;\n\n        return t + 1;\n    }\n\n"
            + "    void last(final boolean x) {\n        run();\n\n        if (x) {\n        }\n    }\n\n"
            + "    int kept() {\n\n        int u = 6;\n        return u;\n    }\n\n"
            + "    void run() {\n    }\n\n"
            + "    int unused() {\n        return 2;\n    }\n}\n";

    // The blank line a deletion leaves right after '{' or before '}' goes (IntelliJ's formatter, keep-blank-lines 0);
    // others stay.
    @Test
    void theBlankLineADeletionLeftAtABlockEdgeGoes() throws Exception {
        engine.adoptRecordedConfig(CURRENT);
        try {
            commit("Foo", BLANK_LINES);
            apply("Foo", "inline_variable", "t = 5", 0, 1, "");
            apply("Foo", "remove_empty_if", "if (x)", 0, 2, "");
            apply("Foo", "safe_delete", "unused()", 0, 6, "");
            apply("Foo", "inline_variable", "u = 6", 0, 1, "");
            String foo = read("Foo");
            assertTrue(foo.contains("    int first() {\n        return 5 + 1;\n    }\n"), "after '{'\n" + foo);
            assertTrue(foo.contains("        run();\n    }\n"), "before '}'\n" + foo);
            assertTrue(foo.contains("    void run() {\n    }\n}\n"), "before the class's '}'\n" + foo);
            assertTrue(foo.contains("    int kept() {\n\n        return 6;\n"), "a blank line the op did not merge stays\n" + foo);
        } finally {
            baseline();
        }
    }

    private static final String BLANK_BEFORE_DECLARATION = "package org.example;\n\npublic class Foo {\n\n"
            + "    int decl(final int a) {\n        if (false) {\n            run();\n        }\n\n        int v = a + 1;\n        return v;\n    }\n\n"
            + "    void run() {\n    }\n}\n";

    // The first statements go (simplify_literal_condition deletes an if (false)) and a local declaration without
    // modifiers follows the blank line: its empty modifier list is the leaf right after the whitespace; the blank line
    // goes with formatter-skip-empty and stays with formatter (tool round 9).
    @Test
    void theBlankLineBeforeADeclarationWithoutModifiersGoes() throws Exception {
        engine.adoptRecordedConfig(CURRENT);
        try {
            commit("Foo", BLANK_BEFORE_DECLARATION);
            apply("Foo", "simplify_literal_condition", "if (false)", 0, 2, "");
            String foo = read("Foo");
            assertTrue(foo.contains("    int decl(final int a) {\n        int v = a + 1;\n"), foo);
        } finally {
            baseline();
        }
        engine.adoptRecordedConfig(CURRENT.replace(";block-blank-lines=formatter-skip-empty", ";block-blank-lines=formatter"));
        try {
            commit("Foo", BLANK_BEFORE_DECLARATION);
            apply("Foo", "simplify_literal_condition", "if (false)", 0, 2, "");
            String foo = read("Foo");
            assertTrue(foo.contains("    int decl(final int a) {\n\n        int v = a + 1;\n"), foo);
        } finally {
            baseline();
        }
    }

    // A record made before block-blank-lines= keeps the blank lines IntelliJ's deletion left.
    @Test
    void aRecordWithoutTheBlockBlankLinesSettingKeepsThem() throws Exception {
        engine.adoptRecordedConfig(CURRENT.replace(";block-blank-lines=formatter-skip-empty", ""));
        try {
            commit("Foo", BLANK_LINES);
            apply("Foo", "inline_variable", "t = 5", 0, 1, "");
            apply("Foo", "remove_empty_if", "if (x)", 0, 2, "");
            String foo = read("Foo");
            assertTrue(foo.contains("    int first() {\n\n        return 5 + 1;\n"), foo);
            assertTrue(foo.contains("        run();\n\n    }\n"), foo);
        } finally {
            baseline();
        }
    }

    private static final String STATIC_UTIL = "package org.example;\n\nimport static java.util.concurrent.TimeUnit.MILLISECONDS;\n"
            + "import static java.util.concurrent.TimeUnit.SECONDS;\n\npublic class Util {\n\n"
            + "    static long ms(final long n) {\n        return MILLISECONDS.toNanos(n) + SECONDS.toNanos(0);\n    }\n}\n";

    private static final String STATIC_USER = "package org.example;\n\nimport java.util.concurrent.TimeUnit;\n\npublic class Foo {\n\n"
            + "    long run() {\n        return Util.ms(1) + TimeUnit.SECONDS.toNanos(2);\n    }\n}\n";

    // inline-static-imports=source: the inlined body's MILLISECONDS (statically imported in Util) gets IntelliJ's "Add
    // static import" in Foo; SECONDS stays qualified, as Foo refers to it qualified outside the op's text too.
    @Test
    void inlineMethodKeepsTheStaticImportsOfTheInlinedBody() throws Exception {
        engine.adoptRecordedConfig(CURRENT);
        try {
            commit("Foo", STATIC_USER, "Util.java", STATIC_UTIL);
            apply("Foo", "inline_method", "ms(1)", 0, 2, "");
            String foo = read("Foo");
            assertTrue(foo.contains("import static java.util.concurrent.TimeUnit.MILLISECONDS;\n"), foo);
            assertTrue(foo.contains("return MILLISECONDS.toNanos(1) + TimeUnit.SECONDS.toNanos(0) + TimeUnit.SECONDS.toNanos(2);"), foo);
        } finally {
            baseline();
        }
        engine.adoptRecordedConfig(CURRENT.replace(";inline-static-imports=source", ""));
        try {
            commit("Foo", STATIC_USER, "Util.java", STATIC_UTIL);
            apply("Foo", "inline_method", "ms(1)", 0, 2, "");
            String foo = read("Foo");
            assertTrue(foo.contains("return TimeUnit.MILLISECONDS.toNanos(1) + TimeUnit.SECONDS.toNanos(0) + TimeUnit.SECONDS.toNanos(2);"), foo);
        } finally {
            baseline();
        }
    }

    private static final String GROOVY_MAKE = "package org.example;\n\npublic class Foo {\n\n"
            + "    static int make(final int a, final int b, final Object unread) {\n        return a + b;\n    }\n}\n";

    private static final String GROOVY_CALLS = groovySpec(
            "    int lone() {\n        Foo.make(1, 2,\n                null)\n    }\n\n"
            + "    int aligned() {\n        Foo.make(1,\n                 2, null) + 1\n    }\n\n"
            + "    int handWritten() {\n        Foo.make(3, 4, null\n        )\n    }\n");

    // groovy-layout=on: in a Groovy file, Join Lines joins the ')' the removed last argument left alone (not one written
    // so by hand), and the formatter puts back under the first argument the one Groovy's Change Signature re-indented.
    @Test
    void groovyCallsGetTheJavaLayoutRules() throws Exception {
        engine.adoptRecordedConfig(CURRENT);
        try {
            commit("Foo", GROOVY_MAKE, "Spec.groovy", GROOVY_CALLS);
            apply("Foo", "remove_parameter", "unread", 0, 6, "");
            String spec = readFile("Spec.groovy");
            assertTrue(spec.contains("        Foo.make(1, 2)\n"), "joined\n" + spec);
            assertTrue(spec.contains("        Foo.make(1,\n                 2) + 1\n"), "realigned\n" + spec);
            assertTrue(spec.contains("        Foo.make(3, 4\n        )\n"), "a hand-written lone ')' stays\n" + spec);
        } finally {
            baseline();
        }
    }

    // A record made before groovy-layout= leaves the Groovy layout as Groovy's Change Signature made it.
    @Test
    void aRecordWithoutGroovyLayoutLeavesGroovyAsItIs() throws Exception {
        engine.adoptRecordedConfig(CURRENT.replace(";groovy-layout=on", ""));
        try {
            commit("Foo", GROOVY_MAKE, "Spec.groovy", GROOVY_CALLS);
            apply("Foo", "remove_parameter", "unread", 0, 6, "");
            String spec = readFile("Spec.groovy");
            assertTrue(spec.contains("        Foo.make(1, 2\n"), spec);
            assertTrue(!spec.contains("        Foo.make(1,\n                 2) + 1\n"), spec);
        } finally {
            baseline();
        }
    }

    private static final String ALIGNED = "package org.example;\n\npublic class Foo {\n\n"
            + "    static int task(final long timeout,\n                    final long unused,\n                    final Runnable action) {\n"
            + "        return (int) timeout;\n    }\n\n"
            + "    static int call(final int a, final int b, final int c) {\n        return a + c;\n    }\n\n"
            + "    int user() {\n        return task(1L,\n                    2L,\n                    null)\n"
            + "                + call(1,\n                       2,\n                       3);\n    }\n}\n";

    // The driver's style: the code style does not align parameters, the code is aligned by hand.
    private static final String ALIGN_OFF = "[*.java]\nij_java_align_multiline_parameters = false\n";

    // A hand-aligned parameter or argument list stays aligned after its middle element goes (IntelliJ's formatter, align
    // on).
    @Test
    void aHandAlignedListStaysAlignedAfterItsMiddleElementGoes() throws Exception {
        engine.adoptRecordedConfig(CURRENT);
        try {
            commit("Foo", ALIGNED, ".editorconfig", ALIGN_OFF);
            apply("Foo", "remove_parameter", "unused", 0, 6, "");
            apply("Foo", "remove_parameter", "b, final", 0, 1, "");
            String foo = read("Foo");
            assertTrue(foo.contains("    static int task(final long timeout,\n                    final Runnable action) {\n"), foo);
            assertTrue(foo.contains("        return task(1L,\n                    null)\n"), foo);
            assertTrue(foo.contains("                + call(1,\n                       3);\n"), foo);
        } finally {
            baseline();
        }
    }

    // A record made before realign-after-delete= gets the continuation indent IntelliJ's postponed formatter gave.
    @Test
    void aRecordWithoutTheRealignSettingKeepsTheContinuationIndent() throws Exception {
        engine.adoptRecordedConfig(CURRENT.replace(";realign-after-delete=formatter", ""));
        try {
            commit("Foo", ALIGNED, ".editorconfig", ALIGN_OFF);
            apply("Foo", "remove_parameter", "unused", 0, 6, "");
            String foo = read("Foo");
            assertTrue(foo.contains("    static int task(final long timeout,\n            final Runnable action) {\n"), foo);
            assertTrue(foo.contains("        return task(1L,\n                null)\n"), foo);
        } finally {
            baseline();
        }
    }

    private static final String UNUSED_LOCALS = "package org.example;\n\npublic class Foo {\n\n    private int count;\n\n"
            + "    int bump() {\n        return ++count;\n    }\n\n"
            + "    int work(final int x) {\n        int unused = x + 2;\n        int written = 0;\n        written = x * 3;\n"
            + "        int effect = bump();\n        int used = x;\n        return used;\n    }\n}\n";

    // IntelliJ's "Remove variable" fix: a local never used goes; one only written goes with its assignments.
    @Test
    void removesAnUnusedLocalAndAWriteOnlyOne() throws Exception {
        commit("Foo", UNUSED_LOCALS);
        apply("Foo", "remove_unused_variable", "unused", 0, 6, "");
        apply("Foo", "remove_unused_variable", "written = 0", 0, 7, "");
        String foo = read("Foo");
        assertFalse(foo.contains("unused") || foo.contains("written"), foo);
        assertTrue(foo.contains("        int effect = bump();\n        int used = x;\n"), foo);
    }

    @Test
    void refusesToRemoveALocalWithASideEffectOrAUse() throws Exception {
        commit("Foo", UNUSED_LOCALS);
        String effect = refused("Foo", "remove_unused_variable", "effect", 0, 6, "");
        assertTrue(effect.contains("REFACTORING_CONFLICT") && effect.contains("would need a decision"), effect);
        String used = refused("Foo", "remove_unused_variable", "int used", 4, 4, "");
        assertTrue(used.contains("does not report 'used'"), used);
        assertTrue(read("Foo").contains("int effect = bump();"), "nothing was changed");
    }

    private static final String ONE_USAGE = "package org.example;\n\npublic class Foo {\n\n"
            + "    static int use(final Object o) {\n        return 1;\n    }\n\n"
            + "    int work(final int x) {\n        String text = \"n\" + x;\n        Object made = new Object();\n"
            + "        int once = x;\n        use(text);\n        use(made);\n        use(made);\n        use(once);\n"
            + "        return use(text);\n    }\n}\n";

    // Inline Variable's "This reference only": that read becomes the initializer, the declaration and other reads stay.
    @Test
    void inlinesOneUsageOfALocal() throws Exception {
        commit("Foo", ONE_USAGE);
        apply("Foo", "inline_variable", "text);\n        use(made)", 0, 4, "");
        String foo = read("Foo");
        assertTrue(foo.contains("        String text = \"n\" + x;\n"), foo);
        assertTrue(foo.contains("        use(\"n\" + x);\n        use(made);\n"), foo);
        assertTrue(foo.contains("        return use(text);\n"), foo);
    }

    // Refused: the only usage, an initializer that creates an object (evaluated twice), a written usage.
    @Test
    void refusesToInlineOneUsageThatIsTheOnlyOneOrWouldRunTheInitializerTwice() throws Exception {
        commit("Foo", ONE_USAGE);
        String only = refused("Foo", "inline_variable", "once);", 0, 4, "");
        assertTrue(only.contains("the only usage of 'once'"), only);
        String created = refused("Foo", "inline_variable", "made);", 0, 4, "");
        assertTrue(created.contains("creates an object"), created);
        assertTrue(read("Foo").contains("use(text);\n        use(made);"), "nothing was changed");
    }

    private static final String SPLIT = "package org.example;\n\npublic class Foo {\n\n    private int count;\n\n"
            + "    int bump() {\n        return ++count;\n    }\n\n"
            + "    String name() {\n        return \"n\";\n    }\n\n"
            + "    String work() {\n        String text;\n        text = name();\n        int n = bump();\n        n = 4;\n"
            + "        return text + n;\n    }\n}\n";

    @Test
    void joinsASplitDeclaration() throws Exception {
        commit("Foo", SPLIT);
        apply("Foo", "join_declaration", "text;", 0, 4, "");
        assertTrue(read("Foo").contains("        String text = name();\n        int n = bump();\n"), read("Foo"));
    }

    // Refused: the initializer the join would drop has side effects (IntelliJ asks), and a local with nothing to join.
    @Test
    void refusesAJoinThatDropsASideEffect() throws Exception {
        commit("Foo", SPLIT);
        String effect = refused("Foo", "join_declaration", "n = bump", 0, 1, "");
        assertTrue(effect.contains("REFACTORING_CONFLICT") && effect.contains("would need a decision"), effect);
        assertTrue(read("Foo").contains("        int n = bump();\n        n = 4;\n"), "nothing was changed");
    }

    @Test
    void removesARedundantCastAndRefusesANeededOne() throws Exception {
        commit("Foo", "package org.example;\n\npublic class Foo {\n\n    String name() {\n        return \"n\";\n    }\n\n"
                + "    int work(final long big) {\n        String text = (String) name();\n        int small = (int) big;\n"
                + "        return text.length() + small;\n    }\n}\n");
        String needed = refused("Foo", "remove_redundant_cast", "int) big", 0, 3, "");
        assertTrue(needed.contains("does not report the cast '(int) big'"), needed);
        apply("Foo", "remove_redundant_cast", "String) name", 0, 6, "");
        assertTrue(read("Foo").contains("        String text = name();\n        int small = (int) big;\n"), read("Foo"));
    }

    // A widening cast of a call's argument that changes no overload choice is reported and removed; the same cast where
    // the call is the operand of '!' is not reported by IntelliJ (RedundantCastUtil copies the call for its expected
    // type, which it does not find there), so it is refused.
    @Test
    void removesARedundantCastOfAnArgumentWhereIntelliJReportsIt() throws Exception {
        commit("Foo", "package org.example;\n\nimport java.util.concurrent.CountDownLatch;\nimport java.util.concurrent.TimeUnit;\n\n"
                + "public class Foo {\n\n    boolean work(final CountDownLatch latch) throws InterruptedException {\n"
                + "        return latch.await((long) 10000, TimeUnit.MILLISECONDS);\n    }\n\n"
                + "    boolean negated(final CountDownLatch latch) throws InterruptedException {\n"
                + "        return !latch.await((long) 20000, TimeUnit.MILLISECONDS);\n    }\n}\n");
        String negated = refused("Foo", "remove_redundant_cast", "long) 20000", 0, 4, "");
        assertTrue(negated.contains("does not report the cast '(long) 20000'"), negated);
        apply("Foo", "remove_redundant_cast", "long) 10000", 0, 4, "");
        assertTrue(read("Foo").contains("        return latch.await(10000, TimeUnit.MILLISECONDS);\n"), read("Foo"));
    }

    private static final String RELOCATE = "package org.example;\n\npublic class Foo {\n\n"
            + "    int work(final int used, final Object unread) {\n        return used;\n    }\n\n"
            + "    int call() {\n        return work(1, null);\n    }\n}\n";

    @Test
    void anOpsTextIsCheckedAndReported() throws Exception {
        commit("Foo", RELOCATE);
        List<RefactorOp> ops = RefactorOp.listFromJson("[{\"op\":\"remove_parameter\",\"file\":\"" + DIR + "Foo.java\",\"anchor\":"
                + "\"Foo#work(int,Object)\",\"range\":[5,43,5,48],\"text\":\"unread\"}]");
        engine.applySequence(ops, repo);
        assertTrue(read("Foo").contains("int work(final int used) {"), read("Foo"));
        RefactorOp applied = engine.lastAppliedOps(ops).get(0);
        assertEquals("unread", applied.getText());
        assertEquals(List.of(5, 43, 5, 48), java.util.Arrays.stream(applied.getRange()).boxed().collect(java.util.stream.Collectors.toList()));
    }

    // A range that moved (here one line down) is refused strictly, and re-located by anchor and text only when asked.
    @Test
    void aMovedRangeIsRefusedAndReLocatedOnlyWhenAsked() throws Exception {
        commit("Foo", RELOCATE.replace("    int work(", "    // moved by an earlier op\n    int work("));
        String json = "[{\"op\":\"remove_parameter\",\"file\":\"" + DIR + "Foo.java\",\"anchor\":"
                + "\"Foo#work(int,Object)\",\"range\":[5,43,5,48],\"text\":\"unread\"}]";
        List<RefactorOp> ops = RefactorOp.listFromJson(json);
        RefactorException strict = assertThrows(RefactorException.class, () -> engine.applySequence(ops, repo));
        assertTrue(strict.getMessage().contains("RANGE_NOT_RESOLVED") && strict.getMessage().contains("not the op's text 'unread'"),
                strict.getMessage());
        assertTrue(read("Foo").contains("final Object unread"), "nothing was changed");
        engine.relocateMovedRanges(true);
        try {
            engine.applySequence(ops, repo);
        } finally {
            engine.relocateMovedRanges(false);
        }
        assertTrue(read("Foo").contains("int work(final int used) {"), read("Foo"));
        RefactorOp applied = engine.lastAppliedOps(ops).get(0);
        assertEquals(List.of(6, 43, 6, 48), java.util.Arrays.stream(applied.getRange()).boxed().collect(java.util.stream.Collectors.toList()));
        assertEquals("unread", applied.getText());
    }

    // Re-locating takes exactly one whole-token occurrence inside the anchor: two, or one only inside a longer name,
    // refuse.
    @Test
    void reLocatingRefusesAnAmbiguousOrMissingText() throws Exception {
        commit("Foo", "package org.example;\n\npublic class Foo {\n\n"
                + "    int work(final int used, final Object unread) {\n        int unreadCount = 0;\n        return used;\n    }\n\n"
                + "    int call() {\n        return work(1, null);\n    }\n}\n");
        engine.relocateMovedRanges(true);
        try {
            List<RefactorOp> missing = RefactorOp.listFromJson("[{\"op\":\"remove_parameter\",\"file\":\"" + DIR + "Foo.java\","
                    + "\"anchor\":\"Foo#work(int,Object)\",\"range\":[6,13,6,18],\"text\":\"unreadC\"}]");
            RefactorException none = assertThrows(RefactorException.class, () -> engine.applySequence(missing, repo));
            assertTrue(none.getMessage().contains("occurs nowhere"), none.getMessage());
            List<RefactorOp> twice = RefactorOp.listFromJson("[{\"op\":\"remove_parameter\",\"file\":\"" + DIR + "Foo.java\","
                    + "\"anchor\":\"Foo#work(int,Object)\",\"range\":[6,10,6,12],\"text\":\"int\"}]");
            RefactorException several = assertThrows(RefactorException.class, () -> engine.applySequence(twice, repo));
            assertTrue(several.getMessage().contains("occurs 3 times"), several.getMessage());
        } finally {
            engine.relocateMovedRanges(false);
        }
        assertTrue(read("Foo").contains("final Object unread"), "nothing was changed");
    }

    private static String refused(final String className, final String op, final String needle, final int delta, final int length,
            final String extra) throws Exception {
        RefactorException e = assertThrows(RefactorException.class, () -> apply(className, op, needle, delta, length, extra));
        return e.getMessage();
    }

    private static void commit(final String... namesAndSources) throws Exception {
        assertEquals(0, namesAndSources.length % 2);
        GitUtil.git(repo, "rm", "-q", "-r", "-f", "--ignore-unmatch", "src/main/java/org/example", "src/main/kotlin", "src/test");
        Files.deleteIfExists(repo.resolve(DIR));
        for (int i = 0; i < namesAndSources.length; i += 2) {
            String name = namesAndSources[i].contains(".") ? namesAndSources[i] : namesAndSources[i] + ".java";
            write(repo.resolve(DIR + name), namesAndSources[i + 1]);
        }
        GitUtil.git(repo, "add", "-A");
        GitUtil.git(repo, "commit", "-q", "--allow-empty", "-m", "case");
    }

    private static String read(final String className) throws Exception {
        return new String(Files.readAllBytes(repo.resolve(DIR + className + ".java")), StandardCharsets.UTF_8);
    }

    private static void apply(final String className, final String op, final String needle, final int delta, final int length,
            final String extra) throws Exception {
        applyAt(DIR + className + ".java", className, op, needle, delta, length, extra);
    }

    private static void applyAt(final String path, final String anchor, final String op, final String needle, final int delta,
            final int length, final String extra) throws Exception {
        String source = new String(Files.readAllBytes(repo.resolve(path)), StandardCharsets.UTF_8);
        int start = source.indexOf(needle);
        assertTrue(start >= 0, "no '" + needle + "' in\n" + source);
        start += delta;
        int end = start + length - 1;
        String json = "[{\"op\":\"" + op + "\",\"file\":\"" + path + "\",\"anchor\":\"" + anchor + "\",\"range\":["
                + line(source, start) + "," + column(source, start) + "," + line(source, end) + "," + column(source, end) + "]" + extra + "}]";
        List<RefactorOp> ops = RefactorOp.listFromJson(json);
        engine.applySequence(ops, repo);
    }

    private static String refusedAt(final String path, final String anchor, final String op, final String needle, final int delta,
            final int length, final String extra) {
        RefactorException e = assertThrows(RefactorException.class, () -> applyAt(path, anchor, op, needle, delta, length, extra));
        return e.getMessage();
    }

    private static String readAt(final String path) throws Exception {
        return new String(Files.readAllBytes(repo.resolve(path)), StandardCharsets.UTF_8);
    }

    private static int line(final String source, final int offset) {
        int line = 1;
        for (int i = 0; i < offset; i++) {
            if (source.charAt(i) == '\n') {
                line++;
            }
        }
        return line;
    }

    private static int column(final String source, final int offset) {
        return offset - (source.lastIndexOf('\n', offset - 1) + 1) + 1;
    }

    private static Path sampleProject(final Path dir) throws Exception {
        Path root = Files.createDirectories(dir).toRealPath();
        write(root.resolve("settings.gradle"), "rootProject.name = 'sample'\n");
        write(root.resolve("build.gradle"), "plugins {\n    id 'java'\n}\nsourceSets.main.java.srcDir 'src/main/kotlin'\n");
        write(root.resolve(".gitignore"), ".gradle/\nbuild/\n");
        // A layout unlike IntelliJ's default (java.** last), to show an added import follows the project's.
        write(root.resolve("src/main/java/javax/annotation/Nullable.java"), "package javax.annotation;\n\npublic @interface Nullable {\n}\n");
        write(root.resolve(".editorconfig"), "root = true\n\n[*.java]\nij_java_imports_layout = java.**,|,*,|,$*\n");
        Files.createDirectories(root.resolve("gradle/wrapper"));
        for (String file : List.of("gradlew", "gradle/wrapper/gradle-wrapper.jar", "gradle/wrapper/gradle-wrapper.properties")) {
            Files.copy(Path.of(file), root.resolve(file), StandardCopyOption.COPY_ATTRIBUTES);
        }
        GitUtil.git(root, "init", "-q", "-b", "main");
        GitUtil.git(root, "config", "user.name", "Test");
        GitUtil.git(root, "config", "user.email", "test@example.com");
        GitUtil.git(root, "config", "commit.gpgsign", "false");
        GitUtil.git(root, "add", "-A");
        GitUtil.git(root, "commit", "-q", "-m", "Sample project");
        return root;
    }

    private static void write(final Path file, final String content) throws Exception {
        Files.createDirectories(file.getParent());
        Files.write(file, content.getBytes(StandardCharsets.UTF_8));
    }
}
