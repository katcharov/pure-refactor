package com.mongodb.tools.intellijrefactor.daemon;

import com.intellij.codeInsight.intention.impl.AddSingleMemberStaticImportAction;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.TextRange;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiImportList;
import com.intellij.psi.PsiImportStaticStatement;
import com.intellij.psi.PsiJavaFile;
import com.intellij.psi.PsiMember;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiModifier;
import com.intellij.psi.PsiReference;
import com.intellij.psi.PsiReferenceExpression;
import com.intellij.psi.SmartPointerManager;
import com.intellij.psi.SmartPsiElementPointer;
import com.intellij.psi.util.PsiTreeUtil;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

// inline-static-imports=source: a static member that the body inline_method inlined referred to through a static import
// of its own file, and that IntelliJ's inliner wrote qualified into a file without that import
// (Timeout.ZeroSemantics.ZERO_DURATION_MEANS_INFINITE), is given the static import back with IntelliJ's own "Add static
// import for '...'" intention (AddSingleMemberStaticImportAction, as the editor runs it on that reference).
final class InlinedStaticImports {

    private InlinedStaticImports() {
    }

    // Before the op: the members (class name + . + member name, or + .* for an on-demand import) that the file declaring
    // the method at range imports statically; empty when the range names no method.
    static Set<String> ofInlinedMethod(final PsiFile file, final TextRange range) {
        return ReadAction.compute(() -> {
            Set<String> imported = new HashSet<>();
            PsiElement leaf = file.findElementAt(range.getStartOffset());
            PsiMethod method = PsiTreeUtil.getParentOfType(leaf, PsiMethod.class, false);
            if (method == null || method.getNameIdentifier() != leaf) {
                PsiReference reference = file.findReferenceAt(range.getStartOffset());
                PsiElement resolved = reference == null ? null : reference.resolve();
                method = resolved instanceof PsiMethod ? (PsiMethod) resolved : null;
            }
            PsiFile source = method == null ? null : method.getContainingFile();
            PsiImportList imports = source instanceof PsiJavaFile ? ((PsiJavaFile) source).getImportList() : null;
            if (imports == null) {
                return imported;
            }
            for (PsiImportStaticStatement statement : imports.getImportStaticStatements()) {
                PsiClass target = statement.resolveTargetClass();
                if (target != null && target.getQualifiedName() != null) {
                    imported.add(target.getQualifiedName() + "." + (statement.isOnDemand() ? "*" : statement.getReferenceName()));
                }
            }
            return imported;
        });
    }

    static void apply(final Project project, final ProducedStyle.Regions produced, final Set<String> sourceImports) {
        if (sourceImports.isEmpty()) {
            return;
        }
        PsiDocumentManager documents = PsiDocumentManager.getInstance(project);
        documents.commitAllDocuments();
        for (Map.Entry<Document, List<TextRange>> entry : produced.ranges().entrySet()) {
            PsiFile file = documents.getPsiFile(entry.getKey());
            if (!(file instanceof PsiJavaFile) || !file.isValid()) {
                continue;
            }
            List<SmartPsiElementPointer<PsiElement>> identifiers = ReadAction.compute(() -> candidates(project, file, entry.getValue(), sourceImports));
            for (SmartPsiElementPointer<PsiElement> pointer : identifiers) {
                PsiElement identifier = pointer.getElement();
                if (identifier == null || !ReadAction.compute(() -> AddSingleMemberStaticImportAction.getStaticImportClass(identifier) != null)) {
                    continue;
                }
                OpExecutor.log("inline-static-imports: 'Add static import' for " + identifier.getText() + " at line "
                        + (entry.getKey().getLineNumber(identifier.getTextRange().getStartOffset()) + 1) + " of " + file.getName());
                WriteCommandAction.runWriteCommandAction(project, "Add static import", null,
                        () -> AddSingleMemberStaticImportAction.invoke(file, identifier), file);
                documents.commitAllDocuments();
            }
        }
    }

    private static List<SmartPsiElementPointer<PsiElement>> candidates(final Project project, final PsiFile file,
            final List<TextRange> ranges, final Set<String> sourceImports) {
        List<SmartPsiElementPointer<PsiElement>> result = new ArrayList<>();
        Set<PsiMember> seen = new HashSet<>();
        for (PsiReferenceExpression reference : PsiTreeUtil.findChildrenOfType(file, PsiReferenceExpression.class)) {
            PsiMember member = staticImportedMember(reference, sourceImports);
            if (member == null || !inside(reference.getTextRange(), ranges) || !seen.add(member)) {
                continue;
            }
            boolean outside = false;
            for (PsiReferenceExpression other : PsiTreeUtil.findChildrenOfType(file, PsiReferenceExpression.class)) {
                if (other.getQualifierExpression() != null && member.equals(staticImportedMember(other, sourceImports))
                        && !inside(other.getTextRange(), ranges)) {
                    outside = true;
                }
            }
            if (outside) {
                OpExecutor.log("inline-static-imports: " + reference.getReferenceName() + " in " + file.getName()
                        + " is also referred to qualified outside the op's text; left qualified");
                continue;
            }
            result.add(SmartPointerManager.getInstance(project).createSmartPsiElementPointer(reference.getReferenceNameElement()));
        }
        return result;
    }

    private static PsiMember staticImportedMember(final PsiReferenceExpression reference, final Set<String> sourceImports) {
        if (reference.getQualifierExpression() == null || reference.getReferenceNameElement() == null) {
            return null;
        }
        PsiElement resolved = reference.resolve();
        if (!(resolved instanceof PsiMember) || !((PsiMember) resolved).hasModifierProperty(PsiModifier.STATIC)
                || resolved instanceof PsiClass) {
            return null;
        }
        PsiClass owner = ((PsiMember) resolved).getContainingClass();
        String name = owner == null ? null : owner.getQualifiedName();
        if (name == null || !(sourceImports.contains(name + "." + reference.getReferenceName()) || sourceImports.contains(name + ".*"))) {
            return null;
        }
        return (PsiMember) resolved;
    }

    private static boolean inside(final TextRange own, final List<TextRange> ranges) {
        for (TextRange range : ranges) {
            if (range.contains(own)) {
                return true;
            }
        }
        return false;
    }
}
