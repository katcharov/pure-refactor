package com.mongodb.tools.intellijrefactor.daemon;

import com.intellij.codeInspection.InspectionManager;
import com.intellij.codeInspection.LocalInspectionTool;
import com.intellij.codeInspection.ProblemDescriptor;
import com.intellij.codeInspection.ProblemsHolder;
import com.intellij.codeInspection.QuickFix;
import com.intellij.codeInspection.sillyAssignment.SillyAssignmentInspection;
import com.intellij.modcommand.ModCommandQuickFix;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.TextRange;
import com.intellij.psi.JavaTokenType;
import com.intellij.psi.PsiAssignmentExpression;
import com.intellij.psi.PsiComment;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiElementVisitor;
import com.intellij.psi.PsiExpressionStatement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiIfStatement;
import com.intellij.psi.PsiJavaToken;
import com.intellij.psi.PsiKeyword;
import com.intellij.psi.PsiModifier;
import com.intellij.psi.PsiReferenceExpression;
import com.intellij.psi.PsiVariable;
import com.intellij.psi.util.PsiTreeUtil;
import com.siyeh.ig.bugs.EmptyStatementBodyInspection;
import com.siyeh.ig.psiutils.SideEffectChecker;

import java.util.ArrayList;
import java.util.List;

/**
 * Statements IntelliJ itself reports as doing nothing, removed with the quick fix of the inspection that reports them
 * (run as the editor runs it); only where the removal keeps the behaviour: remove_self_assignment (range: the =): x =
 * x;, this.x = x;, a[i] = a[i]; as reported by SillyAssignmentInspection ("Variable is assigned to itself"; its own
 * test includes that the target has no side effects), whose fix removes the statement.
 */
public final class RedundantStatementOps {

    private RedundantStatementOps() {
    }

    public static void removeSelfAssignment(final Project project, final PsiFile file, final TextRange range) {
        PsiElement leaf = file.findElementAt(range.getStartOffset());
        if (!(leaf instanceof PsiJavaToken) || ((PsiJavaToken) leaf).getTokenType() != JavaTokenType.EQ
                || !leaf.getTextRange().equals(range) || !(leaf.getParent() instanceof PsiAssignmentExpression)) {
            throw new DaemonException("RANGE_NOT_RESOLVED", "range " + range + " is not the '=' of an assignment");
        }
        PsiAssignmentExpression assignment = (PsiAssignmentExpression) leaf.getParent();
        if (!(assignment.getParent() instanceof PsiExpressionStatement)) {
            throw new DaemonException("REFACTORING_FAILED", "'" + assignment.getText() + "' is not a statement of its own: its value is used");
        }
        PsiElement target = ReadAction.compute(() -> {
            PsiElement l = assignment.getLExpression();
            PsiReferenceExpression reference = l instanceof PsiReferenceExpression ? (PsiReferenceExpression) l : null;
            return reference == null ? null : reference.resolve();
        });
        if (target instanceof PsiVariable && ((PsiVariable) target).hasModifierProperty(PsiModifier.VOLATILE)) {
            throw new DaemonException("REFACTORING_FAILED", "'" + assignment.getText() + "' writes a volatile variable: the write is a "
                    + "memory barrier, removing it is not behaviour-preserving");
        }
        ProblemDescriptor chosen = report(project, file, new SillyAssignmentInspection(), assignment, assignment);
        if (chosen == null) {
            throw new DaemonException("REFACTORING_FAILED", "IntelliJ's 'Variable is assigned to itself' inspection does not report '"
                    + assignment.getText() + "'");
        }
        IfToConditionalOps.apply(project, chosen, fixOf(chosen, assignment.getText()));
    }

    public static void removeEmptyIf(final Project project, final PsiFile file, final TextRange range) {
        PsiElement leaf = file.findElementAt(range.getStartOffset());
        if (!(leaf instanceof PsiKeyword) || !leaf.getTextRange().equals(range) || !(leaf.getParent() instanceof PsiIfStatement)
                || leaf.getParent().getFirstChild() != leaf) {
            throw new DaemonException("RANGE_NOT_RESOLVED", "range " + range + " is not the keyword of an if statement");
        }
        PsiIfStatement ifStatement = (PsiIfStatement) leaf.getParent();
        if (ifStatement.getElseBranch() != null) {
            throw new DaemonException("REFACTORING_FAILED", "the if statement has an else branch: IntelliJ's fix would delete it too");
        }
        if (ifStatement.getCondition() == null || ReadAction.compute(() -> SideEffectChecker.mayHaveSideEffects(ifStatement.getCondition()))) {
            throw new DaemonException("REFACTORING_FAILED", "the condition '" + (ifStatement.getCondition() == null ? "" : ifStatement.getCondition().getText())
                    + "' may have side effects (IntelliJ's SideEffectChecker); removing the if would drop them");
        }
        if (ReadAction.compute(() -> PsiTreeUtil.findChildOfType(ifStatement, PsiComment.class) != null)) {
            throw new DaemonException("REFACTORING_FAILED", "the if statement contains a comment, which IntelliJ's fix would delete with it");
        }
        ProblemDescriptor chosen = report(project, file, new EmptyStatementBodyInspection(), ifStatement, leaf);
        if (chosen == null) {
            throw new DaemonException("REFACTORING_FAILED", "IntelliJ's 'Statement with empty body' inspection does not report this if statement");
        }
        IfToConditionalOps.apply(project, chosen, fixOf(chosen, "if"));
    }

    private static ProblemDescriptor report(final Project project, final PsiFile file, final LocalInspectionTool inspection,
            final PsiElement scope, final PsiElement reported) {
        ProblemsHolder holder = new ProblemsHolder(InspectionManager.getInstance(project), file, false);
        PsiElementVisitor visitor = inspection.buildVisitor(holder, false);
        ReadAction.run(() -> PsiTreeUtil.processElements(scope, element -> {
            element.accept(visitor);
            return true;
        }));
        List<ProblemDescriptor> inside = new ArrayList<>();
        for (ProblemDescriptor descriptor : holder.getResults()) {
            PsiElement element = descriptor.getPsiElement();
            if (element != null && PsiTreeUtil.isAncestor(reported, element, false)) {
                inside.add(descriptor);
            }
        }
        return inside.size() == 1 ? inside.get(0) : null;
    }

    private static ModCommandQuickFix fixOf(final ProblemDescriptor descriptor, final String what) {
        QuickFix<?>[] fixes = descriptor.getFixes();
        if (fixes == null || fixes.length != 1 || !(fixes[0] instanceof ModCommandQuickFix)) {
            throw new DaemonException("REFACTORING_FAILED", "unexpected quick fixes for '" + what + "'");
        }
        return (ModCommandQuickFix) fixes[0];
    }
}
