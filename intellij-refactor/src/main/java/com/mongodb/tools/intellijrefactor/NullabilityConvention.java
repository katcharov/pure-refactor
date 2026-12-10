package com.mongodb.tools.intellijrefactor;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.project.Project;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiAnnotation;
import com.intellij.psi.PsiAnnotationMemberValue;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiModifierList;
import com.intellij.psi.PsiReferenceExpression;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.psi.search.searches.AnnotatedElementsSearch;

import java.util.List;
import java.util.TreeSet;

/**
 * The nullability annotations a project declares for itself, found in its own sources: annotation types meta-annotated
 * as JSR 305 nicknames (@javax.annotation.meta.TypeQualifierNickname) of @javax.annotation.Nonnull.
 */
public final class NullabilityConvention {

    static final String NICKNAME = "javax.annotation.meta.TypeQualifierNickname";
    static final String NONNULL = "javax.annotation.Nonnull";

    private NullabilityConvention() {
    }

    /** The project's [nullable, notNull] annotation names, each null when the sources do not name exactly one. */
    public static String[] infer(final Project project) {
        return ReadAction.compute(() -> {
            PsiClass nickname = JavaPsiFacade.getInstance(project).findClass(NICKNAME, GlobalSearchScope.allScope(project));
            if (nickname == null) {
                DaemonLog.log("nullability: " + NICKNAME + " is not on the classpath - IntelliJ's defaults");
                return new String[] {null, null};
            }
            TreeSet<String> nullable = new TreeSet<>();
            TreeSet<String> notNull = new TreeSet<>();
            for (PsiClass annotation : AnnotatedElementsSearch.searchPsiClasses(nickname, GlobalSearchScope.projectScope(project))
                    .findAll()) {
                if (!annotation.isAnnotationType() || annotation.getQualifiedName() == null) {
                    continue;
                }
                PsiModifierList modifiers = annotation.getModifierList();
                PsiAnnotation nonnull = modifiers == null ? null : modifiers.findAnnotation(NONNULL);
                if (nonnull == null) {
                    continue;
                }
                String when = when(nonnull);
                if (when.equals("MAYBE") || when.equals("UNKNOWN")) {
                    nullable.add(annotation.getQualifiedName());
                } else if (when.equals("ALWAYS")) {
                    notNull.add(annotation.getQualifiedName());
                }
            }
            return new String[] {pick("nullable", nullable), pick("notnull", notNull)};
        });
    }

    // The when constant's name, ALWAYS when not given.
    private static String when(final PsiAnnotation nonnull) {
        PsiAnnotationMemberValue value = nonnull.findDeclaredAttributeValue("when");
        if (value == null) {
            return "ALWAYS";
        }
        if (value instanceof PsiReferenceExpression) {
            String name = ((PsiReferenceExpression) value).getReferenceName();
            return name == null ? "" : name;
        }
        return value.getText();
    }

    private static String pick(final String kind, final TreeSet<String> candidates) {
        if (candidates.size() == 1) {
            DaemonLog.log("nullability: " + kind + "=" + candidates.first() + " (the project's own JSR 305 nickname)");
            return candidates.first();
        }
        DaemonLog.log("nullability: " + (candidates.isEmpty() ? "no" : "several (" + List.copyOf(candidates) + ")")
                + " JSR 305 " + kind + " nicknames in the project's sources - IntelliJ's default");
        return null;
    }
}
