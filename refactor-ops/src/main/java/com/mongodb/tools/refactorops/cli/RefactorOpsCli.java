package com.mongodb.tools.refactorops.cli;

import com.mongodb.tools.refactorops.OpCatalog;
import com.mongodb.tools.refactorops.RefactorEngine;
import com.mongodb.tools.refactorops.RefactorException;
import com.mongodb.tools.refactorops.RefactorOp;
import com.mongodb.tools.refactorops.RefactorOpsHarness;
import com.mongodb.tools.refactorops.intellij.IntellijEngine;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The refactor-ops command line; refactor-ops help prints usage(). */
public final class RefactorOpsCli {

    private static final class Command {
        private final String name;
        private final String synopsis;
        private final String description;
        private final Set<String> flags;
        private final Set<String> valueOptions;

        Command(final String name, final String synopsis, final String description, final Set<String> flags,
                final Set<String> valueOptions) {
            this.name = name;
            this.synopsis = synopsis;
            this.description = description;
            this.flags = flags;
            this.valueOptions = valueOptions;
        }
    }

    private static final Map<String, Command> COMMANDS = new LinkedHashMap<>();

    private static final Map<String, String> OPTIONS = new LinkedHashMap<>();

    static {
        command("validate", "validate <rev> [--repo <dir>] [--engine <name>] [--no-compile] [--keep] [--cold]",
                "replay the ops recorded in <rev>'s message on <rev>^ (in a throwaway worktree) and require <rev>'s exact tree",
                Set.of("--no-compile", "--keep", "--cold"), Set.of("--repo", "--engine"));
        command("apply", "apply --ops <ops.json> [--dir <dir>] [--engine <name>] [--no-compile] [--relocate]",
                "apply the ops to the working tree at --dir (the one command that edits a tree in place; nothing is committed)",
                Set.of("--no-compile", "--relocate"), Set.of("--ops", "--dir", "--engine"));
        command("commit", "commit --ops <ops.json> -m <subject> [--body <text>] [--repo <dir>] [--engine <name>] [--no-compile] [--relocate]",
                "apply the ops to the clean tree at --repo, replay them independently from HEAD, and commit with the ops recorded",
                Set.of("--no-compile", "--relocate"), Set.of("--ops", "-m", "--body", "--repo", "--engine"));
        command("stop-daemon", "stop-daemon", "stop the running IntelliJ daemon (after rebuilding the tool, or when done)",
                Set.of(), Set.of());
        command("ops", "ops", "list the ops the intellij engine implements", Set.of(), Set.of());
        command("describe", "describe <op>", "print the fields an op takes and an example of it", Set.of(), Set.of());
        command("help", "help [<command>]", "print this help, or one command's", Set.of(), Set.of());
        OPTIONS.put("--repo <dir>", "the repository (default: the current directory)");
        OPTIONS.put("--dir <dir>", "the working tree apply edits (default: the current directory)");
        OPTIONS.put("--ops <ops.json>", "a JSON array of ops (see `refactor-ops ops` and `describe <op>`)");
        OPTIONS.put("-m <subject>", "the commit subject; commit adds the 'PureRefactor: ' prefix itself");
        OPTIONS.put("--body <text>", "an optional commit body (the reason for the change)");
        OPTIONS.put("--engine <name>", "intellij (the default) or echo (a literal-rename test double; never for a real edit)");
        OPTIONS.put("--no-compile", "skip the compile gate (validate still compiles unless it gets the flag itself)");
        OPTIONS.put("--keep", "validate: leave the replay worktree in place and print its path");
        OPTIONS.put("--cold", "validate: stop a running daemon first, so the replay boots a fresh one");
        OPTIONS.put("--relocate", "apply/commit: an op whose range no longer covers its \"text\" is found again by that text, once, "
                + "inside its anchor (else refused); commit records the range it ran on, apply prints the ops as applied");
        OPTIONS.put("-h, --help", "print help (after a command: that command's)");
    }

    private static final String ENVIRONMENT = String.join("\n",
            "environment:",
            "  IDEA_HOME                 the IntelliJ IDEA Community 2025.2 install the daemon runs on; unset: the one",
            "                            standard install location holding build " + IntellijEngine.IDE_BUILD + " (refused if none or several)",
            "  JAVA_HOME                 the JDK the target project's code is resolved against (the IDE's project SDK)",
            "  REFACTOR_OPS_GRADLE_ARGS  extra Gradle arguments for the compile gate",
            "  REFACTOR_OPS_GATE_TASKS   extra Gradle tasks the gate runs in each project owning a changed file",
            "                            (e.g. \"checkstyleMain checkstyleTest\"); a check only, never part of a record",
            "  REFACTOR_OPS_JAVA_OPTS    extra JVM options: -Drefactorops.intellij.cacheDir=<dir> (the daemon's cache and",
            "                            shadow worktree), -Drefactorops.worktreeRoot=<dir> (where validate/commit create",
            "                            worktrees), -Drefactorops.processTimeoutMs=<ms> (bound on every git/Gradle command)");

    private static final String EXIT_STATUS = "exit status: 0 success/PASS, 1 FAIL or refused, 2 usage error, 3 internal error";

    private RefactorOpsCli() {
    }

    private static void command(final String name, final String synopsis, final String description, final Set<String> flags,
            final Set<String> valueOptions) {
        COMMANDS.put(name, new Command(name, synopsis, description, flags, valueOptions));
    }

    public static void main(final String[] args) {
        System.exit(run(args));
    }

    static int run(final String[] args) {
        return run(args, System.out);
    }

    static int run(final String[] args, final PrintStream out) {
        if (args.length == 0) {
            return usageError("missing command");
        }
        String name = args[0];
        if (isHelp(name)) {
            out.print(usage());
            return 0;
        }
        Command command = COMMANDS.get(name);
        if (command == null) {
            return usageError("unknown command '" + name + "'");
        }
        List<String> positional = new ArrayList<>();
        Map<String, String> options = new HashMap<>();
        for (int i = 1; i < args.length; i++) {
            String arg = args[i];
            if (isHelp(arg)) {
                out.print(usage(command));
                return 0;
            }
            if (command.flags.contains(arg)) {
                options.put(arg, "true");
            } else if (arg.startsWith("-")) {
                if (!command.valueOptions.contains(arg)) {
                    return usageError(name + " has no option " + arg, command);
                }
                if (i + 1 >= args.length) {
                    return usageError("missing value for " + arg, command);
                }
                options.put(arg, args[++i]);
            } else {
                positional.add(arg);
            }
        }
        boolean compile = !options.containsKey("--no-compile");
        try {
            switch (name) {
                case "help": {
                    if (positional.size() > 1) {
                        return usageError("help takes at most one <command>", command);
                    }
                    if (positional.isEmpty()) {
                        out.print(usage());
                        return 0;
                    }
                    Command about = COMMANDS.get(positional.get(0));
                    if (about == null) {
                        return usageError("unknown command '" + positional.get(0) + "'");
                    }
                    out.print(usage(about));
                    return 0;
                }
                case "ops": {
                    if (!positional.isEmpty()) {
                        return usageError("ops takes no arguments", command);
                    }
                    for (OpCatalog.Entry entry : OpCatalog.entries()) {
                        out.println(String.format("  %-27s %s", entry.op(), entry.summary()));
                    }
                    out.println("\n`refactor-ops describe <op>` prints an op's fields and an example.");
                    return 0;
                }
                case "describe": {
                    if (positional.size() != 1) {
                        return usageError("describe takes exactly one <op>", command);
                    }
                    OpCatalog.Entry entry = OpCatalog.entry(positional.get(0));
                    if (entry == null) {
                        return usageError("no engine implements an op '" + positional.get(0) + "' (see `refactor-ops ops`)");
                    }
                    out.print(OpCatalog.describe(entry));
                    return 0;
                }
                case "validate": {
                    if (positional.size() != 1) {
                        return usageError("validate takes exactly one <rev>", command);
                    }
                    try (RefactorEngine engine = EngineRegistry.create(options.getOrDefault("--engine", "intellij"))) {
                        if (options.containsKey("--cold") && engine instanceof IntellijEngine) {
                            System.err.println(((IntellijEngine) engine).stopDaemon() ? "stopped the running daemon (cold run)"
                                    : "no daemon running (cold run)");
                        }
                        Path repo = Path.of(options.getOrDefault("--repo", ".")).toAbsolutePath();
                        boolean pass = new RefactorOpsHarness(engine, compile, out).validate(positional.get(0), repo,
                                options.containsKey("--keep"));
                        return pass ? 0 : 1;
                    }
                }
                case "apply": {
                    if (!positional.isEmpty()) {
                        return usageError("apply takes no positional arguments", command);
                    }
                    List<RefactorOp> ops = readOps(options);
                    try (RefactorEngine engine = EngineRegistry.create(options.getOrDefault("--engine", "intellij"))) {
                        new RefactorOpsHarness(engine, compile, out).apply(ops,
                                Path.of(options.getOrDefault("--dir", ".")).toAbsolutePath(), options.containsKey("--relocate"));
                        return 0;
                    }
                }
                case "commit": {
                    if (!positional.isEmpty()) {
                        return usageError("commit takes no positional arguments (quote the -m subject)", command);
                    }
                    String subject = options.get("-m");
                    if (subject == null) {
                        return usageError("commit needs -m <subject>", command);
                    }
                    List<RefactorOp> ops = readOps(options);
                    try (RefactorEngine engine = EngineRegistry.create(options.getOrDefault("--engine", "intellij"))) {
                        new RefactorOpsHarness(engine, compile, out).commit(ops, subject, options.get("--body"),
                                Path.of(options.getOrDefault("--repo", ".")).toAbsolutePath(), options.containsKey("--relocate"));
                        return 0;
                    }
                }
                case "stop-daemon": {
                    if (!positional.isEmpty()) {
                        return usageError("stop-daemon takes no arguments", command);
                    }
                    boolean stopped = new IntellijEngine().stopDaemon();
                    out.println(stopped ? "stopped the IntelliJ daemon" : "no IntelliJ daemon was running");
                    return 0;
                }
                default:
                    throw new IllegalStateException(name);
            }
        } catch (RefactorException e) {
            out.println("FAIL: " + e.getMessage());
            return 1;
        } catch (RuntimeException e) {
            // Not a verdict on the record: the tool itself failed (e.g. a malformed daemon answer).
            out.println("FAIL: internal error: " + e);
            e.printStackTrace(System.err);
            return 3;
        }
    }

    private static boolean isHelp(final String arg) {
        return "--help".equals(arg) || "-h".equals(arg);
    }

    private static List<RefactorOp> readOps(final Map<String, String> options) throws RefactorException {
        String file = options.get("--ops");
        if (file == null) {
            throw new RefactorException("--ops <ops.json> is required");
        }
        try {
            return RefactorOp.listFromJson(new String(Files.readAllBytes(Path.of(file)), StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new RefactorException("cannot read " + file, e);
        }
    }

    static String usage() {
        StringBuilder text = new StringBuilder("usage: refactor-ops <command> [options]\n\ncommands:\n");
        for (Command command : COMMANDS.values()) {
            text.append("  ").append(command.synopsis).append("\n      ").append(command.description).append("\n");
        }
        text.append("\noptions:\n");
        for (Map.Entry<String, String> option : OPTIONS.entrySet()) {
            text.append(String.format("  %-18s %s%n", option.getKey(), option.getValue()));
        }
        text.append("\n").append(ENVIRONMENT).append("\n\n").append(EXIT_STATUS).append("\n");
        text.append("\nDocumentation: README.md next to refactor-ops.sh (an agent: LLM-GUIDE.md).\n");
        return text.toString();
    }

    static String usage(final Command command) {
        StringBuilder text = new StringBuilder("usage: refactor-ops ").append(command.synopsis).append("\n\n")
                .append(command.description).append("\n");
        List<String> taken = new ArrayList<>();
        for (Map.Entry<String, String> option : OPTIONS.entrySet()) {
            String flag = option.getKey().split(" ")[0];
            if (command.flags.contains(flag) || command.valueOptions.contains(flag)) {
                taken.add(String.format("  %-18s %s%n", option.getKey(), option.getValue()));
            }
        }
        if (!taken.isEmpty()) {
            text.append("\noptions:\n");
            taken.forEach(text::append);
        }
        if (!command.name.equals("ops") && !command.name.equals("describe") && !command.name.equals("help")) {
            text.append("\n").append(ENVIRONMENT).append("\n");
        }
        text.append("\n").append(EXIT_STATUS).append("\n");
        return text.toString();
    }

    private static int usageError(final String problem) {
        System.err.println("refactor-ops: " + problem);
        System.err.println("run `refactor-ops help` for every command, option and environment variable");
        return 2;
    }

    private static int usageError(final String problem, final Command command) {
        System.err.println("refactor-ops: " + problem);
        System.err.print(usage(command));
        return 2;
    }
}
