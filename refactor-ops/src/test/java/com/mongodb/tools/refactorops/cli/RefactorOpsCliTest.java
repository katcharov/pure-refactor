package com.mongodb.tools.refactorops.cli;

import com.mongodb.tools.refactorops.OpCatalog;
import com.mongodb.tools.refactorops.RefactorOp;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RefactorOpsCliTest {

    @Test
    void usageErrorsExitWithTwo() {
        assertEquals(2, RefactorOpsCli.run(new String[0]));
        assertEquals(2, RefactorOpsCli.run(new String[] {"frobnicate"}));
        assertEquals(2, RefactorOpsCli.run(new String[] {"validate", "--rep", "/tmp", "HEAD"}), "a misspelt option is refused, not ignored");
        assertEquals(2, RefactorOpsCli.run(new String[] {"validate", "--no-compil", "HEAD"}), "and does not swallow the next argument");
        assertEquals(2, RefactorOpsCli.run(new String[] {"validate", "--repo"}));
        assertEquals(2, RefactorOpsCli.run(new String[] {"apply", "--keep", "--ops", "x.json"}), "an option of another command is refused");
        assertEquals(2, RefactorOpsCli.run(new String[] {"describe", "no_such_op"}));
    }

    @Test
    void helpListsEveryCommandOptionAndEnvironmentVariable() {
        for (String[] args : new String[][] {{"help"}, {"--help"}, {"-h"}}) {
            String help = output(0, args);
            for (String expected : new String[] {"validate <rev>", "apply --ops", "commit --ops", "stop-daemon", "ops", "describe <op>",
                    "--repo", "--dir", "--engine", "--no-compile", "--keep", "--cold", "--body", "-m <subject>",
                    "IDEA_HOME", "JAVA_HOME", "REFACTOR_OPS_GRADLE_ARGS", "REFACTOR_OPS_GATE_TASKS", "REFACTOR_OPS_JAVA_OPTS",
                    "refactorops.intellij.cacheDir", "refactorops.worktreeRoot", "refactorops.processTimeoutMs", "exit status"}) {
                assertTrue(help.contains(expected), "'" + expected + "' in\n" + help);
            }
        }
    }

    @Test
    void aCommandsHelpNamesItsOwnOptions() {
        String help = output(0, "validate", "--help");
        assertTrue(help.startsWith("usage: refactor-ops validate <rev>"), help);
        assertTrue(help.contains("--cold") && !help.contains("--ops"), help);
        assertEquals(help, output(0, "help", "validate"));
        assertTrue(output(0, "commit", "-h").contains("-m <subject>"));
    }

    @Test
    void opsAndDescribeCoverEveryOpAndEveryExampleParses() throws Exception {
        String list = output(0, "ops");
        String readme = new String(Files.readAllBytes(Path.of("README.md")), StandardCharsets.UTF_8);
        for (OpCatalog.Entry entry : OpCatalog.entries()) {
            assertTrue(RefactorOp.KNOWN_OPS.contains(entry.op()), entry.op());
            assertTrue(list.contains(entry.op()), entry.op());
            String described = output(0, "describe", entry.op());
            assertTrue(described.contains(entry.example()), described);
            for (OpCatalog.Field field : entry.fields()) {
                assertTrue(described.contains(field.name()), described);
            }
            RefactorOp op = RefactorOp.fromJson(com.mongodb.tools.refactorops.json.Json.parse(entry.example()));
            assertEquals(entry.op(), op.getOp());
            assertTrue(readme.contains(entry.example()), "README.md shows the example of " + entry.op() + ":\n" + entry.example());
        }
    }

    private static String output(final int status, final String... args) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        assertEquals(status, RefactorOpsCli.run(args, new PrintStream(bytes, true, StandardCharsets.UTF_8)));
        return bytes.toString(StandardCharsets.UTF_8);
    }
}
