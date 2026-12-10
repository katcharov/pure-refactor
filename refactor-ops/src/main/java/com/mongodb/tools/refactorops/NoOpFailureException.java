package com.mongodb.tools.refactorops;

/** An op reported success but changed nothing; a no-op is always a failure. */
public class NoOpFailureException extends RefactorException {
    private static final long serialVersionUID = 1L;

    public NoOpFailureException(final String message) {
        super(message);
    }

    public NoOpFailureException(final String message, final Throwable cause) {
        super(message, cause);
    }
}
