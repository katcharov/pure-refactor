package com.mongodb.tools.refactorops;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Replays ops through an engine. */
public final class OpReplayer {

    private OpReplayer() {
    }

    public static void replay(final RefactorEngine engine, final List<RefactorOp> ops, final Path workingDir) throws RefactorException {
        for (RefactorOp op : ops) {
            if (!RefactorOp.KNOWN_OPS.contains(op.getOp())) {
                throw new UnsupportedOpException("unknown op '" + op.getOp() + "'");
            }
        }
        engine.applySequence(ops, workingDir);
    }

    static void replayOneByOne(final RefactorEngine engine, final List<RefactorOp> ops, final Path workingDir) throws RefactorException {
        Path root = GitUtil.toplevel(workingDir);
        for (int i = 0; i < ops.size(); i++) {
            RefactorOp op = ops.get(i);
            Path file = root.resolve(op.getFile());
            crossCheck(engine, op, file, i);
            String before = read(file);
            engine.apply(op, workingDir);
            if (before.equals(read(file))) {
                throw new NoOpFailureException("op " + i + " (" + op.toJson() + ") reported success but did not change " + op.getFile());
            }
        }
    }

    public static void crossCheck(final RefactorEngine engine, final RefactorOp op, final Path file, final int index) throws RefactorException {
        int[] anchorRange = engine.resolveAnchor(op.getAnchor(), file);
        if (!LineIndex.contains(anchorRange, op.getRange())) {
            throw new AnchorMismatchException("op " + index + ": anchor '" + op.getAnchor() + "' resolves to "
                    + LineIndex.format(anchorRange) + ", which does not contain the recorded range " + LineIndex.format(op.getRange()));
        }
    }

    private static String read(final Path file) throws RefactorException {
        try {
            return new String(Files.readAllBytes(file), java.nio.charset.StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new RefactorException("cannot read " + file, e);
        }
    }
}
