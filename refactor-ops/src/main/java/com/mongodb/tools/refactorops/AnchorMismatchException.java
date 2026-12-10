package com.mongodb.tools.refactorops;

/** An anchor resolves to zero or several elements, or to one that does not contain the op's range. */
public class AnchorMismatchException extends RefactorException {
    private static final long serialVersionUID = 1L;

    public AnchorMismatchException(final String message) {
        super(message);
    }

    public AnchorMismatchException(final String message, final Throwable cause) {
        super(message, cause);
    }
}
