package com.mongodb.tools.intellijrefactor.daemon;

import com.intellij.application.options.CodeStyle;
import com.intellij.formatting.FormatterEx;
import com.intellij.formatting.FormattingContext;
import com.intellij.formatting.FormattingModel;
import com.intellij.formatting.FormattingModelBuilder;
import com.intellij.lang.LanguageFormatting;
import com.intellij.lang.java.JavaLanguage;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.actionSystem.IdeActions;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.editor.RangeMarker;
import com.intellij.openapi.editor.actionSystem.EditorActionHandler;
import com.intellij.openapi.editor.actionSystem.EditorActionManager;
import com.intellij.openapi.editor.event.DocumentEvent;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.TextRange;
import com.intellij.psi.JavaTokenType;
import com.intellij.psi.PsiComment;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiExpressionList;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiJavaFile;
import com.intellij.psi.PsiJavaToken;
import com.intellij.psi.PsiParameterList;
import com.intellij.psi.PsiWhiteSpace;
import com.intellij.psi.codeStyle.CodeStyleSettings;
import com.intellij.psi.util.PsiTreeUtil;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// rparen-after-delete=join-lines: a ) that an op left alone on a line by deleting the last argument of a call or the
// last parameter of a declaration is joined to the line before it by IntelliJ's own Join Lines action (EditorJoinLines,
// JoinLinesHandler), as a developer would press Ctrl+Shift+J on that line.
final class RparenJoin {

    private RparenJoin() {
    }

    // What the op's edits removed in front of a ), and the lone ) each document had before the op.
    static final class Tracker {
        private final Map<Document, List<RangeMarker>> preexisting = new IdentityHashMap<>();
        private final Map<Document, List<RangeMarker>> candidates = new LinkedHashMap<>();

        // Before each change: the first time a document changes, its lone ) are remembered.
        void beforeChange(final Document document) {
            if (!preexisting.containsKey(document)) {
                preexisting.put(document, loneRparens(document));
            }
        }

        // After each change: an edit that removed code and left a ) next marks that ).
        void changed(final DocumentEvent event) {
            if (!hasCode(event.getOldFragment()) || hasCode(event.getNewFragment())) {
                return;
            }
            Document document = event.getDocument();
            CharSequence text = document.getImmutableCharSequence();
            int next = event.getOffset() + event.getNewLength();
            while (next < text.length() && Character.isWhitespace(text.charAt(next))) {
                next++;
            }
            if (next < text.length() && text.charAt(next) == ')') {
                candidates.computeIfAbsent(document, d -> new ArrayList<>()).add(document.createRangeMarker(next, next + 1));
            }
        }

        private static List<RangeMarker> loneRparens(final Document document) {
            List<RangeMarker> lone = new ArrayList<>();
            CharSequence text = document.getImmutableCharSequence();
            for (int line = 0; line < document.getLineCount(); line++) {
                int offset = document.getLineStartOffset(line);
                int end = document.getLineEndOffset(line);
                while (offset < end && (text.charAt(offset) == ' ' || text.charAt(offset) == '\t')) {
                    offset++;
                }
                if (offset < end && text.charAt(offset) == ')') {
                    lone.add(document.createRangeMarker(offset, offset + 1));
                }
            }
            return lone;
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

    static void apply(final Project project, final Tracker tracker) {
        PsiDocumentManager documents = PsiDocumentManager.getInstance(project);
        for (Map.Entry<Document, List<RangeMarker>> entry : tracker.candidates.entrySet()) {
            Document document = entry.getKey();
            documents.commitDocument(document);
            PsiFile file = documents.getPsiFile(document);
            if (!(file instanceof PsiJavaFile || OpModes.groovyLayout() && GroovyLayout.isGroovy(file)) || !file.isValid()) {
                continue;
            }
            List<RangeMarker> preexisting = tracker.preexisting.getOrDefault(document, List.of());
            List<RangeMarker> markers = new ArrayList<>(entry.getValue());
            // Bottom up: a join changes only the offsets after it.
            markers.sort(Comparator.comparingInt(RangeMarker::getStartOffset).reversed());
            Editor editor = null;
            try {
                int previous = -1;
                for (RangeMarker marker : markers) {
                    if (!marker.isValid() || marker.getStartOffset() == previous) {
                        continue;
                    }
                    previous = marker.getStartOffset();
                    documents.commitDocument(document);
                    int lineBreak = ReadAction.compute(() -> joinableLineBreak(file, document, marker.getStartOffset(), preexisting));
                    if (lineBreak < 0) {
                        continue;
                    }
                    if (editor == null) {
                        editor = EditorFactory.getInstance().createEditor(document, project);
                    }
                    join(project, editor, lineBreak);
                }
            } finally {
                if (editor != null) {
                    EditorFactory.getInstance().releaseEditor(editor);
                }
            }
        }
    }

    // The offset of the whitespace before the ) at offset when that ) is to be joined (see the class comment), else -1.
    private static int joinableLineBreak(final PsiFile file, final Document document, final int offset,
            final List<RangeMarker> preexisting) {
        PsiElement leaf = file.findElementAt(offset);
        boolean groovy = GroovyLayout.isGroovy(file);
        if (groovy) {
            if (leaf == null || leaf.getTextRange().getStartOffset() != offset || !GroovyLayout.isListRparen(leaf)) {
                return -1;
            }
        } else if (!(leaf instanceof PsiJavaToken) || ((PsiJavaToken) leaf).getTokenType() != JavaTokenType.RPARENTH
                || leaf.getTextRange().getStartOffset() != offset) {
            return -1;
        } else if (!(leaf.getParent() instanceof PsiExpressionList) && !(leaf.getParent() instanceof PsiParameterList)) {
            return -1;
        }
        for (RangeMarker lone : preexisting) {
            if (lone.isValid() && lone.getStartOffset() == offset) {
                OpExecutor.log("rparen-after-delete: the ')' at line " + (document.getLineNumber(offset) + 1)
                        + " of " + file.getName() + " was on its own line before the op; left as it is");
                return -1;
            }
        }
        TextRange whitespace;
        if (groovy) {
            whitespace = GroovyLayout.whitespaceBefore(leaf);
        } else {
            PsiElement javaWhitespace = PsiTreeUtil.prevLeaf(leaf);
            whitespace = javaWhitespace instanceof PsiWhiteSpace ? javaWhitespace.getTextRange() : null;
        }
        if (whitespace == null) {
            return -1;
        }
        String gap = document.getText(whitespace);
        if (gap.indexOf('\n') < 0 || gap.indexOf('\n') != gap.lastIndexOf('\n')) {
            return -1;
        }
        PsiElement before = PsiTreeUtil.prevLeaf(file.findElementAt(whitespace.getStartOffset()));
        if (before == null || before instanceof PsiComment) {
            if (before != null) {
                OpExecutor.log("rparen-after-delete: a comment precedes the ')' at line " + (document.getLineNumber(offset) + 1)
                        + " of " + file.getName() + "; left as it is");
            }
            return -1;
        }
        int start = whitespace.getStartOffset();
        CodeStyleSettings settings = CodeStyle.getSettings(file);
        int margin = settings.getRightMargin(groovy ? file.getLanguage() : JavaLanguage.INSTANCE);
        int tabSize = settings.getIndentOptionsByFile(file).TAB_SIZE;
        CharSequence text = document.getImmutableCharSequence();
        int width = columns(text, document.getLineStartOffset(document.getLineNumber(start)), start, tabSize)
                + Math.max(0, spacingBefore(file, settings, offset))
                + columns(text, offset, trimmedLineEnd(document, offset), tabSize);
        if (width > margin) {
            OpExecutor.log("rparen-after-delete: joining the ')' at line " + (document.getLineNumber(offset) + 1) + " of "
                    + file.getName() + " would make a line of " + width + " columns (right margin " + margin + "); left as it is");
            return -1;
        }
        return start;
    }

    // The spaces Join Lines puts before the block at offset: the formatter's minimum, as JoinLinesHandler asks it.
    private static int spacingBefore(final PsiFile file, final CodeStyleSettings settings, final int offset) {
        FormattingModelBuilder builder = LanguageFormatting.INSTANCE.forContext(file);
        if (builder == null) {
            return 1;
        }
        FormattingModel model = builder.createModel(FormattingContext.create(file, settings));
        int spaces = FormatterEx.getInstance().getSpacingForBlockAtOffset(model, offset);
        return spaces < 0 ? 1 : spaces;
    }

    private static int trimmedLineEnd(final Document document, final int offset) {
        CharSequence text = document.getImmutableCharSequence();
        int end = document.getLineEndOffset(document.getLineNumber(offset));
        while (end > offset && Character.isWhitespace(text.charAt(end - 1))) {
            end--;
        }
        return end;
    }

    private static int columns(final CharSequence text, final int from, final int to, final int tabSize) {
        int column = 0;
        for (int i = from; i < to; i++) {
            column = text.charAt(i) == '\t' ? (column / tabSize + 1) * tabSize : column + 1;
        }
        return column;
    }

    private static void join(final Project project, final Editor editor, final int lineBreak) {
        Document document = editor.getDocument();
        int line = document.getLineNumber(lineBreak);
        EditorActionHandler handler = EditorActionManager.getInstance().getActionHandler(IdeActions.ACTION_EDITOR_JOIN_LINES);
        OpExecutor.log("rparen-after-delete: Join Lines (" + handler.getClass().getSimpleName() + ") on line " + (line + 1)
                + " of " + PsiDocumentManager.getInstance(project).getPsiFile(document).getName());
        editor.getCaretModel().getPrimaryCaret().removeSelection();
        editor.getCaretModel().getPrimaryCaret().moveToOffset(lineBreak);
        DataContext context = SimpleDataContext.builder()
                .add(CommonDataKeys.PROJECT, project)
                .add(CommonDataKeys.EDITOR, editor)
                .build();
        CommandProcessor.getInstance().executeCommand(project,
                () -> handler.execute(editor, editor.getCaretModel().getPrimaryCaret(), context), "Join Lines", null);
        PsiDocumentManager.getInstance(project).commitDocument(document);
    }
}
