package com.mongodb.tools.refactorops;

import java.nio.file.Path;

// An engine that claims success and changes nothing: the harness must call that a failure.
final class SilentNoOpTestEngine implements RefactorEngine {

    private final EchoEngine anchors = new EchoEngine();

    @Override
    public String name() {
        return "silent";
    }

    @Override
    public String version() {
        return "1";
    }

    @Override
    public String configDigest() {
        return "none";
    }

    @Override
    public int[] resolveAnchor(final String anchor, final Path file) throws RefactorException {
        return anchors.resolveAnchor(anchor, file);
    }

    @Override
    public void apply(final RefactorOp op, final Path workingDir) {
    }
}
