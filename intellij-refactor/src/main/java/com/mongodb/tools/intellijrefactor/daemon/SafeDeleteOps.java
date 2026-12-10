package com.mongodb.tools.intellijrefactor.daemon;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.extensions.LoadingOrder;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.TextRange;
import com.intellij.psi.JavaTokenType;
import com.intellij.psi.PsiAssignmentExpression;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiExpressionStatement;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiField;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiJavaFile;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiNameIdentifierOwner;
import com.intellij.psi.PsiParameter;
import com.intellij.psi.PsiReference;
import com.intellij.psi.PsiTypeParameter;
import com.intellij.psi.impl.FindSuperElementsHelper;
import com.intellij.psi.impl.light.LightRecordMethod;
import com.intellij.psi.search.searches.OverridingMethodsSearch;
import com.intellij.psi.search.searches.ReferencesSearch;
import com.intellij.refactoring.safeDelete.JavaSafeDeleteProcessor;
import com.intellij.refactoring.safeDelete.NonCodeUsageSearchInfo;
import com.intellij.refactoring.safeDelete.SafeDeleteProcessor;
import com.intellij.refactoring.safeDelete.SafeDeleteProcessorDelegate;
import com.intellij.refactoring.safeDelete.usageInfo.SafeDeleteFieldWriteReference;
import com.intellij.refactoring.safeDelete.usageInfo.SafeDeleteMemberCalleeUsageInfo;
import com.intellij.refactoring.safeDelete.usageInfo.SafeDeleteOverridingMethodUsageInfo;
import com.intellij.refactoring.safeDelete.usageInfo.SafeDeleteParameterCallHierarchyUsageInfo;
import com.intellij.refactoring.safeDelete.usageInfo.SafeDeleteReferenceSimpleDeleteUsageInfo;
import com.intellij.usageView.UsageInfo;
import com.siyeh.ig.psiutils.SideEffectChecker;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * safe_delete: IntelliJ's Safe Delete (SafeDeleteProcessor) on a class, method, field or parameter, driven without a
 * dialog.
 */
public final class SafeDeleteOps {

    private SafeDeleteOps() {
    }

    public static void safeDelete(final Project project, final PsiFile file, final TextRange range, final boolean includeOverriders) {
        PsiNameIdentifierOwner owner = OpExecutor.nameIdentifierOwnerAt(file, range);
        if (!(owner instanceof PsiClass || owner instanceof PsiMethod || owner instanceof PsiField || owner instanceof PsiParameter)
                || owner instanceof PsiTypeParameter) {
            throw new DaemonException("RANGE_NOT_RESOLVED", "'" + owner.getName() + "' at " + range
                    + " is not a class, method, field or parameter");
        }
        List<PsiElement> elements = new ArrayList<>();
        List<PsiElement> referenced = new ArrayList<>();
        ReadAction.run(() -> collectElements(owner, includeOverriders, elements, referenced));
        ApiGuard.refuse(project, elements);
        if (OpModes.foreignOverridersKotlin()) {
            // A Kotlin overrider is deleted as its declaration; its light method is what the guard can judge.
            ApiGuard.refuse(project, ReadAction.compute(() -> referenced.stream()
                    .filter(element -> element instanceof PsiMethod && !elements.contains(element)
                            && elements.contains(element.getNavigationElement()))
                    .collect(java.util.stream.Collectors.toList())));
        }
        Map<PsiFile, Set<String>> redundantBefore = ReadAction.compute(() -> filesToWatch(file, elements, referenced));
        for (PsiFile watched : redundantBefore.keySet()) {
            redundantBefore.put(watched, StructuralOps.redundantImports(project, watched));
            OpExecutor.log("safe_delete: redundant imports before in " + watched.getName() + ": " + redundantBefore.get(watched));
        }

        ForeignUsages.guardRewrite(project, "'" + owner.getName() + "'", referenced);
        Disposable scope = Disposer.newDisposable();
        OpExecutor.withoutImportOptimizer(scope);
        try {
            SafeDeleteProcessorDelegate.EP_NAME.getPoint().registerExtension(new NoQuestionsJavaSafeDelete(project,
                    "safe delete of '" + owner.getName() + "'", owner instanceof PsiParameter ? referenced : List.of(), elements),
                    LoadingOrder.FIRST, scope);
            SafeDeleteProcessor processor = SafeDeleteProcessor.createInstance(project, null,
                    elements.toArray(PsiElement.EMPTY_ARRAY), false, false);
            OpExecutor.runCapturingConflicts(project, "safe delete of '" + owner.getName() + "'", processor::run);
        } finally {
            Disposer.dispose(scope);
        }
        for (Map.Entry<PsiFile, Set<String>> entry : redundantBefore.entrySet()) {
            if (entry.getKey().isValid()) {
                StructuralOps.deleteNewlyRedundantImports(project, entry.getKey(), entry.getValue());
            }
        }
    }

    private static void collectElements(final PsiNameIdentifierOwner owner, final boolean includeOverriders,
            final List<PsiElement> elements, final List<PsiElement> referenced) {
        if (owner instanceof PsiMethod) {
            PsiMethod method = (PsiMethod) owner;
            if (method.findSuperMethods().length > 0) {
                throw new DaemonException("REFACTORING_FAILED", "'" + method.getName() + "' overrides or implements another "
                        + "method; target the base method");
            }
            elements.add(method);
            referenced.add(method);
            List<PsiMethod> overriders = new ArrayList<>(OverridingMethodsSearch.search(method).filtering(m -> !(m instanceof LightRecordMethod))
                    .findAll());
            if (!overriders.isEmpty()) {
                if (!includeOverriders) {
                    throw new DaemonException("REFACTORING_FAILED", "'" + method.getName() + "' has " + overriders.size()
                            + " overriding/implementing method(s) (e.g. in " + overriders.get(0).getContainingClass().getQualifiedName()
                            + "); IntelliJ would ask whether to delete them too: say \"includeOverriders\": true or delete the "
                            + "overriders first");
                }
                for (PsiMethod overrider : overriders) {
                    // A Kotlin overrider is found as its light method, which Java's Safe Delete leaves in place; its own
                    // declaration (the navigation element) goes through Kotlin's Safe Delete delegate.
                    elements.add(OpModes.foreignOverridersKotlin() ? overrider.getNavigationElement() : overrider);
                }
                referenced.addAll(overriders);
            }
            if (OpModes.foreignOverridersKotlin()) {
                ForeignUsages.refuseScalaDeclarations(method);
            }
        } else if (owner instanceof PsiParameter) {
            PsiParameter parameter = (PsiParameter) owner;
            PsiElement scope = parameter.getDeclarationScope();
            if (!(scope instanceof PsiMethod)) {
                throw new DaemonException("RANGE_NOT_RESOLVED", "parameter '" + parameter.getName() + "' does not belong to a method");
            }
            PsiMethod method = (PsiMethod) scope;
            int index = method.getParameterList().getParameterIndex(parameter);
            // JavaSafeDeleteProcessor.getElementsToSearch, without its dialogs: the parameter in the whole hierarchy.
            Set<PsiElement> parameters = new LinkedHashSet<>();
            parameters.add(parameter);
            List<PsiMethod> superMethods = new ArrayList<>(List.of(method.findDeepestSuperMethods()));
            if (superMethods.isEmpty()) {
                superMethods.add(method);
            }
            PsiMethod sibling = FindSuperElementsHelper.getSiblingInheritedViaSubClass(method);
            if (sibling != null) {
                superMethods.add(sibling);
            }
            for (PsiMethod superMethod : superMethods) {
                parameters.add(superMethod.getParameterList().getParameters()[index]);
                referenced.add(superMethod);
                OverridingMethodsSearch.search(superMethod).forEach(overrider -> {
                    parameters.add(overrider.getParameterList().getParameters()[index].getNavigationElement());
                    referenced.add(overrider);
                    return true;
                });
            }
            if (parameters.size() > 1 && !includeOverriders) {
                throw new DaemonException("REFACTORING_FAILED", "'" + method.getName() + "' is part of a method hierarchy ("
                        + parameters.size() + " methods declare this parameter); IntelliJ would ask whether to delete the "
                        + "parameter in all of them: say \"includeOverriders\": true");
            }
            elements.addAll(parameters);
            referenced.add(method);
        } else {
            elements.add(owner);
            referenced.add(owner);
        }
    }

    private static Map<PsiFile, Set<String>> filesToWatch(final PsiFile file, final List<PsiElement> elements,
            final List<PsiElement> referenced) {
        Map<PsiFile, Set<String>> files = new LinkedHashMap<>();
        files.put(file, null);
        for (PsiElement element : elements) {
            PsiFile containing = element.getContainingFile();
            if (containing instanceof PsiJavaFile) {
                files.put(containing, null);
            }
        }
        for (PsiElement element : referenced) {
            for (PsiReference reference : ReferencesSearch.search(element).findAll()) {
                PsiFile containing = reference.getElement().getContainingFile();
                if (containing instanceof PsiJavaFile) {
                    files.put(containing, null);
                }
            }
        }
        return files;
    }

    // Java's Safe Delete delegate with its three dialogs replaced by answers: the overriding-methods chooser (they were
    // passed in as elements, so an overrider showing up here is unexpected: a refusal), and the caller/callee choosers,
    // whose optional extra deletions are not selected.
    private static boolean writeOnlyAssignmentWithoutSideEffects(final SafeDeleteFieldWriteReference usage) {
        return ReadAction.compute(() -> {
            PsiElement element = usage.getElement();
            if (!(element instanceof PsiAssignmentExpression) || !(element.getParent() instanceof PsiExpressionStatement)) {
                return false;
            }
            PsiAssignmentExpression assignment = (PsiAssignmentExpression) element;
            return assignment.getOperationTokenType() == JavaTokenType.EQ && assignment.getRExpression() != null
                    && !SideEffectChecker.mayHaveSideEffects(assignment.getRExpression());
        });
    }

    private static final class NoQuestionsJavaSafeDelete extends JavaSafeDeleteProcessor {
        private final Project project;
        private final String what;
        private final List<PsiElement> methodsWhoseArgumentsGo;
        private final List<PsiElement> deleted;

        NoQuestionsJavaSafeDelete(final Project project, final String what, final List<PsiElement> methodsWhoseArgumentsGo,
                final List<PsiElement> deleted) {
            this.project = project;
            this.what = what;
            this.methodsWhoseArgumentsGo = methodsWhoseArgumentsGo;
            this.deleted = deleted;
        }

        /**
         * Safe Delete's own test of a write (RefactoringUtil.verifySafeCopyExpression) is stricter than IntelliJ's
         * side effect analysis (the one the "assigned but never accessed" fix uses): an assignment statement whose
         * value nobody reads and whose right-hand side IntelliJ shows to be free of side effects (a call of a pure
         * method) goes with the field.
         */
        @Override
        public NonCodeUsageSearchInfo findUsages(final PsiElement element, final PsiElement[] allElementsToDelete,
                final List<? super UsageInfo> usages) {
            NonCodeUsageSearchInfo info = super.findUsages(element, allElementsToDelete, usages);
            for (int i = 0; i < usages.size(); i++) {
                Object usage = usages.get(i);
                if (usage instanceof SafeDeleteFieldWriteReference && !((SafeDeleteFieldWriteReference) usage).isSafeDelete()
                        && writeOnlyAssignmentWithoutSideEffects((SafeDeleteFieldWriteReference) usage)) {
                    OpExecutor.log("safe_delete: deleting the assignment " + ((SafeDeleteFieldWriteReference) usage).getElement().getText()
                            + ", free of side effects");
                    usages.set(i, new SafeDeleteReferenceSimpleDeleteUsageInfo(((SafeDeleteFieldWriteReference) usage).getElement(),
                            ((SafeDeleteFieldWriteReference) usage).getReferencedElement(), true));
                }
            }
            return info;
        }

        @Override
        public UsageInfo[] preprocessUsages(final Project project, final UsageInfo[] usages) {
            if (!methodsWhoseArgumentsGo.isEmpty()) {
                ForeignUsages.requireCoveredByUsages(this.project, what, methodsWhoseArgumentsGo, usages);
            }
            List<UsageInfo> kept = new ArrayList<>();
            for (UsageInfo usage : usages) {
                if (usage instanceof SafeDeleteMemberCalleeUsageInfo || usage instanceof SafeDeleteParameterCallHierarchyUsageInfo) {
                    OpExecutor.log("safe_delete: not selecting the optional extra deletion " + usage.getElement());
                } else if (usage instanceof SafeDeleteOverridingMethodUsageInfo && OpModes.foreignOverridersKotlin()
                        && deleted.contains(((SafeDeleteOverridingMethodUsageInfo) usage).getOverridingMethod().getNavigationElement())) {
                    OpExecutor.log("safe_delete: the overrider " + ((SafeDeleteOverridingMethodUsageInfo) usage).getOverridingMethod()
                            + " is deleted as its own declaration");
                } else if (usage instanceof SafeDeleteOverridingMethodUsageInfo) {
                    throw new DaemonException("REFACTORING_CONFLICT", "safe delete would also delete the overriding method "
                            + ((SafeDeleteOverridingMethodUsageInfo) usage).getOverridingMethod());
                } else {
                    kept.add(usage);
                }
            }
            return super.preprocessUsages(project, kept.toArray(UsageInfo.EMPTY_ARRAY));
        }
    }
}
