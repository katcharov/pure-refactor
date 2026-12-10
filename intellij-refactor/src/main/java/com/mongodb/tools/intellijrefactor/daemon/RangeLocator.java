package com.mongodb.tools.intellijrefactor.daemon;

import com.intellij.openapi.editor.Document;
import com.intellij.openapi.util.TextRange;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiJavaFile;

import java.util.ArrayList;
import java.util.List;

// The text range an op runs on. The op's range is the address; its optional text (what the range covered when the op was
// recorded) is checked against it.
final class RangeLocator {

    private RangeLocator() {
    }

    static TextRange locate(final PsiFile file, final Document document, final int[] requested, final String text, final String anchor,
            final boolean relocate) {
        TextRange range = null;
        DaemonException outside = null;
        try {
            range = RangeUtil.toTextRange(document, requested);
        } catch (DaemonException e) {
            outside = e;
        }
        if (text == null) {
            if (outside != null) {
                throw outside;
            }
            return range;
        }
        String covered = range == null ? null : document.getText(range);
        if (text.equals(covered)) {
            return range;
        }
        String found = covered == null ? "is outside the file" : "covers '" + abbreviate(covered) + "'";
        if (!relocate) {
            throw new DaemonException("RANGE_NOT_RESOLVED", "range " + RangeUtil.format(requested) + " " + found + ", not the op's text '"
                    + abbreviate(text) + "' (a range from an older state of the file: commit/apply --relocate re-locates it by its anchor)");
        }
        if (anchor == null || !(file instanceof PsiJavaFile)) {
            throw new DaemonException("RANGE_NOT_RESOLVED", "range " + RangeUtil.format(requested) + " " + found
                    + "; it cannot be re-located without an anchor in a Java file");
        }
        PsiElement scope = AnchorLookup.resolve((PsiJavaFile) file, anchor);
        TextRange within = scope.getTextRange();
        CharSequence chars = document.getImmutableCharSequence();
        List<TextRange> matches = new ArrayList<>();
        String source = chars.subSequence(within.getStartOffset(), within.getEndOffset()).toString();
        for (int at = source.indexOf(text); at >= 0; at = source.indexOf(text, at + 1)) {
            TextRange candidate = TextRange.from(within.getStartOffset() + at, text.length());
            if (onTokenBoundaries(file, candidate)) {
                matches.add(candidate);
            }
        }
        if (matches.size() != 1) {
            List<String> where = new ArrayList<>();
            for (TextRange match : matches) {
                where.add(RangeUtil.format(RangeUtil.fromTextRange(document, match)));
            }
            throw new DaemonException("RANGE_NOT_RESOLVED", "range " + RangeUtil.format(requested) + " " + found + ", and the op's text '"
                    + abbreviate(text) + "' occurs " + (matches.isEmpty() ? "nowhere" : matches.size() + " times " + where)
                    + " as whole tokens in '" + anchor + "': not re-located (re-locating takes exactly one occurrence); point the range by hand");
        }
        TextRange relocated = matches.get(0);
        OpExecutor.log("relocate: range " + RangeUtil.format(requested) + " " + found + "; re-located by anchor '" + anchor
                + "' and text '" + abbreviate(text) + "' to " + RangeUtil.format(RangeUtil.fromTextRange(document, relocated)));
        return relocated;
    }

    // Whether the range starts where a token starts and ends where a token ends (never inside an identifier).
    private static boolean onTokenBoundaries(final PsiFile file, final TextRange range) {
        PsiElement first = file.findElementAt(range.getStartOffset());
        PsiElement last = file.findElementAt(range.getEndOffset() - 1);
        return first != null && last != null && first.getTextRange().getStartOffset() == range.getStartOffset()
                && last.getTextRange().getEndOffset() == range.getEndOffset();
    }

    private static String abbreviate(final String text) {
        String oneLine = text.replace("\n", "\\n");
        return oneLine.length() <= 80 ? oneLine : oneLine.substring(0, 77) + "...";
    }
}
