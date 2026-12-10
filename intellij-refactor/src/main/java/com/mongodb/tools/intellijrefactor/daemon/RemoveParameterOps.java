package com.mongodb.tools.intellijrefactor.daemon;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.TextRange;
import com.intellij.psi.PsiCall;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiExpression;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiJavaFile;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiNameIdentifierOwner;
import com.intellij.psi.PsiParameter;
import com.intellij.psi.PsiReference;
import com.intellij.psi.impl.light.LightRecordMethod;
import com.intellij.psi.javadoc.PsiDocComment;
import com.intellij.psi.search.searches.OverridingMethodsSearch;
import com.intellij.psi.search.searches.ReferencesSearch;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.refactoring.changeSignature.ChangeSignatureProcessor;
import com.intellij.refactoring.changeSignature.ParameterInfoImpl;
import com.siyeh.ig.psiutils.SideEffectChecker;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * remove_parameter: IntelliJ's Change Signature (ChangeSignatureProcessor) removing exactly the parameter the range
 * names, and changing nothing else about the signature.
 */
public final class RemoveParameterOps {

    private RemoveParameterOps() {
    }

    public static void removeParameter(final Project project, final PsiFile file, final TextRange range) {
        PsiNameIdentifierOwner owner = OpExecutor.nameIdentifierOwnerAt(file, range);
        if (!(owner instanceof PsiParameter) || !(((PsiParameter) owner).getDeclarationScope() instanceof PsiMethod)) {
            throw new DaemonException("RANGE_NOT_RESOLVED", "'" + owner.getName() + "' at " + range
                    + " is not a parameter of a method or constructor");
        }
        PsiParameter parameter = (PsiParameter) owner;
        PsiMethod method = (PsiMethod) parameter.getDeclarationScope();
        List<PsiMethod> methods = new ArrayList<>();
        Map<PsiFile, Set<String>> redundantBefore = new LinkedHashMap<>();
        int[] indexOut = new int[1];
        ReadAction.run(() -> {
            if (method.findSuperMethods().length > 0) {
                throw new DaemonException("REFACTORING_FAILED", "'" + method.getName() + "' overrides or implements another "
                        + "method; target the base method");
            }
            if (parameter.isVarArgs()) {
                throw new DaemonException("REFACTORING_FAILED", "'" + parameter.getName() + "' is a varargs parameter");
            }
            int index = method.getParameterList().getParameterIndex(parameter);
            indexOut[0] = index;
            methods.add(method);
            for (PsiMethod overrider : OverridingMethodsSearch.search(method).filtering(m -> !(m instanceof LightRecordMethod)).findAll()) {
                methods.add(overrider);
            }
            for (PsiMethod m : methods) {
                PsiParameter matching = m.getParameterList().getParameters()[index];
                for (PsiReference reference : ReferencesSearch.search(matching).findAll()) {
                    PsiElement element = reference.getElement();
                    if (PsiTreeUtil.getParentOfType(element, PsiDocComment.class) != null) {
                        continue;
                    }
                    throw new DaemonException("REFACTORING_FAILED", "parameter '" + matching.getName() + "' of " + describe(m)
                            + " is referenced at " + element.getContainingFile().getName() + ": " + element.getParent().getText());
                }
            }
            for (PsiMethod m : methods) {
                watch(redundantBefore, m.getContainingFile());
                for (PsiReference reference : ReferencesSearch.search(m).findAll()) {
                    PsiElement element = reference.getElement();
                    watch(redundantBefore, element.getContainingFile());
                    if (element.getParent() instanceof PsiCall) {
                        PsiCall call = (PsiCall) element.getParent();
                        PsiExpression[] arguments = call.getArgumentList() == null ? PsiExpression.EMPTY_ARRAY
                                : call.getArgumentList().getExpressions();
                        if (index < arguments.length && SideEffectChecker.mayHaveSideEffects(arguments[index])) {
                            throw new DaemonException("REFACTORING_FAILED", "the argument '" + arguments[index].getText() + "' at "
                                    + element.getContainingFile().getName() + " may have side effects (IntelliJ's SideEffectChecker); "
                                    + "removing it would drop them");
                        }
                    }
                }
            }
        });
        ApiGuard.refuse(project, methods);
        watch(redundantBefore, file);
        for (PsiFile watched : redundantBefore.keySet()) {
            redundantBefore.put(watched, StructuralOps.redundantImports(project, watched));
        }

        PsiParameter[] parameters = method.getParameterList().getParameters();
        List<ParameterInfoImpl> infos = new ArrayList<>();
        for (int i = 0; i < parameters.length; i++) {
            if (i != indexOut[0]) {
                infos.add(ParameterInfoImpl.create(i).withName(parameters[i].getName()).withType(parameters[i].getType()));
            }
        }
        ForeignUsages.guardRewrite(project, "method '" + method.getName() + "'", methods);
        String what = "remove parameter '" + parameter.getName() + "' of '" + method.getName() + "'";
        ChangeSignatureProcessor processor = StructuralOps.refusingChangeSignature(what, project, method,
                infos.toArray(new ParameterInfoImpl[0]), methods);
        processor.setPreviewUsages(false);
        Disposable scope = Disposer.newDisposable();
        try {
            OpExecutor.withoutImportOptimizer(scope);
            OpExecutor.runCapturingConflicts(project, what, processor::run);
        } finally {
            Disposer.dispose(scope);
        }
        for (Map.Entry<PsiFile, Set<String>> entry : redundantBefore.entrySet()) {
            if (entry.getKey().isValid()) {
                StructuralOps.deleteNewlyRedundantImports(project, entry.getKey(), entry.getValue());
            }
        }
    }

    private static void watch(final Map<PsiFile, Set<String>> files, final PsiFile file) {
        if (file instanceof PsiJavaFile) {
            files.put(file, null);
        }
    }

    private static String describe(final PsiMethod method) {
        return (method.getContainingClass() == null ? "" : method.getContainingClass().getName() + ".") + method.getName();
    }
}
