package com.mongodb.tools.intellijrefactor.daemon;

/**
 * A request failure with a stable machine-readable code; becomes {"status":"error","code":...,"message":...} on the
 * wire.
 */
public class DaemonException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private final String code;

    public DaemonException(final String code, final String message) {
        super(message);
        this.code = code;
    }

    public DaemonException(final String code, final String message, final Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    public String getCode() {
        return code;
    }
}
