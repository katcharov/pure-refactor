package com.mongodb.tools.intellijrefactor.daemon;

import com.intellij.codeInsight.daemon.impl.quickfix.RemoveUnusedVariableFix;
import com.intellij.codeInspection.InspectionManager;
import com.intellij.codeInspection.JoinDeclarationAndAssignmentJavaInspection;
import com.intellij.codeInspection.LocalInspectionTool;
import com.intellij.codeInspection.LocalQuickFix;
import com.intellij.codeInspection.ProblemDescriptor;
import com.intellij.codeInspection.ProblemsHolder;
import com.intellij.codeInspection.QuickFix;
import com.intellij.codeInspection.redundantCast.RedundantCastInspection;
import com.intellij.codeInspection.unusedSymbol.UnusedSymbolLocalInspection;
import com.intellij.modcommand.ActionContext;
import com.intellij.modcommand.ModChooseAction;
import com.intellij.modcommand.ModCommand;
import com.intellij.modcommand.ModCommandAction;
import com.intellij.modcommand.ModCommandExecutor;
import com.intellij.modcommand.ModCommandQuickFix;
import com.intellij.modcommand.ModCommandService;
import com.intellij.modcommand.ModDisplayMessage;
import com.intellij.modcommand.ModShowConflicts;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.TextRange;
import com.intellij.psi.PsiAssignmentExpression;
import com.intellij.psi.PsiComment;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiElementVisitor;
import com.intellij.psi.PsiExpression;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiIdentifier;
import com.intellij.psi.PsiLocalVariable;
import com.intellij.psi.PsiMember;
import com.intellij.psi.PsiNewExpression;
import com.intellij.psi.PsiReferenceExpression;
import com.intellij.psi.PsiResourceVariable;
import com.intellij.psi.PsiTypeCastExpression;
import com.intellij.psi.PsiTypeElement;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.psi.util.PsiUtil;
import com.intellij.refactoring.RefactoringBundle;
import com.intellij.refactoring.inline.InlineLocalHandler;
import com.siyeh.ig.psiutils.SideEffectChecker;
import com.siyeh.ig.psiutils.VariableAccessUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/**
 * Local cleanups that are IntelliJ's own inspection quick fixes or Inline Variable's "This reference only", run as the
 * editor runs them; anything that would need a decision (IntelliJ's choosers) is refused: remove_unused_variable
 * (range: the local's name in its declaration): "Remove variable 'x'" (RemoveUnusedVariableFix) of the "Unused
 * declaration" inspection's local part (UnusedSymbolLocalInspection, short name unused, enabled by default), for a
 * local it reports as never used or assigned but never accessed.
 */
public final class LocalCleanupOps {

    private LocalCleanupOps() {
    }

    public static void removeUnusedVariable(final Project project, final PsiFile file, final TextRange range) {
        PsiLocalVariable local = localAt(file, range);
        if (local instanceof PsiResourceVariable) {
            throw new DaemonException("REFACTORING_FAILED", "'" + local.getName() + "' is a resource: closing it is behaviour");
        }
        if (ReadAction.compute(() -> PsiTreeUtil.findChildOfType(local, PsiComment.class) != null)) {
            throw new DaemonException("REFACTORING_FAILED", "the declaration of '" + local.getName()
                    + "' holds a comment, which IntelliJ's fix would delete with it");
        }
        ProblemDescriptor descriptor = reported(project, file, new UnusedSymbolLocalInspection(), local, local,
                fix -> ModCommandService.getInstance().unwrap(fix) instanceof RemoveUnusedVariableFix);
        if (descriptor == null) {
            throw new DaemonException("REFACTORING_FAILED", "IntelliJ's 'Unused declaration' inspection does not report '" + local.getName()
                    + "' as never used or never read");
        }
        apply(project, descriptor, fixOf(descriptor, fix -> ModCommandService.getInstance().unwrap(fix) instanceof RemoveUnusedVariableFix),
                "Remove variable '" + local.getName() + "'");
    }

    // Whether the range is exactly the name of a reference to a local (then inline_variable inlines that usage only).
    static PsiReferenceExpression localReferenceAt(final PsiFile file, final TextRange range) {
        PsiElement leaf = file.findElementAt(range.getStartOffset());
        if (!(leaf instanceof PsiIdentifier) || !leaf.getTextRange().equals(range) || !(leaf.getParent() instanceof PsiReferenceExpression)) {
            return null;
        }
        PsiReferenceExpression reference = (PsiReferenceExpression) leaf.getParent();
        return reference.getReferenceNameElement() == leaf && reference.resolve() instanceof PsiLocalVariable ? reference : null;
    }

    public static void inlineOneUsage(final Project project, final PsiFile file, final PsiReferenceExpression reference) {
        PsiLocalVariable local = (PsiLocalVariable) reference.resolve();
        String name = local.getName();
        if (PsiUtil.isAccessedForWriting(reference)) {
            throw new DaemonException("REFACTORING_FAILED", "this usage of '" + name + "' writes it");
        }
        PsiExpression initializer = local.getInitializer();
        if (initializer == null) {
            throw new DaemonException("REFACTORING_FAILED", "local '" + name + "' has no initializer");
        }
        List<PsiReferenceExpression> references = new ArrayList<>(VariableAccessUtils.getVariableReferences(local));
        for (PsiReferenceExpression other : references) {
            if (PsiUtil.isAccessedForWriting(other)) {
                throw new DaemonException("REFACTORING_FAILED", "local '" + name + "' is written after its declaration");
            }
        }
        if (references.size() < 2) {
            throw new DaemonException("REFACTORING_FAILED", "this is the only usage of '" + name + "': inline the declaration instead");
        }
        if (SideEffectChecker.mayHaveSideEffects(initializer) || PsiTreeUtil.findChildOfType(initializer, PsiNewExpression.class, false) != null
                || initializer instanceof PsiNewExpression) {
            throw new DaemonException("REFACTORING_FAILED", "the initializer '" + initializer.getText() + "' of '" + name
                    + "' may have side effects or creates an object (IntelliJ's SideEffectChecker); inlining one usage would evaluate it twice");
        }
        Editor editor = EditorFactory.getInstance().createEditor(OpExecutor.documentOf(project, file), project);
        try {
            editor.getCaretModel().moveToOffset(reference.getTextRange().getStartOffset());
            ActionContext context = ActionContext.from(editor, file).withElement(reference);
            ModCommand asked = ReadAction.compute(() ->
                    InlineLocalHandler.doInline(context, local, reference, InlineLocalHandler.InlineMode.CHECK_CONFLICTS));
            String thisOnly = RefactoringBundle.message("inline.popup.this.only");
            ModCommand command = null;
            for (ModCommand part : asked.unpack()) {
                if (part instanceof ModChooseAction && !((ModChooseAction) part).actions().isEmpty()
                        && thisOnly.equals(((ModChooseAction) part).actions().get(0).getFamilyName())) {
                    ModCommandAction first = ((ModChooseAction) part).actions().get(0);
                    command = ReadAction.compute(() -> first.perform(context));
                }
            }
            if (command == null) {
                refuseDecisions(asked, "Inline Variable '" + name + "'");
                // No chooser (the editor's "show inline dialog" setting off): the step the chooser's first option runs.
                command = ReadAction.compute(() -> InlineLocalHandler.doInline(context, local, reference, InlineLocalHandler.InlineMode.INLINE_ONE));
            }
            refuseDecisions(command, "Inline Variable '" + name + "' (this reference only)");
            execute(project, context, command, "Inline Variable '" + name + "' (this reference only)");
        } finally {
            EditorFactory.getInstance().releaseEditor(editor);
        }
    }

    public static void joinDeclaration(final Project project, final PsiFile file, final TextRange range) {
        PsiLocalVariable local = localAt(file, range);
        PsiElement scope = ReadAction.compute(() -> PsiTreeUtil.getParentOfType(local, com.intellij.psi.PsiCodeBlock.class));
        if (scope == null) {
            throw new DaemonException("REFACTORING_FAILED", "'" + local.getName() + "' is not declared in a code block");
        }
        ProblemDescriptor descriptor = reportedWhere(project, file, new JoinDeclarationAndAssignmentJavaInspection(), scope,
                element -> {
                    PsiAssignmentExpression assignment = PsiTreeUtil.getParentOfType(element, PsiAssignmentExpression.class, false);
                    return assignment != null && assignment.getLExpression() instanceof PsiReferenceExpression
                            && ((PsiReferenceExpression) assignment.getLExpression()).resolve() == local;
                });
        if (descriptor == null) {
            throw new DaemonException("REFACTORING_FAILED", "IntelliJ's 'Assignment can be joined with declaration' inspection does not report '"
                    + local.getName() + "'");
        }
        PsiAssignmentExpression assignment = ReadAction.compute(() ->
                PsiTreeUtil.getParentOfType(descriptor.getPsiElement(), PsiAssignmentExpression.class, false));
        if (local.getInitializer() != null && ReadAction.compute(() -> PsiTreeUtil.findChildOfType(local.getInitializer(), PsiComment.class, false) != null)) {
            throw new DaemonException("REFACTORING_FAILED", "the initializer of '" + local.getName() + "' holds a comment, which the join would delete");
        }
        OpExecutor.log("join_declaration: '" + local.getName() + "' with '" + assignment.getText() + "'");
        apply(project, descriptor, fixOf(descriptor, fix -> true), "Join declaration and assignment of '" + local.getName() + "'");
    }

    public static void removeRedundantCast(final Project project, final PsiFile file, final TextRange range) {
        PsiTypeElement type = ReadAction.compute(() -> {
            PsiElement leaf = file.findElementAt(range.getStartOffset());
            PsiTypeElement element = PsiTreeUtil.getParentOfType(leaf, PsiTypeElement.class, false);
            while (element != null && !element.getTextRange().equals(range)) {
                element = PsiTreeUtil.getParentOfType(element, PsiTypeElement.class, true);
            }
            return element != null && element.getParent() instanceof PsiTypeCastExpression
                    && ((PsiTypeCastExpression) element.getParent()).getCastType() == element ? element : null;
        });
        if (type == null) {
            throw new DaemonException("RANGE_NOT_RESOLVED", "range " + range + " is not the type of a cast expression");
        }
        PsiElement scope = ReadAction.compute(() -> {
            PsiMember member = PsiTreeUtil.getParentOfType(type, PsiMember.class);
            return member == null ? file : member;
        });
        ProblemDescriptor descriptor = reportedWhere(project, file, new RedundantCastInspection(), scope, element -> element == type);
        if (descriptor == null) {
            throw new DaemonException("REFACTORING_FAILED", "IntelliJ's 'Redundant type cast' inspection does not report the cast '"
                    + type.getParent().getText() + "'");
        }
        apply(project, descriptor, fixOf(descriptor, fix -> true), "Remove redundant cast '" + type.getParent().getText() + "'");
    }

    private static PsiLocalVariable localAt(final PsiFile file, final TextRange range) {
        com.intellij.psi.PsiNameIdentifierOwner owner = OpExecutor.nameIdentifierOwnerAt(file, range);
        if (!(owner instanceof PsiLocalVariable)) {
            throw new DaemonException("RANGE_NOT_RESOLVED", "'" + owner.getName() + "' at " + range + " is not a local variable");
        }
        return (PsiLocalVariable) owner;
    }

    private static ProblemDescriptor reported(final Project project, final PsiFile file, final LocalInspectionTool inspection,
            final PsiElement element, final PsiElement reportedIn, final Predicate<LocalQuickFix> wanted) {
        ProblemsHolder holder = new ProblemsHolder(InspectionManager.getInstance(project), file, false);
        PsiElementVisitor visitor = inspection.buildVisitor(holder, false);
        ReadAction.run(() -> element.accept(visitor));
        List<ProblemDescriptor> found = new ArrayList<>();
        for (ProblemDescriptor descriptor : holder.getResults()) {
            if (descriptor.getPsiElement() != null && PsiTreeUtil.isAncestor(reportedIn, descriptor.getPsiElement(), false)
                    && hasFix(descriptor, wanted)) {
                found.add(descriptor);
            }
        }
        return found.size() == 1 ? found.get(0) : null;
    }

    private static ProblemDescriptor reportedWhere(final Project project, final PsiFile file, final LocalInspectionTool inspection,
            final PsiElement scope, final Predicate<PsiElement> where) {
        ProblemsHolder holder = new ProblemsHolder(InspectionManager.getInstance(project), file, false);
        PsiElementVisitor visitor = inspection.buildVisitor(holder, false);
        ReadAction.run(() -> PsiTreeUtil.processElements(scope, element -> {
            element.accept(visitor);
            return true;
        }));
        return ReadAction.compute(() -> {
            // An element can be reported once per context the visitor reaches it from (a cast in a call that is an
            // operand).
            java.util.Map<PsiElement, ProblemDescriptor> found = new java.util.LinkedHashMap<>();
            for (ProblemDescriptor descriptor : holder.getResults()) {
                if (descriptor.getPsiElement() != null && where.test(descriptor.getPsiElement())) {
                    found.putIfAbsent(descriptor.getPsiElement(), descriptor);
                }
            }
            return found.size() == 1 ? found.values().iterator().next() : null;
        });
    }

    private static boolean hasFix(final ProblemDescriptor descriptor, final Predicate<LocalQuickFix> wanted) {
        QuickFix<?>[] fixes = descriptor.getFixes();
        if (fixes != null) {
            for (QuickFix<?> fix : fixes) {
                if (fix instanceof LocalQuickFix && wanted.test((LocalQuickFix) fix)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static ModCommandQuickFix fixOf(final ProblemDescriptor descriptor, final Predicate<LocalQuickFix> wanted) {
        QuickFix<?>[] fixes = descriptor.getFixes();
        if (fixes != null) {
            for (QuickFix<?> fix : fixes) {
                if (fix instanceof ModCommandQuickFix && wanted.test((LocalQuickFix) fix)) {
                    return (ModCommandQuickFix) fix;
                }
            }
        }
        throw new DaemonException("REFACTORING_FAILED", "no quick fix of the expected kind for '" + descriptor.getDescriptionTemplate() + "'");
    }

    // The fix as the editor applies it, refused when it would ask a question (side effects to extract or delete).
    private static void apply(final Project project, final ProblemDescriptor descriptor, final ModCommandQuickFix fix, final String what) {
        ModCommand command = ReadAction.compute(() -> fix.perform(project, descriptor));
        refuseDecisions(command, what);
        execute(project, ActionContext.from(descriptor), command, what);
    }

    private static void refuseDecisions(final ModCommand command, final String what) {
        for (ModCommand part : command.unpack()) {
            if (part instanceof ModChooseAction) {
                ModChooseAction chooser = (ModChooseAction) part;
                List<String> options = new ArrayList<>();
                for (ModCommandAction action : chooser.actions()) {
                    options.add("'" + action.getFamilyName() + "'");
                }
                throw new DaemonException("REFACTORING_CONFLICT", what + " would need a decision: IntelliJ asks '" + chooser.title()
                        + "' with the options " + String.join(", ", options));
            }
            if (part instanceof ModShowConflicts) {
                throw new DaemonException("REFACTORING_CONFLICT", what + " would need a decision: " + part);
            }
            if (part instanceof ModDisplayMessage && ((ModDisplayMessage) part).kind() == ModDisplayMessage.MessageKind.ERROR) {
                throw new DaemonException("REFACTORING_FAILED", what + ": " + ((ModDisplayMessage) part).messageText());
            }
        }
    }

    private static void execute(final Project project, final ActionContext context, final ModCommand command, final String what) {
        ModCommandExecutor.BatchExecutionResult[] result = new ModCommandExecutor.BatchExecutionResult[1];
        CommandProcessor.getInstance().executeCommand(project,
                () -> result[0] = ModCommandExecutor.getInstance().executeInBatch(context, command), what, null);
        if (result[0] != ModCommandExecutor.Result.SUCCESS) {
            throw new DaemonException("REFACTORING_FAILED", what + " did not apply: " + result[0].getMessage());
        }
        PsiDocumentManager.getInstance(project).commitAllDocuments();
    }
}
