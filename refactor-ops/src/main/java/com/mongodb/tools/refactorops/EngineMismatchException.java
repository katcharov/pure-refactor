package com.mongodb.tools.refactorops;

/** The local engine's name, version or config digest differs from the one a commit pins. */
public class EngineMismatchException extends RefactorException {
    private static final long serialVersionUID = 1L;

    public EngineMismatchException(final String message) {
        super(message);
    }

    public EngineMismatchException(final String message, final Throwable cause) {
        super(message, cause);
    }
}
