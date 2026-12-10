package com.mongodb.tools.intellijrefactor.daemon;

import com.intellij.codeInsight.PsiEquivalenceUtil;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.util.Disposer;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.JavaRecursiveElementVisitor;
import com.intellij.psi.PsiCallExpression;
import com.intellij.psi.PsiField;
import com.intellij.psi.PsiLiteralExpression;
import com.intellij.psi.PsiMember;
import com.intellij.psi.PsiModifier;
import com.intellij.psi.PsiModifierList;
import com.intellij.refactoring.ConflictsDialogBase;
import com.intellij.refactoring.inline.InlineParameterExpressionProcessor;
import com.intellij.usageView.UsageInfo;
import com.siyeh.ig.psiutils.SideEffectChecker;
import com.intellij.codeInspection.InspectionManager;
import com.intellij.codeInspection.ProblemDescriptor;
import com.intellij.codeInspection.ProblemsHolder;
import com.intellij.codeInspection.QuickFix;
import com.intellij.codeInspection.sameParameterValue.SameParameterValueInspection;
import com.intellij.java.refactoring.JavaRefactoringBundle;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.TextRange;
import com.intellij.psi.PsiCall;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiElementVisitor;
import com.intellij.psi.PsiExpression;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiNameIdentifierOwner;
import com.intellij.psi.PsiParameter;
import com.intellij.psi.PsiParameterList;
import com.intellij.psi.PsiReference;
import com.intellij.psi.PsiReferenceExpression;
import com.intellij.psi.search.searches.OverridingMethodsSearch;
import com.intellij.psi.search.searches.ReferencesSearch;
import com.intellij.psi.util.AccessModifier;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.psi.util.PsiUtil;
import com.intellij.refactoring.util.CommonJavaInlineUtil;
import com.intellij.refactoring.util.RefactoringConflictsUtil;
import com.intellij.util.containers.MultiMap;
import com.siyeh.ig.psiutils.VariableAccessUtils;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/** inline_parameter: IntelliJ's Inline Parameter (Refactor | Inline on a parameter, InlineParameterHandler). */
public final class InlineParameterOps {

    private InlineParameterOps() {
    }

    public static void inlineParameter(final Project project, final PsiFile file, final TextRange range) {
        PsiNameIdentifierOwner owner = OpExecutor.nameIdentifierOwnerAt(file, range);
        if (!(owner instanceof PsiParameter) || !(owner.getParent() instanceof PsiParameterList)
                || !(owner.getParent().getParent() instanceof PsiMethod)) {
            throw new DaemonException("RANGE_NOT_RESOLVED", "'" + owner.getName() + "' at " + range + " is not a parameter of a method");
        }
        PsiParameter parameter = (PsiParameter) owner;
        PsiMethod method = (PsiMethod) parameter.getParent().getParent();
        String what = "inline parameter '" + parameter.getName() + "' of '" + method.getName() + "'";
        PsiExpression[] value = new PsiExpression[1];
        ReadAction.run(() -> {
            if (parameter.isVarArgs()) {
                throw refused(JavaRefactoringBundle.message("inline.parameter.error.varargs"));
            }
            if (method.findSuperMethods().length > 0 || OverridingMethodsSearch.search(method).findFirst() != null) {
                throw refused(JavaRefactoringBundle.message("inline.parameter.error.hierarchy"));
            }
            if (!method.getManager().isInProject(method)) {
                throw refused(JavaRefactoringBundle.message("inline.parameter.error.non.project.method"));
            }
        });
        ApiGuard.refuse(project, method);
        if (!OpModes.nonJavaIdeRewrite()) {
            ForeignUsages.refuseIfAny(project, "method '" + method.getName() + "'", List.of(method));
        }
        boolean byHandler = OpModes.inlineParameterByHandler();
        PsiExpression[] sameExpression = new PsiExpression[1];
        PsiCallExpression[] sameExpressionCall = new PsiCallExpression[1];
        ReadAction.run(() -> {
            int index = method.getParameterList().getParameterIndex(parameter);
            if (byHandler) {
                value[0] = handlerScan(method, parameter, index, sameExpression, sameExpressionCall);
                if (value[0] == null) {
                    return;
                }
            } else {
                requireTheInspectionsInlineFix(project, file, method, parameter);
                for (PsiReference reference : ReferencesSearch.search(method).findAll()) {
                    if (reference.getElement().getParent() instanceof PsiCall) {
                        PsiCall call = (PsiCall) reference.getElement().getParent();
                        if (call.getArgumentList() != null && index < call.getArgumentList().getExpressionCount()) {
                            value[0] = call.getArgumentList().getExpressions()[index];
                            break;
                        }
                    }
                }
                if (value[0] == null) {
                    throw refused(JavaRefactoringBundle.message("inline.parameter.no.usages.warning.message"));
                }
            }
            MultiMap<PsiElement, String> conflicts = new MultiMap<>();
            RefactoringConflictsUtil.getInstance().analyzeMethodConflictsAfterParameterDelete(method, parameter, conflicts);
            if (!conflicts.isEmpty()) {
                OpExecutor.refuseConflicts(what, conflicts);
            }
            for (PsiReferenceExpression reference : VariableAccessUtils.getVariableReferences(parameter)) {
                if (PsiUtil.isAccessedForWriting(reference)) {
                    throw refused(JavaRefactoringBundle.message("inline.parameter.write.usages.warning.message"));
                }
            }
        });
        // Usages outside Java: the argument IntelliJ's Change Signature drops there must be the inlined value (or a
        // wildcard).
        ForeignUsages.guardInlinedParameter(project, "method '" + method.getName() + "'", method,
                ReadAction.compute(() -> method.getParameterList().getParameterIndex(parameter)),
                sameExpression[0] != null ? null : value[0]);
        if (sameExpression[0] != null) {
            inlineSameExpression(project, method, parameter, sameExpressionCall[0], sameExpression[0], what);
            return;
        }
        PsiExpression defToInline = value[0];
        WriteCommandAction.runWriteCommandAction(project, JavaRefactoringBundle.message("inline.parameter.refactoring"), null, () -> {
            Collection<PsiReferenceExpression> references = new ArrayList<>(VariableAccessUtils.getVariableReferences(parameter));
            for (PsiReferenceExpression reference : references) {
                CommonJavaInlineUtil.getInstance().inlineVariable(parameter, defToInline, reference, null);
            }
        });
        PsiDocumentManager.getInstance(project).commitAllDocuments();
        TextRange nameRange = ReadAction.compute(() -> parameter.getNameIdentifier().getTextRange());
        RemoveParameterOps.removeParameter(project, file, nameRange);
    }

    // InlineParameterHandler.inlineElement's scan of the calls of method, step for step (its private lambda, reproduced
    // because the handler is interactive): every reference whose parent is a call (PsiCallExpression: a method call,
    // new, this(...)/super(...); other references are the later conflict check's) passes an argument at index that is
    // either a constant (InlineToAnonymousConstructorProcessor.isConstant, or a reference to a final field), all the
    // same constant (isSameConstant), or, when no call passes a constant, the same non-constant expression
    // (PsiEquivalenceUtil.areElementsEquivalent; the parameter itself, passed on by a recursive call, is skipped).
    private static PsiExpression handlerScan(final PsiMethod method, final PsiParameter parameter, final int index,
            final PsiExpression[] sameExpressionOut, final PsiCallExpression[] sameExpressionCallOut) {
        PsiExpression nonConstant = null;
        PsiCallExpression nonConstantCall = null;
        PsiExpression constant = null;
        int occurrences = 0;
        boolean consistent = true;
        for (PsiReference reference : ReferencesSearch.search(method).findAll()) {
            PsiElement parent = reference.getElement().getParent();
            if (!(parent instanceof PsiCallExpression)) {
                continue;
            }
            PsiCallExpression call = (PsiCallExpression) parent;
            occurrences++;
            PsiExpression[] arguments = call.getArgumentList() == null ? PsiExpression.EMPTY_ARRAY : call.getArgumentList().getExpressions();
            if (arguments.length <= index) {
                consistent = false;
                break;
            }
            PsiExpression argument = arguments[index];
            if (nonConstant != null) {
                if (!PsiEquivalenceUtil.areElementsEquivalent(nonConstant, argument)) {
                    consistent = false;
                    break;
                }
            } else if (isConstant(argument) || referencedFinalField(argument) != null) {
                if (constant == null) {
                    constant = argument;
                } else if (!isSameConstant(argument, constant)) {
                    consistent = false;
                    break;
                }
            } else if (!isRecursiveReferencedParameter(argument, parameter)) {
                if (constant != null) {
                    consistent = false;
                    break;
                }
                nonConstant = argument;
                nonConstantCall = call;
            }
        }
        if (occurrences == 0) {
            throw refused(JavaRefactoringBundle.message("inline.parameter.no.usages.warning.message"));
        }
        if (!consistent) {
            throw refused(JavaRefactoringBundle.message("inline.parameter.cannot.find.initializer.warning.message")
                    + " (the calls do not all pass the same value)");
        }
        if (nonConstant != null) {
            sameExpressionOut[0] = nonConstant;
            sameExpressionCallOut[0] = nonConstantCall;
            return null;
        }
        if (constant == null) {
            throw refused(JavaRefactoringBundle.message("inline.parameter.cannot.find.initializer.warning.message"));
        }
        boolean[] inaccessible = new boolean[1];
        constant.accept(new JavaRecursiveElementVisitor() {
            @Override
            public void visitReferenceExpression(final PsiReferenceExpression expression) {
                super.visitReferenceExpression(expression);
                PsiElement resolved = expression.resolve();
                if (resolved instanceof PsiMember && !PsiUtil.isMemberAccessibleAt((PsiMember) resolved, method)) {
                    inaccessible[0] = true;
                }
            }
        });
        if (inaccessible[0]) {
            throw refused(JavaRefactoringBundle.message("inline.parameter.not.accessible.warning.message"));
        }
        return constant;
    }

    private static boolean isConstant(final PsiExpression expression) {
        return JavaPsiFacade.getInstance(expression.getProject()).getConstantEvaluationHelper()
                .computeConstantExpression(expression) != null || isNullLiteral(expression);
    }

    private static boolean isNullLiteral(final PsiExpression expression) {
        return expression instanceof PsiLiteralExpression && "null".equals(expression.getText());
    }

    private static PsiField referencedFinalField(final PsiExpression argument) {
        if (argument instanceof PsiReferenceExpression && ((PsiReferenceExpression) argument).resolve() instanceof PsiField) {
            PsiField field = (PsiField) ((PsiReferenceExpression) argument).resolve();
            PsiModifierList modifiers = field.getModifierList();
            if (modifiers != null && modifiers.hasModifierProperty(PsiModifier.FINAL)) {
                return field;
            }
        }
        return null;
    }

    private static boolean isRecursiveReferencedParameter(final PsiExpression argument, final PsiParameter parameter) {
        if (argument instanceof PsiReferenceExpression) {
            PsiElement element = ((PsiReferenceExpression) argument).resolve();
            if (element instanceof PsiParameter) {
                return element.equals(parameter);
            }
        }
        return false;
    }

    private static boolean isSameConstant(final PsiExpression first, final PsiExpression second) {
        boolean firstNull = isNullLiteral(first);
        boolean secondNull = isNullLiteral(second);
        if (firstNull || secondNull) {
            return firstNull && secondNull;
        }
        PsiField firstField = referencedFinalField(first);
        PsiField secondField = referencedFinalField(second);
        if (firstField != null && firstField == secondField) {
            if (firstField.hasModifierProperty(PsiModifier.STATIC)) {
                return true;
            }
            PsiExpression firstQualifier = ((PsiReferenceExpression) first).getQualifierExpression();
            PsiExpression secondQualifier = ((PsiReferenceExpression) second).getQualifierExpression();
            return firstQualifier == null && secondQualifier == null
                    || firstQualifier != null && secondQualifier != null && PsiEquivalenceUtil.areElementsEquivalent(firstQualifier, secondQualifier);
        }
        Object firstValue = JavaPsiFacade.getInstance(first.getProject()).getConstantEvaluationHelper().computeConstantExpression(first);
        Object secondValue = JavaPsiFacade.getInstance(second.getProject()).getConstantEvaluationHelper().computeConstantExpression(second);
        return firstValue != null && firstValue.equals(secondValue);
    }

    // Every call passes one same non-constant expression: the handler's InlineParameterExpressionProcessor, with the
    // dialog's default for "create a local" (when the parameter is read more than once) and its conflicts a refusal.
    private static void inlineSameExpression(final Project project, final PsiMethod method, final PsiParameter parameter,
            final PsiCallExpression call, final PsiExpression expression, final String what) {
        boolean[] createLocal = new boolean[1];
        ReadAction.run(() -> {
            if (SideEffectChecker.mayHaveSideEffects(expression)) {
                throw refused("every call passes '" + expression.getText() + "', which IntelliJ's SideEffectChecker cannot show to be "
                        + "pure: moving its evaluation into the method could change behaviour");
            }
            createLocal[0] = ReferencesSearch.search(parameter).findAll().size() > 1;
        });
        InlineParameterExpressionProcessor processor = new InlineParameterExpressionProcessor(call, method, parameter, expression,
                createLocal[0]) {
            @Override
            protected ConflictsDialogBase prepareConflictsDialog(final MultiMap<PsiElement, String> conflicts, final UsageInfo[] usages) {
                return OpExecutor.refuseConflicts(what, conflicts);
            }
        };
        processor.setPrepareSuccessfulSwingThreadCallback(OpExecutor.NO_DIALOG_TO_CLOSE);
        processor.setPreviewUsages(false);
        Disposable scope = Disposer.newDisposable();
        try {
            OpExecutor.withoutImportOptimizer(scope);
            OpExecutor.runCapturingConflicts(project, what, processor::run);
        } finally {
            Disposer.dispose(scope);
        }
    }

    private static void requireTheInspectionsInlineFix(final Project project, final PsiFile file, final PsiMethod method,
            final PsiParameter parameter) {
        SameParameterValueInspection inspection = new SameParameterValueInspection();
        inspection.highestModifier = AccessModifier.PUBLIC;
        ProblemsHolder holder = new ProblemsHolder(InspectionManager.getInstance(project), file, false);
        PsiElementVisitor visitor = inspection.getSharedLocalInspectionTool().buildVisitor(holder, false);
        method.accept(visitor);
        for (ProblemDescriptor descriptor : holder.getResults()) {
            PsiElement reported = descriptor.getPsiElement();
            if (reported == null || !PsiTreeUtil.isAncestor(parameter, reported, false)) {
                continue;
            }
            QuickFix<?>[] fixes = descriptor.getFixes();
            if (fixes != null) {
                for (QuickFix<?> fix : fixes) {
                    if (fix instanceof SameParameterValueInspection.InlineParameterValueFix) {
                        return;
                    }
                }
            }
            throw refused("IntelliJ's 'Method parameter always has the same value' inspection reports '" + parameter.getName()
                    + "' but offers no inline fix (e.g. the value is not accessible from the method)");
        }
        throw refused("IntelliJ's 'Method parameter always has the same value' inspection does not report '" + parameter.getName()
                + "': not every call passes the same constant (or a usage is not a call, or the method is an entry point)");
    }

    private static DaemonException refused(final String message) {
        return new DaemonException("REFACTORING_FAILED", message);
    }
}
