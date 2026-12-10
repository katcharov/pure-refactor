package com.mongodb.tools.intellijrefactor.daemon;

import com.intellij.java.refactoring.JavaRefactoringBundle;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Ref;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiJavaCodeReferenceElement;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.impl.source.javadoc.PsiDocMethodOrFieldRef;
import com.intellij.refactoring.ConflictsDialogBase;
import com.intellij.refactoring.inline.InlineMethodProcessor;
import com.intellij.usageView.UsageInfo;
import com.intellij.util.containers.MultiMap;

// InlineMethodProcessor for every usage, constructed directly (the handler crashes headless), with the two silent-return
// points of BaseRefactoringProcessor logged.
final class LoggingInlineMethodProcessor extends InlineMethodProcessor {

    private final String name;
    private final boolean keepDeclaration;

    LoggingInlineMethodProcessor(final Project project, final PsiMethod method) {
        this(project, method, false);
    }

    LoggingInlineMethodProcessor(final Project project, final PsiMethod method, final boolean keepDeclaration) {
        super(project, method, null, null, false, false, false, !keepDeclaration);
        this.name = method.getName();
        this.keepDeclaration = keepDeclaration;
        setPrepareSuccessfulSwingThreadCallback(OpExecutor.NO_DIALOG_TO_CLOSE);
    }

    // Inline Method of reference's call only, keeping the method ("Inline this only").
    LoggingInlineMethodProcessor(final Project project, final PsiMethod method, final PsiJavaCodeReferenceElement reference) {
        super(project, method, reference, null, true);
        this.name = method.getName();
        this.keepDeclaration = false;
        setPrepareSuccessfulSwingThreadCallback(OpExecutor.NO_DIALOG_TO_CLOSE);
    }

    @Override
    protected boolean preprocessUsages(final Ref<UsageInfo[]> refUsages) {
        OpExecutor.log("LoggingInlineMethodProcessor.preprocessUsages: incoming usage count=" + refUsages.get().length);
        boolean result = super.preprocessUsages(refUsages);
        OpExecutor.log("LoggingInlineMethodProcessor.preprocessUsages: returned " + result);
        return result;
    }

    @Override
    protected boolean showConflicts(final MultiMap<PsiElement, String> conflicts, final UsageInfo[] usages) {
        OpExecutor.log("LoggingInlineMethodProcessor.showConflicts: conflicts.size()=" + conflicts.size());
        MultiMap<PsiElement, String> kept = OpExecutor.withoutUnInlinableUsages(conflicts, keepDeclaration);
        return super.showConflicts(keepDeclaration ? withoutJavadocReferences(kept) : kept, usages);
    }

    // InlineMethodProcessor.preprocessUsages reports a javadoc reference (PsiDocMethodOrFieldRef) as "Inlined method is
    // used in javadoc" whenever it inlines every usage, and performRefactoring leaves the reference as it is.
    private static MultiMap<PsiElement, String> withoutJavadocReferences(final MultiMap<PsiElement, String> conflicts) {
        String javadoc = JavaRefactoringBundle.message("inline.method.used.in.javadoc");
        MultiMap<PsiElement, String> kept = new MultiMap<>();
        for (java.util.Map.Entry<PsiElement, java.util.Collection<String>> entry : conflicts.entrySet()) {
            if (entry.getKey() instanceof PsiDocMethodOrFieldRef && entry.getValue().stream().allMatch(javadoc::equals)) {
                OpExecutor.log("inline: keeping the javadoc reference " + entry.getKey().getText() + " (the method stays)");
                continue;
            }
            kept.putValues(entry.getKey(), entry.getValue());
        }
        return kept;
    }

    @Override
    protected ConflictsDialogBase prepareConflictsDialog(final MultiMap<PsiElement, String> conflicts, final UsageInfo[] usages) {
        return OpExecutor.refuseConflicts("inline method '" + name + "'", conflicts);
    }
}
