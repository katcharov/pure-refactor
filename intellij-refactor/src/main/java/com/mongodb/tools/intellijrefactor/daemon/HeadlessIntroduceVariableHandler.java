package com.mongodb.tools.intellijrefactor.daemon;

import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiExpression;
import com.intellij.psi.PsiType;
import com.intellij.refactoring.introduceVariable.InputValidator;
import com.intellij.refactoring.introduceVariable.IntroduceVariableBase;
import com.intellij.refactoring.introduceVariable.IntroduceVariableHandler;
import com.intellij.refactoring.introduceVariable.IntroduceVariableSettings;
import com.intellij.refactoring.ui.TypeSelectorManagerImpl;
import com.intellij.util.containers.MultiMap;

import java.util.TreeSet;

// IntelliJ's own Introduce Variable with its three human-facing hooks replaced and nothing else: getSettings answers the
// dialog with the op's name, "this occurrence only" and the type the dialog would pre-select (getDefaultType()),
// everything else (notably isDeclareFinal()) delegated to the platform's dialog-free defaults; showErrorMessage and
// reportConflicts record the platform's wording instead of showing it, so a refusal fails loudly.
final class HeadlessIntroduceVariableHandler extends IntroduceVariableHandler {

    private final String name;
    private String failure;

    HeadlessIntroduceVariableHandler(final String name) {
        this.name = name;
    }

    String failure() {
        return failure;
    }

    @Override
    public IntroduceVariableSettings getSettings(final Project project, final Editor editor, final PsiExpression expr,
            final PsiExpression[] occurrences, final TypeSelectorManagerImpl typeSelectorManager, final boolean declareFinalIfAll,
            final boolean anyAssignmentLHS, final InputValidator validator, final PsiElement anchor,
            final JavaReplaceChoice replaceChoice) {
        // A non-null choice is the platform's own seam into the dialog-free defaults.
        IntroduceVariableSettings defaults = super.getSettings(project, editor, expr, occurrences, typeSelectorManager,
                declareFinalIfAll, anyAssignmentLHS, validator, anchor, IntroduceVariableBase.JavaReplaceChoice.NO);
        PsiType type = typeSelectorManager.getDefaultType();
        IntroduceVariableSettings settings = new IntroduceVariableSettings() {
            private Boolean ok;

            @Override
            public String getEnteredName() {
                return name;
            }

            @Override
            public boolean isReplaceAllOccurrences() {
                return false;
            }

            @Override
            public boolean isDeclareFinal() {
                return defaults.isDeclareFinal();
            }

            @Override
            public boolean isDeclareVarType() {
                return defaults.isDeclareVarType();
            }

            @Override
            public boolean isReplaceLValues() {
                return defaults.isReplaceLValues();
            }

            @Override
            public PsiType getSelectedType() {
                return type;
            }

            @Override
            public boolean isOK() {
                // The dialog is the only thing that would have run the validator (name collisions).
                if (ok == null) {
                    ok = validator == null || validator.isOK(this);
                }
                return ok;
            }
        };
        return settings;
    }

    @Override
    protected void showErrorMessage(final Project project, final Editor editor, final String message) {
        failure = failure == null ? message : failure + "; " + message;
    }

    @Override
    protected boolean reportConflicts(final MultiMap<PsiElement, String> conflicts, final Project project,
            final IntroduceVariableSettings settings) {
        String message = "conflicts: " + String.join("; ", new TreeSet<>(conflicts.values()));
        failure = failure == null ? message : failure + "; " + message;
        return false;
    }
}
