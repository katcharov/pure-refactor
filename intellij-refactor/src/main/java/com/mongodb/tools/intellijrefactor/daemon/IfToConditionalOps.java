package com.mongodb.tools.intellijrefactor.daemon;

import com.intellij.codeInspection.InspectionManager;
import com.intellij.codeInspection.ProblemDescriptor;
import com.intellij.codeInspection.ProblemsHolder;
import com.intellij.codeInspection.QuickFix;
import com.intellij.modcommand.ActionContext;
import com.intellij.modcommand.ModCommand;
import com.intellij.modcommand.ModCommandExecutor;
import com.intellij.modcommand.ModCommandQuickFix;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.TextRange;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiElementVisitor;
import com.intellij.psi.PsiFile;
import com.intellij.psi.JavaTokenType;
import com.intellij.psi.PsiConditionalExpression;
import com.intellij.psi.PsiIfStatement;
import com.intellij.psi.PsiJavaToken;
import com.intellij.psi.PsiKeyword;
import com.intellij.psi.util.PsiTreeUtil;
import com.siyeh.InspectionGadgetsBundle;
import com.siyeh.ig.controlflow.ConditionalExpressionInspection;
import com.siyeh.ig.style.ControlFlowStatementWithoutBracesInspection;
import com.siyeh.ig.style.SimplifiableIfStatementInspection;

import java.util.ArrayList;
import java.util.List;

/**
 * if_to_conditional: IntelliJ's "Replace 'if else' with '?:'" on the if statement whose keyword the range spans: the
 * fix of its "'if' statement can be replaced with conditional or boolean expression" inspection
 * (SimplifiableIfStatementInspection, default settings), as the editor offers it on the if keyword.
 */
public final class IfToConditionalOps {

    private IfToConditionalOps() {
    }

    public static void ifToConditional(final Project project, final PsiFile file, final TextRange range) {
        PsiElement leaf = file.findElementAt(range.getStartOffset());
        if (!(leaf instanceof PsiKeyword) || !leaf.getTextRange().equals(range) || !(leaf.getParent() instanceof PsiIfStatement)
                || leaf.getParent().getFirstChild() != leaf) {
            throw new DaemonException("RANGE_NOT_RESOLVED", "range " + range + " is not the keyword of an if statement");
        }
        PsiIfStatement ifStatement = (PsiIfStatement) leaf.getParent();
        ProblemsHolder holder = new ProblemsHolder(InspectionManager.getInstance(project), file, true);
        PsiElementVisitor visitor = new SimplifiableIfStatementInspection().buildVisitor(holder, true);
        ReadAction.run(() -> ifStatement.accept(visitor));
        ProblemDescriptor chosen = null;
        for (ProblemDescriptor descriptor : holder.getResults()) {
            if (descriptor.getPsiElement() == leaf) {
                chosen = descriptor;
            }
        }
        if (chosen == null) {
            throw new DaemonException("REFACTORING_FAILED", "IntelliJ offers no \""
                    + InspectionGadgetsBundle.message("inspection.simplifiable.if.statement.fix.family.name") + "\" for this if statement");
        }
        QuickFix<?>[] fixes = chosen.getFixes();
        if (fixes == null || fixes.length != 1 || !(fixes[0] instanceof ModCommandQuickFix)) {
            throw new DaemonException("REFACTORING_FAILED", "unexpected quick fixes for this if statement");
        }
        ModCommandQuickFix fix = (ModCommandQuickFix) fixes[0];
        String expected = InspectionGadgetsBundle.message("inspection.simplifiable.if.statement.fix.name", "?:");
        if (!fix.getName().equals(expected)) {
            throw new DaemonException("REFACTORING_FAILED", "IntelliJ's fix here is '" + fix.getName() + "', not '" + expected + "'");
        }
        apply(project, chosen, fix);
    }

    /**
     * conditional_to_if: IntelliJ's "Replace with 'if' statement" on the conditional expression whose ? the range
     * spans, the fix of its "Conditional expression" inspection (ConditionalExpressionInspection, default settings),
     * run as the editor runs it. return c ? a : b; becomes if (c) return a; else return b;; an assignment or a
     * declaration's initializer likewise; elsewhere IntelliJ first makes room for the statement (CodeBlockSurrounder).
     */
    public static void conditionalToIf(final Project project, final PsiFile file, final TextRange range) {
        PsiElement leaf = file.findElementAt(range.getStartOffset());
        if (!(leaf instanceof PsiJavaToken) || ((PsiJavaToken) leaf).getTokenType() != JavaTokenType.QUEST
                || !leaf.getTextRange().equals(range) || !(leaf.getParent() instanceof PsiConditionalExpression)) {
            throw new DaemonException("RANGE_NOT_RESOLVED", "range " + range + " is not the '?' of a conditional expression");
        }
        PsiConditionalExpression conditional = (PsiConditionalExpression) leaf.getParent();
        ProblemsHolder holder = new ProblemsHolder(InspectionManager.getInstance(project), file, true);
        PsiElementVisitor visitor = new ConditionalExpressionInspection().buildVisitor(holder, true);
        ReadAction.run(() -> conditional.accept(visitor));
        ProblemDescriptor chosen = null;
        for (ProblemDescriptor descriptor : holder.getResults()) {
            if (descriptor.getPsiElement() == conditional) {
                chosen = descriptor;
            }
        }
        String fixName = InspectionGadgetsBundle.message("conditional.expression.quickfix");
        QuickFix<?>[] fixes = chosen == null ? null : chosen.getFixes();
        if (fixes == null || fixes.length != 1 || !(fixes[0] instanceof ModCommandQuickFix)) {
            throw new DaemonException("REFACTORING_FAILED", "IntelliJ offers no \"" + fixName + "\" for this conditional expression "
                    + "(no statement can go here, e.g. an argument of this(...) or a field initializer)");
        }
        com.intellij.openapi.editor.Document document = PsiDocumentManager.getInstance(project).getDocument(file);
        List<com.intellij.openapi.editor.RangeMarker> edits = new ArrayList<>();
        // The if statements there before the op: a created one is any other (the fix's text diff can share a first
        // letter with the statement it replaced, `insertOne...` / `if (...`, so the edit need not start at the new
        // `if`).
        List<com.intellij.openapi.editor.RangeMarker> before = ReadAction.compute(() -> {
            List<com.intellij.openapi.editor.RangeMarker> markers = new ArrayList<>();
            for (PsiIfStatement statement : PsiTreeUtil.findChildrenOfType(file, PsiIfStatement.class)) {
                int offset = statement.getTextRange().getStartOffset();
                markers.add(document.createRangeMarker(offset, offset + 2));
            }
            return markers;
        });
        com.intellij.openapi.Disposable scope = com.intellij.openapi.util.Disposer.newDisposable();
        try {
            document.addDocumentListener(new com.intellij.openapi.editor.event.DocumentListener() {
                @Override
                public void documentChanged(final com.intellij.openapi.editor.event.DocumentEvent event) {
                    edits.add(event.getDocument().createRangeMarker(event.getOffset(), event.getOffset() + event.getNewLength()));
                }
            }, scope);
            apply(project, chosen, (ModCommandQuickFix) fixes[0]);
        } finally {
            com.intellij.openapi.util.Disposer.dispose(scope);
        }
        if (OpModes.conditionalToIfBraces()) {
            int start = Integer.MAX_VALUE;
            int end = -1;
            for (com.intellij.openapi.editor.RangeMarker edit : edits) {
                if (edit.isValid()) {
                    start = Math.min(start, edit.getStartOffset());
                    end = Math.max(end, edit.getEndOffset());
                }
            }
            if (end >= 0) {
                java.util.Set<Integer> preexisting = new java.util.HashSet<>();
                for (com.intellij.openapi.editor.RangeMarker marker : before) {
                    if (marker.isValid()) {
                        preexisting.add(marker.getStartOffset());
                    }
                }
                int lineStart = document.getLineStartOffset(document.getLineNumber(start));
                addBraces(project, file, document, lineStart, end, preexisting);
            }
        }
    }

    // conditional-to-if=braces: IntelliJ's "Control flow statement without braces" inspection
    // (ControlFlowStatementWithoutBracesInspection) and its fix ("Add braces to 'if'/'else' statement",
    // BlockUtils.expandSingleStatementToBlockStatement) on each branch of the if statements the op created (those that
    // start in the lines it changed and were not there before), one fix at a time, as the editor applies them.
    private static void addBraces(final Project project, final PsiFile file, final com.intellij.openapi.editor.Document document,
            final int start, final int end, final java.util.Set<Integer> preexisting) {
        List<com.intellij.openapi.editor.RangeMarker> created = ReadAction.compute(() -> {
            List<com.intellij.openapi.editor.RangeMarker> markers = new ArrayList<>();
            for (PsiIfStatement statement : PsiTreeUtil.findChildrenOfType(file, PsiIfStatement.class)) {
                int offset = statement.getTextRange().getStartOffset();
                if (offset >= start && offset < end && !preexisting.contains(offset)) {
                    markers.add(document.createRangeMarker(offset, offset + 2));
                }
            }
            return markers;
        });
        for (com.intellij.openapi.editor.RangeMarker marker : created) {
            // then and else: at most two fixes per if statement
            for (int round = 0; round < 2 && marker.isValid(); round++) {
                ProblemDescriptor descriptor = ReadAction.compute(() -> {
                    PsiElement keyword = file.findElementAt(marker.getStartOffset());
                    PsiIfStatement statement = keyword == null ? null : PsiTreeUtil.getParentOfType(keyword, PsiIfStatement.class, false);
                    if (statement == null || statement.getTextRange().getStartOffset() != marker.getStartOffset()) {
                        return null;
                    }
                    ProblemsHolder holder = new ProblemsHolder(InspectionManager.getInstance(project), file, true);
                    statement.accept(new ControlFlowStatementWithoutBracesInspection().buildVisitor(holder, true));
                    for (ProblemDescriptor result : holder.getResults()) {
                        if (PsiTreeUtil.getParentOfType(result.getPsiElement(), PsiIfStatement.class, false) == statement) {
                            return result;
                        }
                    }
                    return null;
                });
                QuickFix<?>[] fixes = descriptor == null ? null : descriptor.getFixes();
                if (fixes == null || fixes.length != 1 || !(fixes[0] instanceof ModCommandQuickFix)) {
                    break;
                }
                OpExecutor.log("conditional-to-if=braces: '" + fixes[0].getName() + "' at line "
                        + (document.getLineNumber(marker.getStartOffset()) + 1) + " of " + file.getName());
                apply(project, descriptor, (ModCommandQuickFix) fixes[0]);
            }
        }
    }

    static void apply(final Project project, final ProblemDescriptor descriptor, final ModCommandQuickFix fix) {
        ModCommand command = ReadAction.compute(() -> fix.perform(project, descriptor));
        ModCommandExecutor.BatchExecutionResult[] result = new ModCommandExecutor.BatchExecutionResult[1];
        CommandProcessor.getInstance().executeCommand(project,
                () -> result[0] = ModCommandExecutor.getInstance().executeInBatch(ActionContext.from(descriptor), command),
                fix.getName(), null);
        if (result[0] != ModCommandExecutor.Result.SUCCESS) {
            throw new DaemonException("REFACTORING_FAILED", "'" + fix.getName() + "' did not apply: " + result[0].getMessage());
        }
        PsiDocumentManager.getInstance(project).commitAllDocuments();
    }
}
