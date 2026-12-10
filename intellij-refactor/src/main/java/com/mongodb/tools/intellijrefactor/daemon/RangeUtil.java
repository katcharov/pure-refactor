package com.mongodb.tools.intellijrefactor.daemon;

import com.intellij.openapi.editor.Document;
import com.intellij.openapi.util.TextRange;

import java.util.List;

/**
 * Converts between an op's range ([startLine, startCol, endLine, endCol], 1-based, inclusive, columns counted in
 * characters) and document offsets ([start, end)).
 */
public final class RangeUtil {

    private RangeUtil() {
    }

    public static int[] fromJson(final Object value) {
        if (!(value instanceof List) || ((List<?>) value).size() != 4) {
            throw new DaemonException("BAD_REQUEST", "range must be an array of 4 integers: " + value);
        }
        int[] range = new int[4];
        for (int i = 0; i < 4; i++) {
            Object element = ((List<?>) value).get(i);
            if (!(element instanceof Number)) {
                throw new DaemonException("BAD_REQUEST", "range must be an array of 4 integers: " + value);
            }
            range[i] = ((Number) element).intValue();
        }
        return range;
    }

    public static TextRange toTextRange(final Document document, final int[] range) {
        int start = offset(document, range[0], range[1]);
        int end = offset(document, range[2], range[3]) + 1;
        if (end <= start || end > document.getTextLength()) {
            throw new DaemonException("RANGE_NOT_RESOLVED", "range " + format(range) + " is empty or outside the file");
        }
        return new TextRange(start, end);
    }

    private static int offset(final Document document, final int line, final int column) {
        if (line < 1 || line > document.getLineCount() || column < 1) {
            throw new DaemonException("RANGE_NOT_RESOLVED", "line/column " + line + ":" + column + " is outside the file");
        }
        int lineStart = document.getLineStartOffset(line - 1);
        int lineEnd = document.getLineEndOffset(line - 1);
        int offset = lineStart + column - 1;
        if (offset >= lineEnd) {
            throw new DaemonException("RANGE_NOT_RESOLVED", "column " + column + " is past the end of line " + line + " ('"
                    + document.getText(new TextRange(lineStart, lineEnd)) + "'; document length " + document.getTextLength() + ")");
        }
        return offset;
    }

    public static int[] fromTextRange(final Document document, final TextRange textRange) {
        int startLine = document.getLineNumber(textRange.getStartOffset());
        int endOffset = textRange.getEndOffset() - 1;
        int endLine = document.getLineNumber(endOffset);
        return new int[] {
                startLine + 1, textRange.getStartOffset() - document.getLineStartOffset(startLine) + 1,
                endLine + 1, endOffset - document.getLineStartOffset(endLine) + 1};
    }

    public static String format(final int[] range) {
        return "[" + range[0] + "," + range[1] + "," + range[2] + "," + range[3] + "]";
    }
}
