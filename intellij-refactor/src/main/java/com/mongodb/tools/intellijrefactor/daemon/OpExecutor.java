package com.mongodb.tools.intellijrefactor.daemon;

import com.intellij.application.options.CodeStyle;
import com.intellij.codeInsight.CodeInsightUtil;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.TextRange;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiExpression;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiIdentifier;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiNameIdentifierOwner;
import com.intellij.psi.PsiStatement;
import com.intellij.psi.PsiWhiteSpace;
import com.intellij.psi.codeStyle.CodeStyleSettings;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.refactoring.RefactoringFactory;
import com.intellij.refactoring.RenameRefactoring;
import com.intellij.refactoring.extractMethod.ExtractMethodHandler;
import com.intellij.refactoring.extractMethod.ExtractMethodProcessor;
import com.intellij.refactoring.extractMethod.PrepareFailedException;
import com.intellij.refactoring.listeners.RefactoringEventData;
import com.intellij.refactoring.listeners.RefactoringEventListener;
import com.intellij.refactoring.ConflictsDialogBase;
import com.intellij.refactoring.JavaRefactoringSettings;
import com.intellij.util.containers.MultiMap;
import com.intellij.util.messages.MessageBusConnection;
import com.mongodb.tools.intellijrefactor.GenerationSettings;
import com.mongodb.tools.intellijrefactor.DaemonLog;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * Performs one op on the EDT through IntelliJ's own refactoring machinery. The target is located purely from the op's
 * range, never from its anchor.
 */
public final class OpExecutor {

    private OpExecutor() {
    }

    public static void rename(final Project project, final PsiFile file, final TextRange range, final String newName) {
        PsiNameIdentifierOwner target = nameIdentifierOwnerAt(file, range);
        if (target instanceof PsiMethod && !((PsiMethod) target).isConstructor()) {
            ApiGuard.refuseHierarchy(project, (PsiMethod) target);
        } else if (!(target instanceof com.intellij.psi.PsiParameter)) {
            ApiGuard.refuse(project, target);
        }
        ForeignUsages.refuseUnresolvedMentions(project, "'" + target.getName() + "'", List.of(target));
        RenameRefactoring refactoring = RefactoringFactory.getInstance(project).createRename(target, newName);
        // createRename defaults both to true; the op never claims to touch comments, strings or non-Java files.
        refactoring.setSearchInComments(false);
        refactoring.setSearchInNonJavaFiles(false);
        refactoring.setPreviewUsages(false);
        refactoring.setInteractive(null);
        // RenameProcessor publishes its conflicts itself (it does not go through showConflicts).
        runCapturingConflicts(project, "rename to '" + newName + "'", refactoring::run);
    }

    /** Extract Method with the new method named directly (no placeholder rename). */
    public static void extractMethod(final Project project, final PsiFile file, final TextRange range, final String name,
            final GenerationSettings generation) {
        PsiElement[] elements = elementsForExtractMethod(file, range);
        Document document = documentOf(project, file);
        Editor editor = EditorFactory.getInstance().createEditor(document, project);
        try {
            generation.pinNullability(project);
            CodeStyle.runWithLocalSettings(project, settingsFor(file, generation), () -> {
                ExtractMethodProcessor processor = new ExtractMethodProcessor(project, editor, elements, null,
                        ExtractMethodHandler.getRefactoringName(), name, "refactoring.extractMethod");
                processor.setShowErrorDialogs(false);
                try {
                    if (!processor.prepare()) {
                        throw new DaemonException("REFACTORING_FAILED", "Extract Method refused the selection " + range);
                    }
                } catch (PrepareFailedException e) {
                    throw new DaemonException("REFACTORING_FAILED", "Extract Method refused the selection: " + e.getMessage());
                }
                processor.prepareVariablesAndName();
                processor.prepareNullability();
                ExtractMethodHandler.extractMethod(project, processor);
                PsiMethod extracted = processor.getExtractedMethod();
                if (extracted == null) {
                    throw new DaemonException("REFACTORING_FAILED", "Extract Method produced no method");
                }
            });
        } finally {
            EditorFactory.getInstance().releaseEditor(editor);
        }
    }

    // The elements an extract_method range names: exactly one expression when the range spans one exactly, else the
    // statements in it (the platform's own findStatementsInRange); when that finds nothing because the range ends inside
    // a nested statement (e.g. at the closing brace of a loop's body), both ends are widened to the outermost statement
    // the range still covers in full.
    static PsiElement[] elementsForExtractMethod(final PsiFile file, final TextRange range) {
        PsiExpression expression = CodeInsightUtil.findExpressionInRange(file, range.getStartOffset(), range.getEndOffset());
        if (expression != null && expression.getTextRange().equals(range)) {
            return new PsiElement[] {expression};
        }
        PsiElement[] statements = CodeInsightUtil.findStatementsInRange(file, range.getStartOffset(), range.getEndOffset());
        if (statements.length > 0) {
            return statements;
        }
        PsiStatement first = expandToStatementCoveredBy(statementAt(file, range.getStartOffset(), true), range);
        PsiStatement last = expandToStatementCoveredBy(statementAt(file, range.getEndOffset() - 1, false), range);
        if (first != null && last != null) {
            statements = CodeInsightUtil.findStatementsInRange(file, first.getTextRange().getStartOffset(),
                    last.getTextRange().getEndOffset());
            if (statements.length > 0) {
                return statements;
            }
        }
        throw new DaemonException("RANGE_NOT_RESOLVED", "range " + range + " is neither one expression nor a run of whole statements");
    }

    private static PsiStatement statementAt(final PsiFile file, final int offset, final boolean forward) {
        PsiElement leaf = file.findElementAt(offset);
        if (leaf instanceof PsiWhiteSpace) {
            leaf = forward ? PsiTreeUtil.nextLeaf(leaf) : PsiTreeUtil.prevLeaf(leaf);
        }
        return PsiTreeUtil.getParentOfType(leaf, PsiStatement.class, false);
    }

    private static PsiStatement expandToStatementCoveredBy(final PsiStatement statement, final TextRange range) {
        PsiStatement current = statement;
        while (current != null) {
            PsiStatement parent = PsiTreeUtil.getParentOfType(current, PsiStatement.class, true);
            if (parent == null || !range.contains(parent.getTextRange())) {
                return current;
            }
            current = parent;
        }
        return null;
    }

    /** Introduce Variable for exactly the one expression the range spans; see HeadlessIntroduceVariableHandler. */
    public static void extractVariable(final Project project, final PsiFile file, final TextRange range, final String name,
            final GenerationSettings generation) {
        PsiExpression expression = expressionInRange(file, range);
        Document document = documentOf(project, file);
        Editor editor = EditorFactory.getInstance().createEditor(document, project);
        try {
            // The in-place introducer is the one branch that starts an editor template instead of refactoring.
            editor.getSettings().setVariableInplaceRenameEnabled(false);
            pinIntroduceVariableToTheCodeStyle();
            HeadlessIntroduceVariableHandler handler = new HeadlessIntroduceVariableHandler(name);
            CodeStyle.runWithLocalSettings(project, settingsFor(file, generation), () -> {
                boolean succeeded = handler.invokeImpl(project, expression, null, null, editor);
                if (!succeeded || handler.failure() != null) {
                    throw new DaemonException("REFACTORING_FAILED", "Introduce Variable refused: "
                            + (handler.failure() == null ? "(no message)" : handler.failure()));
                }
            });
        } finally {
            EditorFactory.getInstance().releaseEditor(editor);
        }
    }

    // The expression the range spans exactly.
    static PsiExpression expressionInRange(final PsiFile file, final TextRange range) {
        PsiExpression expression = CodeInsightUtil.findExpressionInRange(file, range.getStartOffset(), range.getEndOffset());
        if (expression == null || !expression.getTextRange().equals(range)) {
            throw new DaemonException("RANGE_NOT_RESOLVED", "range " + range + " does not span exactly one expression"
                    + (expression == null ? "" : " (nearest: " + expression.getTextRange() + ")"));
        }
        return expression;
    }

    // INTRODUCE_LOCAL_CREATE_FINALS/INTRODUCE_LOCAL_CREATE_VAR_TYPE are persisted IDE choices that outrank the code
    // style; unset, final follows ij_java_generate_final_locals and var is never used.
    static void pinIntroduceVariableToTheCodeStyle() {
        JavaRefactoringSettings settings = JavaRefactoringSettings.getInstance();
        settings.INTRODUCE_LOCAL_CREATE_FINALS = null;
        settings.INTRODUCE_LOCAL_CREATE_VAR_TYPE = null;
    }

    // The file's own code style (so its .editorconfig applies) with the configured overrides.
    static CodeStyleSettings settingsFor(final PsiFile file, final GenerationSettings generation) {
        return generation.withOverrides(CodeStyle.getSettings(file));
    }

    static Document documentOf(final Project project, final PsiFile file) {
        Document document = PsiDocumentManager.getInstance(project).getDocument(file);
        if (document == null) {
            throw new DaemonException("FILE_NOT_FOUND", "no document for " + file.getVirtualFile());
        }
        return document;
    }

    static PsiNameIdentifierOwner nameIdentifierOwnerAt(final PsiFile file, final TextRange range) {
        PsiElement leaf = file.findElementAt(range.getStartOffset());
        if (!(leaf instanceof PsiIdentifier) || !leaf.getTextRange().equals(range)) {
            throw new DaemonException("RANGE_NOT_RESOLVED", "range " + range + " is not exactly one identifier"
                    + (leaf == null ? "" : " (found '" + leaf.getText() + "' at " + leaf.getTextRange() + ")"));
        }
        PsiElement parent = leaf.getParent();
        if (parent instanceof PsiNameIdentifierOwner && ((PsiNameIdentifierOwner) parent).getNameIdentifier() == leaf) {
            return (PsiNameIdentifierOwner) parent;
        }
        throw new DaemonException("RANGE_NOT_RESOLVED", "identifier '" + leaf.getText() + "' at " + range
                + " is not the name of a declaration");
    }

    // The answer to a processor's conflicts dialog: any conflict is REFACTORING_CONFLICT with IntelliJ's own wording.
    static ConflictsDialogBase refuseConflicts(final String what, final MultiMap<PsiElement, String> conflicts) {
        throw new DaemonException("REFACTORING_CONFLICT", what + " found conflicts and refused to proceed: "
                + String.join("; ", conflicts.values()));
    }

    // The conflicts of an inline processor without "Cannot inline reference from <language>"
    // (GenericInlineHandler.collectConflicts, reported for a usage in a language with no inliner) of the usages the op
    // does not inline: with the declaration kept (allLanguages) every non-Java usage, which stays a valid call of the
    // kept method; otherwise, under groovy-unverified=info, a Groovy usage (ForeignUsages records it as info).
    static MultiMap<PsiElement, String> withoutUnInlinableUsages(final MultiMap<PsiElement, String> conflicts, final boolean allLanguages) {
        MultiMap<PsiElement, String> kept = new MultiMap<>();
        for (java.util.Map.Entry<PsiElement, Collection<String>> entry : conflicts.entrySet()) {
            PsiElement element = entry.getKey();
            com.intellij.lang.Language language = element.getLanguage();
            String other = com.intellij.refactoring.RefactoringBundle.message("dialog.message.cannot.inline.reference.from.0",
                    language.getDisplayName());
            boolean skipped = language != com.intellij.lang.java.JavaLanguage.INSTANCE
                    && (allLanguages || OpModes.groovyInfo() && "Groovy".equals(language.getID()))
                    && entry.getValue().stream().allMatch(other::equals);
            if (skipped) {
                log("inline: leaving the " + language.getDisplayName() + " usage " + element.getText() + " (not inlined)");
                continue;
            }
            kept.putValues(element, entry.getValue());
        }
        return kept;
    }

    static final Runnable NO_DIALOG_TO_CLOSE = () -> {
    };

    // Runs a refactoring (outside any write action of ours) and turns conflicts the processor publishes on
    // REFACTORING_EVENT_TOPIC into REFACTORING_CONFLICT with IntelliJ's own wording - the headless alternative is a
    // modal conflicts dialog that cannot be shown.
    static void runCapturingConflicts(final Project project, final String what, final Runnable refactoring) {
        List<String> conflicts = new ArrayList<>();
        Disposable scope = Disposer.newDisposable();
        try {
            MessageBusConnection connection = project.getMessageBus().connect(scope);
            connection.subscribe(RefactoringEventListener.REFACTORING_EVENT_TOPIC, new RefactoringEventListener() {
                @Override
                public void refactoringDone(final String refactoringId, final RefactoringEventData afterData) {
                }

                @Override
                public void conflictsDetected(final String refactoringId, final RefactoringEventData conflictsData) {
                    Collection<? extends String> found = conflictsData.getUserData(RefactoringEventData.CONFLICTS_KEY);
                    conflicts.add(found == null ? refactoringId : String.join("; ", found));
                }
            });
            try {
                refactoring.run();
            } catch (RuntimeException e) {
                if (!conflicts.isEmpty()) {
                    throw new DaemonException("REFACTORING_CONFLICT", what + " found conflicts and refused to proceed: "
                            + String.join("; ", conflicts));
                }
                throw e;
            }
            if (!conflicts.isEmpty()) {
                throw new DaemonException("REFACTORING_CONFLICT", what + " found conflicts and refused to proceed: "
                        + String.join("; ", conflicts));
            }
        } finally {
            Disposer.dispose(scope);
        }
    }

    // For the lifetime of scope, masks IntelliJ's OptimizeImportsRefactoringHelper: after a refactoring it deletes every
    // redundant import of the files it collected from the usages.
    static void withoutImportOptimizer(final Disposable scope) {
        if (ImportCleanup.opMadeUnusedOnly()) {
            maskImportOptimizer(scope);
        }
    }

    @SuppressWarnings("unchecked")
    static void maskImportOptimizer(final Disposable scope) {
        com.intellij.openapi.extensions.impl.ExtensionPointImpl<com.intellij.refactoring.RefactoringHelper<?>> point =
                (com.intellij.openapi.extensions.impl.ExtensionPointImpl<com.intellij.refactoring.RefactoringHelper<?>>)
                        com.intellij.refactoring.RefactoringHelper.EP_NAME.getPoint();
        List<com.intellij.refactoring.RefactoringHelper<?>> keep = new ArrayList<>();
        for (com.intellij.refactoring.RefactoringHelper<?> helper : point.getExtensionList()) {
            if (!(helper instanceof com.intellij.refactoring.OptimizeImportsRefactoringHelper)) {
                keep.add(helper);
            }
        }
        point.maskAll(keep, scope, false);
    }

    static void log(final String message) {
        DaemonLog.log(message);
    }
}
