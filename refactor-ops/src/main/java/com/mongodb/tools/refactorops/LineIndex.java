package com.mongodb.tools.refactorops;

/** Ranges are [startLine, startCol, endLine, endCol], 1-based and inclusive. */
public final class LineIndex {

    private LineIndex() {
    }

    /** Whether outer contains inner. */
    public static boolean contains(final int[] outer, final int[] inner) {
        return compare(outer[0], outer[1], inner[0], inner[1]) <= 0 && compare(inner[2], inner[3], outer[2], outer[3]) <= 0;
    }

    private static int compare(final int line1, final int col1, final int line2, final int col2) {
        return line1 != line2 ? Integer.compare(line1, line2) : Integer.compare(col1, col2);
    }

    public static String format(final int[] range) {
        return "[" + range[0] + "," + range[1] + "," + range[2] + "," + range[3] + "]";
    }

    /** Offset of a 1-based line/column in text, or -1 when outside it. */
    public static int offset(final String text, final int line, final int column) {
        int current = 1;
        int index = 0;
        while (current < line) {
            index = text.indexOf('\n', index);
            if (index < 0) {
                return -1;
            }
            index++;
            current++;
        }
        int lineEnd = text.indexOf('\n', index);
        if (lineEnd < 0) {
            lineEnd = text.length();
        }
        int offset = index + column - 1;
        return column >= 1 && offset < lineEnd ? offset : -1;
    }
}
