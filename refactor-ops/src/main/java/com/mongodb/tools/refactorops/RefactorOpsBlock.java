package com.mongodb.tools.refactorops;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The machine-readable half of a pure-refactor commit message: format version, the engine (name@version) and its
 * config digest, and the ops.
 */
public final class RefactorOpsBlock {

    public static final int CURRENT_FORMAT_VERSION = 1;

    private final int formatVersion;
    private final String engineName;
    private final String engineVersion;
    private final String configDigest;
    private final List<RefactorOp> ops;

    public RefactorOpsBlock(final int formatVersion, final String engineName, final String engineVersion, final String configDigest,
            final List<RefactorOp> ops) {
        this.formatVersion = formatVersion;
        this.engineName = engineName;
        this.engineVersion = engineVersion;
        this.configDigest = configDigest;
        this.ops = Collections.unmodifiableList(new ArrayList<>(ops));
    }

    public int getFormatVersion() {
        return formatVersion;
    }

    public String getEngineName() {
        return engineName;
    }

    public String getEngineVersion() {
        return engineVersion;
    }

    /** May be null for a record that has no Refactor-Engine-Config line. */
    public String getConfigDigest() {
        return configDigest;
    }

    public List<RefactorOp> getOps() {
        return ops;
    }
}
