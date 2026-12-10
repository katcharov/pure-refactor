package com.mongodb.tools.intellijrefactor.daemon;

import com.intellij.codeInspection.InspectionManager;
import com.intellij.codeInspection.LambdaCanBeMethodReferenceInspection;
import com.intellij.codeInspection.LocalInspectionTool;
import com.intellij.codeInspection.ProblemDescriptor;
import com.intellij.codeInspection.ProblemsHolder;
import com.intellij.codeInspection.RedundantLambdaCodeBlockInspection;
import com.intellij.modcommand.ActionContext;
import com.intellij.modcommand.ModCommand;
import com.intellij.modcommand.ModCommandExecutor;
import com.intellij.modcommand.ModCommandQuickFix;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.RangeMarker;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.TextRange;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElementVisitor;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiJavaFile;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiLambdaExpression;
import com.intellij.psi.PsiReturnStatement;
import com.intellij.psi.SmartPointerManager;
import com.intellij.psi.SmartPsiElementPointer;
import com.intellij.psi.util.PsiTreeUtil;
import com.siyeh.ig.controlflow.UnnecessaryReturnInspection;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// The style of what an op produced (produced-style=inspection-fixes): IntelliJ's own inspection fixes, applied only to
// the lambdas the op created or changed (like the unused-import step, never to code it did not touch): "Statement lambda
// can be replaced with expression lambda" (CodeBlock2Expr, RedundantLambdaCodeBlockInspection, enabled by default; fix
// ReplaceWithExprFix): x -> { return e;} becomes x -> e; "Lambda can be replaced with method reference"
// (Convert2MethodRef, LambdaCanBeMethodReferenceInspection, enabled by default; fix ReplaceWithMethodRefFix), as the
// batch (not on-the-fly) inspection reports it: only where the qualifier is safe and the code style accepts it.
final class ProducedStyle {

    private ProducedStyle() {
    }

    static final class Regions {
        private final Map<Document, List<RangeMarker>> markers = new LinkedHashMap<>();

        void add(final Document document, final int offset, final int length) {
            markers.computeIfAbsent(document, d -> new ArrayList<>()).add(document.createRangeMarker(offset, offset + length));
        }

        Map<Document, List<TextRange>> ranges() {
            Map<Document, List<TextRange>> result = new LinkedHashMap<>();
            for (Map.Entry<Document, List<RangeMarker>> entry : markers.entrySet()) {
                List<TextRange> ranges = new ArrayList<>();
                for (RangeMarker marker : entry.getValue()) {
                    if (marker.isValid()) {
                        ranges.add(TextRange.create(marker.getStartOffset(), marker.getEndOffset()));
                    }
                }
                result.put(entry.getKey(), ranges);
            }
            return result;
        }
    }

    static void apply(final Project project, final Regions regions, final boolean lambdaFixes, final boolean returnFix) {
        PsiDocumentManager documents = PsiDocumentManager.getInstance(project);
        documents.commitAllDocuments();
        List<SmartPsiElementPointer<PsiLambdaExpression>> lambdas = new ArrayList<>();
        List<SmartPsiElementPointer<PsiReturnStatement>> returns = new ArrayList<>();
        ReadAction.run(() -> {
            for (Map.Entry<Document, List<RangeMarker>> entry : regions.markers.entrySet()) {
                PsiFile file = documents.getPsiFile(entry.getKey());
                if (!(file instanceof PsiJavaFile) || !file.isValid()) {
                    continue;
                }
                List<TextRange> ranges = new ArrayList<>();
                for (RangeMarker marker : entry.getValue()) {
                    if (marker.isValid()) {
                        ranges.add(TextRange.create(marker.getStartOffset(), marker.getEndOffset()));
                    }
                }
                if (lambdaFixes) {
                    for (PsiLambdaExpression lambda : PsiTreeUtil.findChildrenOfType(file, PsiLambdaExpression.class)) {
                        if (changedBy(lambda, ranges)) {
                            lambdas.add(SmartPointerManager.getInstance(project).createSmartPsiElementPointer(lambda));
                        }
                    }
                }
                if (returnFix) {
                    for (PsiReturnStatement statement : PsiTreeUtil.findChildrenOfType(file, PsiReturnStatement.class)) {
                        if (statement.getReturnValue() == null && intersects(statement.getTextRange(), ranges)) {
                            returns.add(SmartPointerManager.getInstance(project).createSmartPsiElementPointer(statement));
                        }
                    }
                }
            }
        });
        for (SmartPsiElementPointer<PsiLambdaExpression> pointer : lambdas) {
            applyFix(project, pointer, new RedundantLambdaCodeBlockInspection(), "a lambda");
            applyFix(project, pointer, new LambdaCanBeMethodReferenceInspection(), "a lambda");
        }
        for (SmartPsiElementPointer<PsiReturnStatement> pointer : returns) {
            applyFix(project, pointer, new UnnecessaryReturnInspection(), "a return statement");
        }
    }

    private static boolean intersects(final TextRange own, final List<TextRange> ranges) {
        for (TextRange range : ranges) {
            if (range.isEmpty() ? own.containsOffset(range.getStartOffset()) : own.intersectsStrict(range)) {
                return true;
            }
        }
        return false;
    }

    private static boolean changedBy(final PsiLambdaExpression lambda, final List<TextRange> ranges) {
        TextRange own = lambda.getTextRange();
        for (TextRange range : ranges) {
            if (!(range.isEmpty() ? touches(own, range.getStartOffset()) : own.intersectsStrict(range))) {
                continue;
            }
            boolean insideNested = false;
            for (PsiLambdaExpression nested : PsiTreeUtil.findChildrenOfType(lambda, PsiLambdaExpression.class)) {
                if (nested != lambda && nested.getTextRange().contains(range)) {
                    insideNested = true;
                    break;
                }
            }
            if (!insideNested) {
                return true;
            }
        }
        return false;
    }

    // Whether a deletion at offset changed the lambda at own: with lambda-scope=interior only one strictly inside it (a
    // deletion right before or after a lambda, e.g. of the next argument, leaves it as it was); records made before that
    // setting count its start and end offsets too (TextRange.containsOffset).
    private static boolean touches(final TextRange own, final int offset) {
        return OpModes.lambdaScopeInterior() ? own.getStartOffset() < offset && offset < own.getEndOffset() : own.containsOffset(offset);
    }

    private static void applyFix(final Project project, final SmartPsiElementPointer<? extends PsiElement> pointer,
            final LocalInspectionTool inspection, final String what) {
        Object[] found = ReadAction.compute(() -> {
            PsiElement element = pointer.getElement();
            if (element == null || !element.isValid()) {
                return null;
            }
            ProblemsHolder holder = new ProblemsHolder(InspectionManager.getInstance(project), element.getContainingFile(), false);
            PsiElementVisitor visitor = inspection.buildVisitor(holder, false);
            element.accept(visitor);
            for (ProblemDescriptor descriptor : holder.getResults()) {
                if (descriptor.getFixes() != null && descriptor.getFixes().length > 0
                        && descriptor.getFixes()[0] instanceof ModCommandQuickFix) {
                    ModCommandQuickFix fix = (ModCommandQuickFix) descriptor.getFixes()[0];
                    return new Object[] {ActionContext.from(descriptor), fix.perform(project, descriptor), fix.getFamilyName()};
                }
            }
            return null;
        });
        if (found == null) {
            return;
        }
        ActionContext context = (ActionContext) found[0];
        ModCommand command = (ModCommand) found[1];
        OpExecutor.log("produced style: " + inspection.getShortName() + " '" + found[2] + "' on " + what + " the op changed");
        CommandProcessor.getInstance().executeCommand(project,
                () -> ModCommandExecutor.getInstance().executeInBatch(context, command), String.valueOf(found[2]), null);
        PsiDocumentManager.getInstance(project).commitAllDocuments();
    }
}
