package com.mongodb.tools.refactorops;

/** Any failure to parse, replay or check a refactoring; always loud, never a silent pass. */
public class RefactorException extends Exception {
    private static final long serialVersionUID = 1L;

    public RefactorException(final String message) {
        super(message);
    }

    public RefactorException(final String message, final Throwable cause) {
        super(message, cause);
    }
}
