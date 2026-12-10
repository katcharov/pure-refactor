package com.mongodb.tools.intellijrefactor;

import java.io.PrintWriter;
import java.io.StringWriter;

/** The daemon's log: standard output, which the launcher appends to <cacheDir>/daemon.log. */
public final class DaemonLog {

    private static final long START = System.currentTimeMillis();

    private DaemonLog() {
    }

    public static void log(final String message) {
        System.out.println("intellij-refactor [t+" + (System.currentTimeMillis() - START) + "ms] " + message);
        System.out.flush();
    }

    public static String stackTrace(final Throwable t) {
        StringWriter writer = new StringWriter();
        t.printStackTrace(new PrintWriter(writer));
        return writer.toString();
    }
}
