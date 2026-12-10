package com.mongodb.tools.intellijrefactor.daemon;

import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiImportStatementBase;
import com.intellij.psi.PsiJavaFile;
import com.intellij.psi.codeStyle.JavaCodeStyleManager;
import com.mongodb.tools.intellijrefactor.ProjectSettings;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

// What happens to imports after an op, by the importCleanup setting (imports= in the record): unused-in-changed-files
// (every new record): after the op, in every Java file whose document the op actually changed, every import IntelliJ
// finds unused (JavaCodeStyleManager.findRedundantImports, what its unused-import inspection reports) is deleted,
// imports that were unused before the op included.
final class ImportCleanup {

    private static volatile boolean opMadeUnusedOnly;

    private ImportCleanup() {
    }

    static void begin(final String setting) {
        opMadeUnusedOnly = ProjectSettings.IMPORTS_OP_MADE_UNUSED.equals(setting);
    }

    // Whether the op that is running deletes only the imports it made unused (the records made before the setting).
    static boolean opMadeUnusedOnly() {
        return opMadeUnusedOnly;
    }

    static void deleteEveryUnusedImport(final Project project, final Collection<Document> changed) {
        PsiDocumentManager documents = PsiDocumentManager.getInstance(project);
        documents.commitAllDocuments();
        List<PsiImportStatementBase> unused = new ArrayList<>();
        for (Document document : changed) {
            PsiFile file = documents.getPsiFile(document);
            if (file instanceof PsiJavaFile && file.isValid()) {
                Collection<PsiImportStatementBase> found = JavaCodeStyleManager.getInstance(project).findRedundantImports((PsiJavaFile) file);
                if (found != null) {
                    unused.addAll(found);
                }
            }
        }
        if (unused.isEmpty()) {
            return;
        }
        WriteCommandAction.runWriteCommandAction(project, "Delete Unused Imports", null, () -> {
            for (PsiImportStatementBase statement : unused) {
                OpExecutor.log("deleting the unused import " + statement.getText() + " of " + statement.getContainingFile().getName());
                statement.delete();
            }
        });
        documents.commitAllDocuments();
    }
}
