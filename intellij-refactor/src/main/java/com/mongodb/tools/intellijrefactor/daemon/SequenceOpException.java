package com.mongodb.tools.intellijrefactor.daemon;

/** A failure of op opIndex inside an apply_sequence; the rest of the sequence is aborted. */
public final class SequenceOpException extends DaemonException {
    private static final long serialVersionUID = 1L;

    private final int opIndex;

    public SequenceOpException(final int opIndex, final DaemonException cause) {
        super(cause.getCode(), "op " + opIndex + ": " + cause.getMessage(), cause);
        this.opIndex = opIndex;
    }

    public int getOpIndex() {
        return opIndex;
    }
}
