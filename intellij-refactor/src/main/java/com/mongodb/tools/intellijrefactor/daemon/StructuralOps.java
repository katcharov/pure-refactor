package com.mongodb.tools.intellijrefactor.daemon;

import com.intellij.modcommand.ActionContext;
import com.intellij.modcommand.ModChooseAction;
import com.intellij.modcommand.ModCommand;
import com.intellij.modcommand.ModCommandAction;
import com.intellij.modcommand.ModCommandExecutor;
import com.intellij.modcommand.ModDisplayMessage;
import com.intellij.modcommand.ModShowConflicts;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Ref;
import com.intellij.openapi.util.TextRange;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiEnumConstant;
import com.intellij.psi.PsiExpression;
import com.intellij.psi.PsiField;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiImportStatementBase;
import com.intellij.psi.PsiJavaFile;
import com.intellij.psi.PsiLocalVariable;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiMethodCallExpression;
import com.intellij.psi.PsiMethodReferenceExpression;
import com.intellij.psi.PsiNameIdentifierOwner;
import com.intellij.psi.PsiParameter;
import com.intellij.psi.PsiReference;
import com.intellij.psi.PsiReferenceExpression;
import com.intellij.psi.codeStyle.JavaCodeStyleManager;
import com.intellij.psi.search.searches.ReferencesSearch;
import com.intellij.psi.util.PsiUtil;
import com.intellij.refactoring.ConflictsDialogBase;
import com.intellij.refactoring.RefactoringBundle;
import com.intellij.refactoring.changeSignature.ChangeSignatureProcessor;
import com.intellij.refactoring.changeSignature.ParameterInfoImpl;
import com.intellij.refactoring.inline.InlineConstantFieldProcessor;
import com.intellij.refactoring.inline.InlineLocalHandler;
import com.intellij.refactoring.util.InlineUtil;
import com.intellij.usageView.UsageInfo;
import com.intellij.util.VisibilityUtil;
import com.intellij.util.containers.MultiMap;
import com.siyeh.ig.psiutils.VariableAccessUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The ops that rewrite declarations and their uses: inline_variable, change_signature (reorder only), inline_method
 * and inline_field.
 */
public final class StructuralOps {

    private StructuralOps() {
    }

    /**
     * Inline Variable on the local whose name the range spans, via InlineLocalHandler.doInline in CHECK_CONFLICTS
     * mode; the resulting ModCommand is executed in batch.
     */
    public static void inlineVariable(final Project project, final PsiFile file, final TextRange range) {
        PsiReferenceExpression usage = ReadAction.compute(() -> LocalCleanupOps.localReferenceAt(file, range));
        if (usage != null) {
            // The range names one read of the local: Inline Variable's "This reference only".
            LocalCleanupOps.inlineOneUsage(project, file, usage);
            return;
        }
        PsiNameIdentifierOwner owner = OpExecutor.nameIdentifierOwnerAt(file, range);
        if (!(owner instanceof PsiLocalVariable)) {
            throw new DaemonException("RANGE_NOT_RESOLVED", "'" + owner.getName() + "' at " + range + " is not a local variable");
        }
        PsiLocalVariable local = (PsiLocalVariable) owner;
        if (local.getInitializer() == null) {
            throw new DaemonException("REFACTORING_FAILED", "local '" + local.getName() + "' has no initializer");
        }
        for (PsiReferenceExpression reference : VariableAccessUtils.getVariableReferences(local)) {
            if (PsiUtil.isAccessedForWriting(reference)) {
                throw new DaemonException("REFACTORING_FAILED", "local '" + local.getName() + "' is written after its declaration");
            }
        }
        Set<String> redundantBefore = redundantImports(project, file);
        Editor editor = EditorFactory.getInstance().createEditor(OpExecutor.documentOf(project, file), project);
        try {
            ActionContext context = ActionContext.from(editor, file).withElement(local);
            ModCommand asked = ReadAction.compute(() ->
                    InlineLocalHandler.doInline(context, local, null, InlineLocalHandler.InlineMode.CHECK_CONFLICTS));
            ModCommand aliasInline = ReadAction.compute(() -> aliasChoice(context, local, asked));
            ModCommand command = aliasInline != null ? aliasInline : asked;
            for (ModCommand part : command.unpack()) {
                if (part instanceof ModChooseAction) {
                    ModChooseAction chooser = (ModChooseAction) part;
                    List<String> options = new ArrayList<>();
                    for (ModCommandAction action : chooser.actions()) {
                        options.add("'" + action.getFamilyName() + "'");
                    }
                    throw new DaemonException("REFACTORING_CONFLICT", "Inline Variable '" + local.getName()
                            + "' would need a decision: IntelliJ asks '" + chooser.title() + "' with the options " + String.join(", ", options));
                }
                if (part instanceof ModShowConflicts) {
                    throw new DaemonException("REFACTORING_CONFLICT", "Inline Variable '" + local.getName()
                            + "' would need a decision: " + part);
                }
                if (part instanceof ModDisplayMessage
                        && ((ModDisplayMessage) part).kind() == ModDisplayMessage.MessageKind.ERROR) {
                    throw new DaemonException("REFACTORING_FAILED", "Inline Variable '" + local.getName() + "': "
                            + ((ModDisplayMessage) part).messageText());
                }
            }
            ModCommandExecutor.BatchExecutionResult[] result = new ModCommandExecutor.BatchExecutionResult[1];
            CommandProcessor.getInstance().executeCommand(project,
                    () -> result[0] = ModCommandExecutor.getInstance().executeInBatch(context, command),
                    "Inline Variable", null);
            if (result[0] != ModCommandExecutor.Result.SUCCESS) {
                throw new DaemonException("REFACTORING_FAILED", "Inline Variable '" + local.getName() + "' did not apply: "
                        + result[0].getMessage());
            }
        } finally {
            EditorFactory.getInstance().releaseEditor(editor);
        }
        deleteNewlyRedundantImports(project, file, redundantBefore);
    }

    // The one chooser Inline Variable shows that this op answers: for an alias (OperationContext a = b; where b is a
    // local or parameter of the same type and a is effectively final) IntelliJ's InlineLocalHandler.createRenameChooser
    // offers two steps, in this order, and the editor's intention popup preselects the first
    // (IntentionListStep.getDefaultOptionIndex() == 0, the order ModChooseAction keeps): "Keep 'b' name"
    // (INLINE_ALL_KEEP_OLD_NAME: every use of a becomes b, a is deleted) and "Keep 'a' name"
    // (INLINE_ALL_RENAME_INITIALIZER: the declaration of a is deleted and b, with all its uses, is renamed to a).
    private static ModCommand aliasChoice(final ActionContext context, final PsiLocalVariable local, final ModCommand command) {
        if (!(command instanceof ModChooseAction) || local.getInitializer() == null) {
            return null;
        }
        List<? extends ModCommandAction> actions = ((ModChooseAction) command).actions();
        if (actions.size() != 2) {
            return null;
        }
        PsiExpression initializer = PsiUtil.skipParenthesizedExprDown(local.getInitializer());
        if (initializer == null) {
            return null;
        }
        String keepInitializerName = RefactoringBundle.message("inline.popup.all.keep.name", initializer.getText());
        String keepLocalName = RefactoringBundle.message("inline.popup.all.keep.name", local.getName());
        if (!actions.get(0).getFamilyName().equals(keepInitializerName) || !actions.get(1).getFamilyName().equals(keepLocalName)) {
            return null;
        }
        return actions.get(0).perform(context);
    }

    // IntelliJ's findRedundantImports, which returns null (not an empty collection) when there are none.
    private static java.util.Collection<PsiImportStatementBase> redundantStatements(final Project project, final PsiJavaFile file) {
        java.util.Collection<PsiImportStatementBase> found = JavaCodeStyleManager.getInstance(project).findRedundantImports(file);
        return found == null ? List.of() : found;
    }

    // The op's legacy import handling (ImportCleanup.opMadeUnusedOnly): the imports unused before the op.
    static Set<String> redundantImports(final Project project, final PsiFile file) {
        Set<String> result = new LinkedHashSet<>();
        if (!ImportCleanup.opMadeUnusedOnly()) {
            return result;
        }
        PsiDocumentManager.getInstance(project).commitAllDocuments();
        if (file instanceof PsiJavaFile) {
            for (PsiImportStatementBase statement : redundantStatements(project, (PsiJavaFile) file)) {
                result.add(statement.getText());
            }
        }
        return result;
    }

    static void deleteNewlyRedundantImports(final Project project, final PsiFile file, final Set<String> redundantBefore) {
        if (!ImportCleanup.opMadeUnusedOnly()) {
            return;
        }
        PsiDocumentManager.getInstance(project).commitAllDocuments();
        if (!(file instanceof PsiJavaFile)) {
            return;
        }
        List<PsiImportStatementBase> toDelete = new ArrayList<>();
        for (PsiImportStatementBase statement : redundantStatements(project, (PsiJavaFile) file)) {
            if (!redundantBefore.contains(statement.getText())) {
                toDelete.add(statement);
            }
        }
        if (toDelete.isEmpty()) {
            return;
        }
        WriteCommandAction.runWriteCommandAction(project, "Delete Imports Made Unused", null, () -> {
            for (PsiImportStatementBase statement : toDelete) {
                OpExecutor.log("deleting import made redundant by the op: " + statement.getText());
                statement.delete();
            }
        });
        PsiDocumentManager.getInstance(project).commitAllDocuments();
    }

    /**
     * Change Signature restricted to a permutation of the existing parameters (order = every current parameter name,
     * in the new order).
     */
    public static void changeSignature(final Project project, final PsiFile file, final TextRange range, final List<String> order) {
        PsiNameIdentifierOwner owner = OpExecutor.nameIdentifierOwnerAt(file, range);
        if (!(owner instanceof PsiMethod)) {
            throw new DaemonException("RANGE_NOT_RESOLVED", "'" + owner.getName() + "' at " + range + " is not a method");
        }
        PsiMethod method = (PsiMethod) owner;
        if (method.findSuperMethods().length > 0) {
            throw new DaemonException("REFACTORING_FAILED", "'" + method.getName() + "' overrides or implements another method; "
                    + "target the base method");
        }
        ApiGuard.refuseHierarchy(project, method);
        PsiParameter[] parameters = method.getParameterList().getParameters();
        if (order.size() != parameters.length || new LinkedHashSet<>(order).size() != order.size()) {
            throw new DaemonException("BAD_REQUEST", "order must name every parameter of '" + method.getName() + "' exactly once");
        }
        ParameterInfoImpl[] infos = new ParameterInfoImpl[parameters.length];
        for (int i = 0; i < order.size(); i++) {
            int oldIndex = -1;
            for (int j = 0; j < parameters.length; j++) {
                if (parameters[j].getName().equals(order.get(i))) {
                    oldIndex = j;
                }
            }
            if (oldIndex < 0) {
                throw new DaemonException("BAD_REQUEST", "'" + method.getName() + "' has no parameter '" + order.get(i) + "'");
            }
            infos[i] = ParameterInfoImpl.create(oldIndex).withName(parameters[oldIndex].getName())
                    .withType(parameters[oldIndex].getType());
        }
        ForeignUsages.guardRewrite(project, "method '" + method.getName() + "'", List.of(method));
        String what = "change signature of '" + method.getName() + "'";
        ChangeSignatureProcessor processor = refusingChangeSignature(what, project, method, infos, List.of(method));
        processor.setPreviewUsages(false);
        OpExecutor.runCapturingConflicts(project, what, processor::run);
    }

    // Change Signature of method to exactly infos, keeping its visibility, name and return type, with its conflicts a
    // refusal (OpExecutor.refuseConflicts): without a prepare-successful callback,
    // ChangeSignatureProcessor.preprocessUsages skips its conflicts check entirely.
    static ChangeSignatureProcessor refusingChangeSignature(final String what, final Project project, final PsiMethod method,
            final ParameterInfoImpl[] infos, final List<PsiMethod> changedMethods) {
        ChangeSignatureProcessor processor = new ChangeSignatureProcessor(project, method, false,
                VisibilityUtil.getVisibilityModifier(method.getModifierList()), method.getName(), method.getReturnType(), infos) {
            @Override
            protected ConflictsDialogBase prepareConflictsDialog(final MultiMap<PsiElement, String> conflicts, final UsageInfo[] usages) {
                return OpExecutor.refuseConflicts(what, conflicts);
            }

            /**
             * Every usage outside Java IntelliJ found must have a rewrite among the processors' usages (the Groovy
             * plugin's).
             */
            @Override
            protected boolean preprocessUsages(final Ref<UsageInfo[]> refUsages) {
                boolean proceed = super.preprocessUsages(refUsages);
                if (proceed) {
                    ForeignUsages.requireCoveredByUsages(project, what, changedMethods, refUsages.get());
                    if (OpModes.groovyInfo()) {
                        refUsages.set(ForeignUsages.withoutPossibleGroovyUsages(refUsages.get()));
                    }
                }
                return proceed;
            }
        };
        processor.setPrepareSuccessfulSwingThreadCallback(OpExecutor.NO_DIALOG_TO_CLOSE);
        return processor;
    }

    /**
     * Inline Method on the method whose name the range spans: in its declaration, every usage and the method deleted;
     * in a call (foo(...)'s foo) or a method reference (Type::foo's foo), that usage only and the method kept (the
     * dialog's "Inline this only").
     */
    public static void inlineMethod(final Project project, final PsiFile file, final TextRange range, final boolean keepDeclaration) {
        PsiElement leaf = file.findElementAt(range.getStartOffset());
        if (leaf != null && leaf.getTextRange().equals(range) && leaf.getParent() instanceof PsiReferenceExpression
                && (leaf.getParent().getParent() instanceof PsiMethodCallExpression || leaf.getParent() instanceof PsiMethodReferenceExpression)
                && ((PsiReferenceExpression) leaf.getParent()).getReferenceNameElement() == leaf) {
            if (keepDeclaration) {
                throw new DaemonException("BAD_REQUEST", "keepDeclaration applies to the method's declaration, not to one call");
            }
            inlineOneCall(project, (PsiReferenceExpression) leaf.getParent());
            return;
        }
        PsiNameIdentifierOwner owner = OpExecutor.nameIdentifierOwnerAt(file, range);
        if (!(owner instanceof PsiMethod)) {
            throw new DaemonException("RANGE_NOT_RESOLVED", "'" + owner.getName() + "' at " + range + " is not a method");
        }
        PsiMethod method = (PsiMethod) owner;
        if (method.getBody() == null) {
            throw new DaemonException("REFACTORING_FAILED", "'" + method.getName() + "' has no body to inline");
        }
        if (!keepDeclaration) {
            ApiGuard.refuse(project, method);
            ForeignUsages.refuseIfAny(project, "method '" + method.getName() + "'", List.of(method));
        }
        LoggingInlineMethodProcessor processor = new LoggingInlineMethodProcessor(project, method, keepDeclaration);
        processor.setPreviewUsages(false);
        OpExecutor.runCapturingConflicts(project, "inline method '" + method.getName() + "'", processor::run);
    }
    private static void inlineOneCall(final Project project, final PsiReferenceExpression reference) {
        PsiElement resolved = ReadAction.compute(reference::resolve);
        if (!(resolved instanceof PsiMethod) || ((PsiMethod) resolved).getBody() == null) {
            throw new DaemonException("REFACTORING_FAILED", "'" + reference.getText() + "' does not resolve to a method with a body");
        }
        PsiMethod method = (PsiMethod) resolved;
        LoggingInlineMethodProcessor processor = new LoggingInlineMethodProcessor(project, method, reference);
        processor.setPreviewUsages(false);
        OpExecutor.runCapturingConflicts(project, "inline method '" + method.getName() + "' at this call", processor::run);
    }

    /**
     * Inline Field/Constant (InlineConstantFieldProcessor: every usage inlined, the field deleted) on the field whose
     * name the range spans.
     */
    public static void inlineField(final Project project, final PsiFile file, final TextRange range) {
        PsiNameIdentifierOwner owner = OpExecutor.nameIdentifierOwnerAt(file, range);
        if (!(owner instanceof PsiField)) {
            throw new DaemonException("RANGE_NOT_RESOLVED", "'" + owner.getName() + "' at " + range + " is not a field");
        }
        PsiField field = (PsiField) owner;
        if (field instanceof PsiEnumConstant) {
            throw new DaemonException("REFACTORING_FAILED", "Inline Field is not supported for enum constants");
        }
        ApiGuard.refuse(project, field);
        if (!field.hasInitializer()) {
            throw new DaemonException("REFACTORING_FAILED", "field '" + field.getName() + "' has no initializer");
        }
        Map<PsiFile, Set<String>> redundantBefore = new LinkedHashMap<>();
        ReadAction.run(() -> {
            List<PsiReference> references = new ArrayList<>(ReferencesSearch.search(field).findAll());
            if (references.isEmpty()) {
                throw new DaemonException("REFACTORING_FAILED", "field '" + field.getName() + "' is never used");
            }
            for (PsiReference reference : references) {
                PsiElement element = reference.getElement();
                if (OpModes.groovyInfo() && ForeignUsages.isGroovy(element.getContainingFile())) {
                    continue;
                }
                if (!(element instanceof PsiExpression) || PsiUtil.isAccessedForWriting((PsiExpression) element)) {
                    throw new DaemonException("REFACTORING_FAILED", "field '" + field.getName() + "' is written (or used in a "
                            + "non-expression position) at " + element.getContainingFile().getName() + ": " + element.getParent().getText());
                }
                if (element.getContainingFile() instanceof PsiJavaFile) {
                    redundantBefore.put(element.getContainingFile(), null);
                }
            }
            MultiMap<PsiElement, String> conflicts = new MultiMap<>();
            InlineUtil.checkChangedBeforeLastAccessConflicts(conflicts, field.getInitializer(), field);
            if (!conflicts.isEmpty()) {
                throw new DaemonException("REFACTORING_CONFLICT", "Inline Field '" + field.getName() + "' found conflicts and "
                        + "refused to proceed: " + String.join("; ", conflicts.values()));
            }
        });
        redundantBefore.put(file, null);
        for (PsiFile watched : redundantBefore.keySet()) {
            redundantBefore.put(watched, redundantImports(project, watched));
        }
        ForeignUsages.refuseIfAny(project, "field '" + field.getName() + "'", List.of(field));
        String what = "inline field '" + field.getName() + "'";
        InlineConstantFieldProcessor processor = new InlineConstantFieldProcessor(field, project, null, false, false, false, true) {
            @Override
            protected boolean showConflicts(final MultiMap<PsiElement, String> conflicts, final UsageInfo[] usages) {
                return super.showConflicts(OpExecutor.withoutUnInlinableUsages(conflicts, false), usages);
            }

            @Override
            protected ConflictsDialogBase prepareConflictsDialog(final MultiMap<PsiElement, String> conflicts, final UsageInfo[] usages) {
                return OpExecutor.refuseConflicts(what, conflicts);
            }
        };
        processor.setPrepareSuccessfulSwingThreadCallback(OpExecutor.NO_DIALOG_TO_CLOSE);
        processor.setPreviewUsages(false);
        com.intellij.openapi.Disposable scope = com.intellij.openapi.util.Disposer.newDisposable();
        try {
            OpExecutor.withoutImportOptimizer(scope);
            OpExecutor.runCapturingConflicts(project, what, processor::run);
        } finally {
            com.intellij.openapi.util.Disposer.dispose(scope);
        }
        for (Map.Entry<PsiFile, Set<String>> entry : redundantBefore.entrySet()) {
            if (entry.getKey().isValid()) {
                deleteNewlyRedundantImports(project, entry.getKey(), entry.getValue());
            }
        }
    }
}
