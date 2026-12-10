package com.mongodb.tools.refactorops;

/** The engine does not implement the op kind. */
public class UnsupportedOpException extends RefactorException {
    private static final long serialVersionUID = 1L;

    public UnsupportedOpException(final String message) {
        super(message);
    }

    public UnsupportedOpException(final String message, final Throwable cause) {
        super(message, cause);
    }
}
