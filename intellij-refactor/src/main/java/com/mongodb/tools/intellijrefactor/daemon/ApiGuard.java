package com.mongodb.tools.intellijrefactor.daemon;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ProjectFileIndex;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiJavaFile;
import com.intellij.psi.PsiMember;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiModifier;
import com.intellij.psi.PsiParameter;
import com.intellij.psi.search.searches.OverridingMethodsSearch;

import java.util.Arrays;
import java.util.Collection;

// The public-API guard (api-guard=internal-packages).
final class ApiGuard {

    private ApiGuard() {
    }

    static void refuse(final Project project, final Collection<? extends PsiElement> elements) {
        if (!OpModes.apiGuard()) {
            return;
        }
        for (PsiElement element : elements) {
            String api = ReadAction.compute(() -> describeIfPublicApi(project, element));
            if (api != null) {
                throw new DaemonException("REFACTORING_FAILED", "public API: " + api + "; remove or change it by hand");
            }
        }
    }

    static void refuse(final Project project, final PsiElement element) {
        refuse(project, java.util.List.of(element));
    }

    static void refuseHierarchy(final Project project, final PsiMethod method) {
        if (!OpModes.apiGuard()) {
            return;
        }
        java.util.List<PsiElement> all = ReadAction.compute(() -> {
            java.util.List<PsiElement> list = new java.util.ArrayList<>();
            list.add(method);
            list.addAll(Arrays.asList(method.findDeepestSuperMethods()));
            list.addAll(OverridingMethodsSearch.search(method).findAll());
            return list;
        });
        refuse(project, all);
    }

    static String describeIfPublicApi(final Project project, final PsiElement element) {
        PsiElement target = element instanceof PsiParameter && ((PsiParameter) element).getDeclarationScope() instanceof PsiMethod
                ? ((PsiParameter) element).getDeclarationScope() : element;
        if (!(target instanceof PsiMember) || !isPublicApi(project, (PsiMember) target)) {
            return null;
        }
        return describe((PsiMember) target);
    }

    static boolean isPublicApi(final Project project, final PsiMember member) {
        if (!(member.hasModifierProperty(PsiModifier.PUBLIC) || member.hasModifierProperty(PsiModifier.PROTECTED))) {
            return false;
        }
        // The type must be reachable from outside its package: public top-level, nested types public or protected all
        // the way out.
        PsiClass type = member instanceof PsiClass ? (PsiClass) member : member.getContainingClass();
        for (PsiClass current = type; current != null; current = current.getContainingClass()) {
            boolean topLevel = current.getContainingClass() == null;
            if (current instanceof com.intellij.psi.PsiAnonymousClass || current instanceof com.intellij.psi.PsiTypeParameter) {
                return false;
            }
            if (topLevel ? !current.hasModifierProperty(PsiModifier.PUBLIC)
                    : !(current.hasModifierProperty(PsiModifier.PUBLIC) || current.hasModifierProperty(PsiModifier.PROTECTED))) {
                return false;
            }
        }
        PsiFile file = member.getContainingFile();
        if (!(file instanceof PsiJavaFile)) {
            return false;
        }
        VirtualFile virtualFile = file.getVirtualFile();
        if (virtualFile != null && ProjectFileIndex.getInstance(project).isInTestSourceContent(virtualFile)) {
            return false;
        }
        return !Arrays.asList(((PsiJavaFile) file).getPackageName().split("\\.")).contains("internal");
    }

    private static String describe(final PsiMember member) {
        if (member instanceof PsiClass) {
            return "class " + (((PsiClass) member).getQualifiedName() == null ? ((PsiClass) member).getName() : ((PsiClass) member).getQualifiedName());
        }
        PsiClass owner = member.getContainingClass();
        String where = owner == null ? "" : (owner.getQualifiedName() == null ? owner.getName() : owner.getQualifiedName()) + "#";
        if (member instanceof PsiMethod) {
            PsiMethod method = (PsiMethod) member;
            StringBuilder parameters = new StringBuilder();
            for (PsiParameter parameter : method.getParameterList().getParameters()) {
                parameters.append(parameters.length() == 0 ? "" : ",").append(parameter.getType().getPresentableText());
            }
            return (method.isConstructor() ? "constructor " : "method ") + where + method.getName() + "(" + parameters + ")";
        }
        return "field " + where + ((com.intellij.psi.PsiNamedElement) member).getName();
    }
}
