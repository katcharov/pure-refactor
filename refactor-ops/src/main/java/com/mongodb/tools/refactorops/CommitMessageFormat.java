package com.mongodb.tools.refactorops;

import com.mongodb.tools.refactorops.json.Json;

import java.util.ArrayList;
import java.util.List;

/**
 * The pure-refactor commit message: PureRefactor: <subject> <optional body> Refactor-Ops-Version: 1 Refactor-Engine:
 * <name>@<version> Refactor-Engine-Config: <digest> ```refactor-ops [ ...ops, pretty-printed... ] ``` The prefix (what
 * a reader of git log sees) and the block (what validate checks) are two halves of one claim: a message with exactly
 * one of them is an error; with neither it is an ordinary commit.
 */
public final class CommitMessageFormat {

    public static final String PREFIX = "PureRefactor: ";

    private static final String VERSION_HEADER = "Refactor-Ops-Version: ";
    private static final String ENGINE_HEADER = "Refactor-Engine: ";
    private static final String CONFIG_HEADER = "Refactor-Engine-Config: ";
    private static final String FENCE_OPEN = "```refactor-ops";
    private static final String FENCE_CLOSE = "```";

    private CommitMessageFormat() {
    }

    /** What a message claims. */
    public static final class Parsed {
        private final String subject;
        private final RefactorOpsBlock block;

        Parsed(final String subject, final RefactorOpsBlock block) {
            this.subject = subject;
            this.block = block;
        }

        public String getSubject() {
            return subject;
        }

        public boolean hasPrefix() {
            return subject.startsWith(PREFIX);
        }

        /** Null when the message carries no refactor-ops block at all. */
        public RefactorOpsBlock getBlock() {
            return block;
        }
    }

    public static Parsed parse(final String message) throws RefactorException {
        String normalized = message.replace("\r\n", "\n");
        String[] lines = normalized.split("\n", -1);
        String subject = lines.length == 0 ? "" : lines[0];
        String version = null;
        String engine = null;
        String config = null;
        int fenceStart = -1;
        int fenceEnd = -1;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (fenceStart >= 0 && fenceEnd < 0) {
                if (line.trim().equals(FENCE_CLOSE)) {
                    fenceEnd = i;
                }
                continue;
            }
            if (line.startsWith(VERSION_HEADER)) {
                version = line.substring(VERSION_HEADER.length()).trim();
            } else if (line.startsWith(ENGINE_HEADER)) {
                engine = line.substring(ENGINE_HEADER.length()).trim();
            } else if (line.startsWith(CONFIG_HEADER)) {
                config = line.substring(CONFIG_HEADER.length()).trim();
            } else if (line.trim().equals(FENCE_OPEN)) {
                if (fenceStart >= 0) {
                    throw new RefactorException("more than one refactor-ops block");
                }
                fenceStart = i;
            }
        }
        boolean anyHeader = version != null || engine != null || config != null;
        if (!anyHeader && fenceStart < 0) {
            return new Parsed(subject, null);
        }
        if (fenceStart < 0) {
            throw new RefactorException("malformed refactor-ops block: headers but no ```refactor-ops fence");
        }
        if (fenceEnd < 0) {
            throw new RefactorException("malformed refactor-ops block: unterminated ```refactor-ops fence");
        }
        if (version == null || engine == null) {
            throw new RefactorException("malformed refactor-ops block: a fence without the "
                    + VERSION_HEADER.trim() + " and " + ENGINE_HEADER.trim() + " headers");
        }
        int formatVersion;
        try {
            formatVersion = Integer.parseInt(version);
        } catch (NumberFormatException e) {
            throw new RefactorException("malformed " + VERSION_HEADER.trim() + " '" + version + "'");
        }
        if (formatVersion != RefactorOpsBlock.CURRENT_FORMAT_VERSION) {
            throw new RefactorException("unsupported " + VERSION_HEADER.trim() + " " + formatVersion);
        }
        int at = engine.lastIndexOf('@');
        if (at <= 0 || at == engine.length() - 1) {
            throw new RefactorException("malformed " + ENGINE_HEADER.trim() + " '" + engine + "' (expected name@version)");
        }
        StringBuilder json = new StringBuilder();
        for (int i = fenceStart + 1; i < fenceEnd; i++) {
            json.append(lines[i]).append('\n');
        }
        List<RefactorOp> ops = RefactorOp.listFromJson(json.toString());
        return new Parsed(subject, new RefactorOpsBlock(formatVersion, engine.substring(0, at), engine.substring(at + 1), config, ops));
    }

    /** Adds the prefix unless the subject already has it. */
    public static String prefixed(final String subject) {
        return subject.startsWith(PREFIX) ? subject : PREFIX + subject;
    }

    public static String format(final String subject, final String body, final RefactorOpsBlock block) {
        StringBuilder out = new StringBuilder();
        out.append(prefixed(subject.trim())).append("\n\n");
        if (body != null && !body.trim().isEmpty()) {
            out.append(body.trim()).append("\n\n");
        }
        out.append(VERSION_HEADER).append(block.getFormatVersion()).append('\n');
        out.append(ENGINE_HEADER).append(block.getEngineName()).append('@').append(block.getEngineVersion()).append('\n');
        if (block.getConfigDigest() != null) {
            out.append(CONFIG_HEADER).append(block.getConfigDigest()).append('\n');
        }
        out.append('\n').append(FENCE_OPEN).append('\n');
        List<Object> ops = new ArrayList<>();
        for (RefactorOp op : block.getOps()) {
            ops.add(op.toJsonMap());
        }
        out.append(Json.writePretty(ops)).append('\n');
        out.append(FENCE_CLOSE).append('\n');
        return out.toString();
    }
}
