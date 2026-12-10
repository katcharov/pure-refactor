package com.mongodb.tools.refactorops;

import java.nio.file.Path;
import java.util.List;

/**
 * A refactoring backend. name()/version()/configDigest() are pinned in every record and compared on validate: the
 * version is bumped whenever the same op may produce different bytes, and the digest describes any configuration that
 * can.
 */
public interface RefactorEngine extends AutoCloseable {

    String name();

    String version();

    // The configuration this engine applies, as recorded in Refactor-Engine-Config.
    String configDigest();

    // Adopts the settings a record states in its Refactor-Engine-Config, replacing any adopted before, so a record
    // replays with the settings it was made with (validate); null adopts none, so the engine derives every setting from
    // the target project (apply, commit, a record without a config).
    default void adoptRecordedConfig(final String recordedConfigDigest) throws RefactorException {
    }

    // Files (repo-relative) whose build projects the compile gate must compile besides the changed files, collected over
    // the ops applied since adoptRecordedConfig: sources of a statically compiled language that mention what an op
    // changed, where the engine could neither resolve nor rewrite the mention.
    default List<String> additionalGateFiles() {
        return List.of();
    }

    // Per op of the last applySequence, the Groovy usages it went ahead with without being able to verify them ({file,
    // line, kind} each; Groovy is test code only, a broken call fails when the tests run).
    default List<List<Object>> unverifiedGroovy() {
        return List.of();
    }

    int[] resolveAnchor(String anchor, Path file) throws RefactorException;

    // Whether the next applySequence re-locates an op whose range no longer covers its RefactorOp.getText: by that text,
    // exactly once inside the element its anchor names (else it refuses).
    default void relocateMovedRanges(final boolean relocate) throws RefactorException {
        if (relocate) {
            throw new RefactorException("the " + name() + " engine cannot re-locate ranges (--relocate needs the intellij engine)");
        }
    }

    // ops (the ones last given to applySequence) as the engine ran them: each with the range it ran on and the text that
    // range covered.
    default List<RefactorOp> lastAppliedOps(final List<RefactorOp> ops) {
        return ops;
    }

    void apply(RefactorOp op, Path workingDir) throws RefactorException;

    default void applySequence(final List<RefactorOp> ops, final Path workingDir) throws RefactorException {
        OpReplayer.replayOneByOne(this, ops, workingDir);
    }

    default boolean checksSequencesItself() {
        return false;
    }

    // Releases whatever the engine holds (connections, sessions); never stops a shared daemon.
    default void close() {
    }
}
