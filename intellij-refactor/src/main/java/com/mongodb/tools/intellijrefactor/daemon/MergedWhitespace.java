package com.mongodb.tools.intellijrefactor.daemon;

import com.intellij.application.options.CodeStyle;
import com.intellij.lang.java.JavaLanguage;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.RangeMarker;
import com.intellij.openapi.editor.event.DocumentEvent;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.TextRange;
import com.intellij.psi.JavaTokenType;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiCodeBlock;
import com.intellij.psi.PsiComment;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiJavaFile;
import com.intellij.psi.PsiJavaToken;
import com.intellij.psi.PsiWhiteSpace;
import com.intellij.psi.codeStyle.CodeStyleManager;
import com.intellij.psi.codeStyle.CommonCodeStyleSettings;
import com.intellij.psi.util.PsiTreeUtil;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

// The whitespace an op's deletions merged, given back to IntelliJ's formatter with a setting derived from the position:
// block-blank-lines=formatter: a blank line in the whitespace that a deletion left directly after the { or directly
// before the } of a code block or class body (the first or last statements went; a last member went) is reformatted by
// IntelliJ's formatter (CodeStyleManager.reformatText over exactly that whitespace) with KEEP_BLANK_LINES_IN_CODE,
// KEEP_BLANK_LINES_BEFORE_RBRACE and KEEP_BLANK_LINES_IN_DECLARATIONS 0 for that call: the formatter's own spacing after
// { / before } (JavaSpacePropertyProcessor.processCodeBlock) then keeps one line break and no blank line.
final class MergedWhitespace {

    private MergedWhitespace() {
    }

    // The token after a deletion, and whether a blank line was already right after the '{' / before the '}' before it.
    private static final class Deletion {
        private final RangeMarker next;
        private final boolean blankAfterLbraceBefore;
        private final boolean blankBeforeRbraceBefore;
        // The token's column right after the deletion (the whitespace the deletion merged), -1 unless it starts its
        // line.
        private final int column;

        Deletion(final RangeMarker next, final boolean blankAfterLbraceBefore, final boolean blankBeforeRbraceBefore, final int column) {
            this.column = column;
            this.next = next;
            this.blankAfterLbraceBefore = blankAfterLbraceBefore;
            this.blankBeforeRbraceBefore = blankBeforeRbraceBefore;
        }
    }

    // The token after each deletion of the op, by document.
    static final class Tracker {
        private final Map<Document, List<Deletion>> deletions = new LinkedHashMap<>();
        // Whitespace-only edits of the op that changed a line's indent, by document (used in Groovy files only).
        private final Map<Document, List<Deletion>> reindents = new LinkedHashMap<>();

        void changed(final DocumentEvent event) {
            CharSequence old = event.getOldFragment();
            if (!hasCode(old) && !hasCode(event.getNewFragment())) {
                reindented(event);
                return;
            }
            if (!hasCode(old) || hasCode(event.getNewFragment())) {
                return;
            }
            Document document = event.getDocument();
            CharSequence text = document.getImmutableCharSequence();
            int end = event.getOffset() + event.getNewLength();
            int offset = end;
            while (offset < text.length() && Character.isWhitespace(text.charAt(offset))) {
                offset++;
            }
            if (offset >= text.length()) {
                return;
            }
            int before = event.getOffset() - 1;
            while (before >= 0 && Character.isWhitespace(text.charAt(before))) {
                before--;
            }
            // The whitespace that was right after the '{' (or before the '}') before this deletion, from the unchanged
            // text around it and the deleted text's own leading (trailing) whitespace.
            int lead = 0;
            while (lead < old.length() && Character.isWhitespace(old.charAt(lead))) {
                lead++;
            }
            int trail = old.length();
            while (trail > 0 && Character.isWhitespace(old.charAt(trail - 1))) {
                trail--;
            }
            boolean blankAfterLbrace = before >= 0 && text.charAt(before) == '{'
                    && lineBreaks(text.subSequence(before + 1, event.getOffset())) + lineBreaks(old.subSequence(0, lead)) >= 2;
            boolean blankBeforeRbrace = text.charAt(offset) == '}'
                    && lineBreaks(old.subSequence(trail, old.length())) + lineBreaks(text.subSequence(end, offset)) >= 2;
            deletions.computeIfAbsent(document, d -> new ArrayList<>())
                    .add(new Deletion(document.createRangeMarker(offset, offset + 1), blankAfterLbrace, blankBeforeRbrace,
                            columnIfFirstOnLine(document, offset)));
        }

        // A whitespace-only edit of a line's indent (Groovy's Change Signature reformats the whole argument list it
        // changed, GrChangeSignatureUsageProcessor, and the formatter shortens or lengthens the indent of an argument on
        // its own line): the token that starts that line and its column before the edit.
        private void reindented(final DocumentEvent event) {
            String old = event.getOldFragment().toString();
            String now = event.getNewFragment().toString();
            if (old.equals(now) || old.indexOf('\t') >= 0 || now.indexOf('\t') >= 0) {
                return;
            }
            Document document = event.getDocument();
            CharSequence text = document.getImmutableCharSequence();
            int after = event.getOffset() + event.getNewLength();
            int token = after;
            while (token < text.length() && text.charAt(token) == ' ') {
                token++;
            }
            if (token >= text.length() || Character.isWhitespace(text.charAt(token))) {
                return;
            }
            int lineStart = document.getLineStartOffset(document.getLineNumber(token));
            int column;
            if (old.indexOf('\n') >= 0) {
                if (now.indexOf('\n') < 0 || lineStart < event.getOffset()) {
                    return;
                }
                column = old.length() - old.lastIndexOf('\n') - 1 + (token - after);
            } else {
                if (now.indexOf('\n') >= 0 || event.getOffset() < lineStart) {
                    return;
                }
                for (int i = lineStart; i < token; i++) {
                    if (text.charAt(i) != ' ') {
                        return;
                    }
                }
                column = token - lineStart - now.length() + old.length();
            }
            reindents.computeIfAbsent(document, d -> new ArrayList<>())
                    .add(new Deletion(document.createRangeMarker(token, token + 1), true, true, column));
        }

        private static int columnIfFirstOnLine(final Document document, final int offset) {
            int start = document.getLineStartOffset(document.getLineNumber(offset));
            CharSequence text = document.getImmutableCharSequence();
            for (int i = start; i < offset; i++) {
                if (text.charAt(i) != ' ') {
                    return -1;
                }
            }
            return offset - start;
        }

        private static boolean hasCode(final CharSequence fragment) {
            for (int i = 0; i < fragment.length(); i++) {
                if (!Character.isWhitespace(fragment.charAt(i))) {
                    return true;
                }
            }
            return false;
        }
    }

    static void apply(final Project project, final Tracker tracker, final boolean blankLines, final boolean realign) {
        PsiDocumentManager documents = PsiDocumentManager.getInstance(project);
        java.util.Set<Document> changed = new java.util.LinkedHashSet<>(tracker.deletions.keySet());
        changed.addAll(tracker.reindents.keySet());
        for (Document document : changed) {
            documents.doPostponedOperationsAndUnblockDocument(document);
            documents.commitDocument(document);
            PsiFile file = documents.getPsiFile(document);
            // A Groovy file (groovy-layout=on): realign-after-delete only, also where Groovy's processor re-indented an
            // element.
            boolean groovy = file != null && OpModes.groovyLayout() && GroovyLayout.isGroovy(file);
            if (!(file instanceof PsiJavaFile || groovy) || !file.isValid()) {
                continue;
            }
            List<Deletion> entries = new ArrayList<>(tracker.deletions.getOrDefault(document, List.of()));
            if (groovy) {
                entries.addAll(tracker.reindents.getOrDefault(document, List.of()));
            }
            // One per token (a blank line that was there before any of the deletions in front of it stays), bottom up: a
            // reformat changes only the offsets after it.
            Map<Integer, Deletion> byToken = new java.util.TreeMap<>(Comparator.reverseOrder());
            for (Deletion deletion : entries) {
                if (deletion.next.isValid()) {
                    Deletion known = byToken.get(deletion.next.getStartOffset());
                    byToken.put(deletion.next.getStartOffset(), known == null ? deletion : new Deletion(deletion.next,
                            known.blankAfterLbraceBefore || deletion.blankAfterLbraceBefore,
                            known.blankBeforeRbraceBefore || deletion.blankBeforeRbraceBefore,
                            known.column >= 0 ? known.column : deletion.column));
                }
            }
            for (Deletion deletion : byToken.values()) {
                RangeMarker marker = deletion.next;
                if (!marker.isValid()) {
                    continue;
                }
                documents.commitDocument(document);
                if (realign && deletion.column >= 0) {
                    Object[] aligned = ReadAction.compute(() -> misalignedListElement(file, document, marker.getStartOffset(), deletion.column));
                    if (aligned != null) {
                        TextRange gap = (TextRange) aligned[0];
                        boolean call = (Boolean) aligned[1];
                        OpExecutor.log("realign-after-delete: reformatting the whitespace before line " + (document.getLineNumber(marker.getStartOffset()) + 1)
                                + " of " + file.getName() + " with " + (call ? "ALIGN_MULTILINE_PARAMETERS_IN_CALLS" : "ALIGN_MULTILINE_PARAMETERS"));
                        reformat(project, file, gap, settings -> {
                            CommonCodeStyleSettings java = settings.getCommonSettings(groovy ? file.getLanguage() : JavaLanguage.INSTANCE);
                            if (call) {
                                java.ALIGN_MULTILINE_PARAMETERS_IN_CALLS = true;
                            } else {
                                java.ALIGN_MULTILINE_PARAMETERS = true;
                            }
                        });
                        documents.commitDocument(document);
                    }
                }
                if (!blankLines || groovy || !marker.isValid()) {
                    continue;
                }
                TextRange whitespace = ReadAction.compute(() -> blankLineAtBlockEdge(file, marker.getStartOffset(),
                        deletion.blankAfterLbraceBefore, deletion.blankBeforeRbraceBefore));
                if (whitespace == null) {
                    continue;
                }
                OpExecutor.log("block-blank-lines: reformatting the blank line at line " + (document.getLineNumber(whitespace.getStartOffset()) + 2)
                        + " of " + file.getName() + " with keep-blank-lines 0");
                reformat(project, file, whitespace, settings -> {
                    CommonCodeStyleSettings java = settings.getCommonSettings(JavaLanguage.INSTANCE);
                    java.KEEP_BLANK_LINES_IN_CODE = 0;
                    java.KEEP_BLANK_LINES_BEFORE_RBRACE = 0;
                    java.KEEP_BLANK_LINES_IN_DECLARATIONS = 0;
                });
            }
        }
    }

    // The whitespace before the token at offset when it holds a blank line and directly follows the { or directly
    // precedes the } of a code block or class body, else null.
    private static TextRange blankLineAtBlockEdge(final PsiFile file, final int offset, final boolean keepAfterLbrace,
            final boolean keepBeforeRbrace) {
        PsiElement token = file.findElementAt(offset);
        if (token == null || token.getTextRange().getStartOffset() != offset) {
            return null;
        }
        // An empty element (the modifier list of a local declaration without modifiers) is a leaf of its own: past it
        // only with block-blank-lines=formatter-skip-empty.
        boolean skipEmpty = OpModes.blockBlankLinesSkipEmpty();
        PsiElement whitespace = PsiTreeUtil.prevLeaf(token, skipEmpty);
        if (!(whitespace instanceof PsiWhiteSpace) || lineBreaks(whitespace.getText()) < 2) {
            return null;
        }
        PsiElement before = PsiTreeUtil.prevLeaf(whitespace, skipEmpty);
        boolean afterLbrace = !keepAfterLbrace && isBrace(before, JavaTokenType.LBRACE) && !(token instanceof PsiComment)
                && !isBrace(token, JavaTokenType.RBRACE);
        boolean beforeRbrace = !keepBeforeRbrace && isBrace(token, JavaTokenType.RBRACE) && !isBrace(before, JavaTokenType.LBRACE);
        return afterLbrace || beforeRbrace ? whitespace.getTextRange() : null;
    }

    // When the token at offset starts a parameter or argument of a hand-aligned list that the op's deletion merged the
    // whitespace before (it stood at column, the first element's column, and every other element of the list that starts
    // a line does too) and it no longer stands there: the whitespace before it and whether it is a call's argument list.
    private static Object[] misalignedListElement(final PsiFile file, final Document document, final int offset, final int column) {
        PsiElement token = file.findElementAt(offset);
        if (token == null) {
            return null;
        }
        boolean groovy = GroovyLayout.isGroovy(file);
        PsiElement element = token;
        while (element.getParent() != null && (groovy ? !GroovyLayout.isList(element.getParent())
                : !(element.getParent() instanceof com.intellij.psi.PsiParameterList)
                && !(element.getParent() instanceof com.intellij.psi.PsiExpressionList))) {
            if (element.getParent().getTextRange().getStartOffset() != offset || element.getParent() instanceof PsiFile) {
                return null;
            }
            element = element.getParent();
        }
        PsiElement list = element.getParent();
        List<PsiElement> elements = new ArrayList<>();
        TextRange gapRange;
        if (groovy) {
            if (list == null || element.getTextRange().getStartOffset() != offset || !GroovyLayout.elements(list).contains(element)) {
                return null;
            }
            gapRange = GroovyLayout.whitespaceBefore(element);
            if (gapRange == null || document.getText(gapRange).indexOf('\n') < 0) {
                return null;
            }
            elements.addAll(GroovyLayout.elements(list));
        } else {
            if (list == null || element.getTextRange().getStartOffset() != offset
                    || !(element instanceof com.intellij.psi.PsiParameter || element instanceof com.intellij.psi.PsiExpression)) {
                return null;
            }
            PsiElement gap = PsiTreeUtil.prevLeaf(element);
            if (!(gap instanceof PsiWhiteSpace) || gap.getText().indexOf('\n') < 0) {
                return null;
            }
            gapRange = gap.getTextRange();
            for (PsiElement child = list.getFirstChild(); child != null; child = child.getNextSibling()) {
                if (child instanceof com.intellij.psi.PsiParameter || child instanceof com.intellij.psi.PsiExpression) {
                    elements.add(child);
                }
            }
        }
        if (elements.isEmpty() || elements.get(0) == element || columnOf(document, elements.get(0)) != column
                || columnOf(document, element) == column) {
            return null;
        }
        for (PsiElement other : elements) {
            if (other != element && other != elements.get(0) && startsLine(document, other) && columnOf(document, other) != column) {
                return null;
            }
        }
        return new Object[] {gapRange, groovy ? GroovyLayout.isCall(list) : list instanceof com.intellij.psi.PsiExpressionList};
    }

    private static int columnOf(final Document document, final PsiElement element) {
        int offset = element.getTextRange().getStartOffset();
        return offset - document.getLineStartOffset(document.getLineNumber(offset));
    }

    private static boolean startsLine(final Document document, final PsiElement element) {
        int offset = element.getTextRange().getStartOffset();
        CharSequence text = document.getImmutableCharSequence();
        for (int i = document.getLineStartOffset(document.getLineNumber(offset)); i < offset; i++) {
            if (!Character.isWhitespace(text.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static boolean isBrace(final PsiElement element, final com.intellij.psi.tree.IElementType type) {
        return element instanceof PsiJavaToken && ((PsiJavaToken) element).getTokenType() == type
                && (element.getParent() instanceof PsiCodeBlock || element.getParent() instanceof PsiClass);
    }

    private static int lineBreaks(final CharSequence text) {
        int count = 0;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                count++;
            }
        }
        return count;
    }

    static void reformat(final Project project, final PsiFile file, final TextRange range, final Consumer<com.intellij.psi.codeStyle.CodeStyleSettings> adjust) {
        CodeStyle.runWithLocalSettings(project, CodeStyle.getSettings(file), (Consumer<com.intellij.psi.codeStyle.CodeStyleSettings>) settings -> {
            adjust.accept(settings);
            WriteCommandAction.runWriteCommandAction(project, "Reformat merged whitespace", null,
                    () -> CodeStyleManager.getInstance(project).reformatText(file, range.getStartOffset(), range.getEndOffset()), file);
        });
        PsiDocumentManager.getInstance(project).commitAllDocuments();
    }
}
