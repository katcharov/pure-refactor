package com.mongodb.tools.intellijrefactor.daemon;

import com.intellij.codeInsight.daemon.impl.quickfix.SimplifyBooleanExpressionFix;
import com.intellij.codeInspection.InspectionManager;
import com.intellij.codeInspection.ProblemDescriptor;
import com.intellij.codeInspection.ProblemsHolder;
import com.intellij.codeInspection.QuickFix;
import com.intellij.codeInspection.dataFlow.CommonDataflow;
import com.intellij.java.JavaBundle;
import com.intellij.modcommand.ActionContext;
import com.intellij.modcommand.ModCommand;
import com.intellij.modcommand.ModCommandExecutor;
import com.intellij.modcommand.ModCommandQuickFix;
import com.intellij.modcommand.Presentation;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.TextRange;
import com.intellij.psi.JavaTokenType;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiAssignmentExpression;
import com.intellij.psi.PsiConditionalExpression;
import com.intellij.psi.PsiDoWhileStatement;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiElementVisitor;
import com.intellij.psi.PsiEnumConstant;
import com.intellij.psi.PsiExpression;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiForStatement;
import com.intellij.psi.PsiIfStatement;
import com.intellij.psi.PsiJavaToken;
import com.intellij.psi.PsiKeyword;
import com.intellij.psi.PsiLiteralExpression;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiMethodCallExpression;
import com.intellij.psi.PsiParenthesizedExpression;
import com.intellij.psi.PsiPolyadicExpression;
import com.intellij.psi.PsiPrefixExpression;
import com.intellij.psi.PsiReferenceExpression;
import com.intellij.psi.PsiArrayType;
import com.intellij.psi.PsiClassType;
import com.intellij.psi.PsiTypeCastExpression;
import com.intellij.psi.PsiTypeElement;
import com.intellij.psi.PsiTypes;
import com.intellij.psi.PsiWhileStatement;
import com.intellij.psi.SmartPointerManager;
import com.intellij.psi.SmartPsiElementPointer;
import com.intellij.psi.tree.IElementType;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.psi.util.PsiUtil;
import com.intellij.util.IncorrectOperationException;
import com.siyeh.InspectionGadgetsBundle;
import com.siyeh.ig.controlflow.PointlessBooleanExpressionInspection;
import com.siyeh.ig.psiutils.BoolUtils;
import com.siyeh.ig.psiutils.ExpressionUtils;
import com.siyeh.ig.psiutils.MethodCallUtils;
import com.siyeh.ig.psiutils.SideEffectChecker;

/**
 * simplify_literal_condition: IntelliJ's own quick fixes applied to a condition whose value the allowed literals
 * decide.
 */
public final class ConditionOps {

    private ConditionOps() {
    }

    public static void simplifyLiteralCondition(final Project project, final PsiFile file, final TextRange range) {
        PsiExpression selected = selectedExpression(file, range);
        Boolean decided = literalValue(selected);
        if (decided == null) {
            throw new DaemonException("REFACTORING_FAILED", "'" + selected.getText() + "' has no value that the allowed literals alone "
                    + "decide (true/false, null == null / null != null, == / != between constants of one enum, "
                    + "Objects.equals(null, null), with !, &&, ||, parentheses); for a neutral literal such as the 'true' "
                    + "of 'x && true', point at the literal");
        }
        Object computed = CommonDataflow.computeValue(selected);
        if (computed instanceof Boolean && !computed.equals(decided)) {
            throw new DaemonException("REFACTORING_FAILED", "IntelliJ's data flow gives '" + selected.getText() + "' the value "
                    + computed + ", not " + decided);
        }
        PsiExpression decidedTop = widenWhileDecided(selected);
        java.util.Set<String> redundantBefore = StructuralOps.redundantImports(project, file);
        if (isLiteralBuilt(decidedTop) || (isLiteralBuilt(selected) && dropsNoEvaluatedOperand(selected, decided)
                && onlyDropsSideEffectFreeOperands(selected, decided))) {
            simplifyBooleanExpression(selected, decided);
        } else {
            simplifyPointlessBooleanExpression(project, file, decidedTop, decided);
        }
        // The quick fixes run no refactoring helper (no import optimizer); a record made before ImportCleanup replays
        // this.
        StructuralOps.deleteNewlyRedundantImports(project, file, redundantBefore);
    }

    private static void simplifyBooleanExpression(final PsiExpression constant, final boolean value) {
        Project project = constant.getProject();
        if (!(CommonDataflow.computeValue(constant) instanceof Boolean)) {
            throw new DaemonException("REFACTORING_FAILED", "IntelliJ's data flow gives no constant boolean value for '"
                    + constant.getText() + "'");
        }
        PsiElement parent = PsiUtil.skipParenthesizedExprUp(constant.getParent());
        if (value && (parent instanceof PsiWhileStatement || parent instanceof PsiDoWhileStatement)) {
            throw new DaemonException("REFACTORING_FAILED", "'" + parent.getText().split("\\R")[0] + "...' loops on a true "
                    + "condition; there is nothing to simplify");
        }
        SimplifyBooleanExpressionFix fix = pureSimplifyFix(constant, value);
        try {
            WriteCommandAction.runWriteCommandAction(project, "Simplify Boolean Expression", null, () -> fix.invoke(constant));
        } catch (IncorrectOperationException e) {
            throw new DaemonException("REFACTORING_FAILED", "Simplify failed: " + e.getMessage());
        }
    }

    // IntelliJ's SimplifyBooleanExpressionFix for constant, refused when IntelliJ itself would not offer it as a pure
    // simplification.
    private static SimplifyBooleanExpressionFix pureSimplifyFix(final PsiExpression constant, final boolean value) {
        SimplifyBooleanExpressionFix fix = new SimplifyBooleanExpressionFix(constant, value);
        TextRange range = constant.getTextRange();
        Presentation presentation = ReadAction.compute(() -> fix.getPresentation(
                new ActionContext(constant.getProject(), constant.getContainingFile(), range.getStartOffset(), range, constant)));
        if (presentation == null) {
            throw new DaemonException("REFACTORING_FAILED", "IntelliJ's '" + SimplifyBooleanExpressionFix.getFamilyNameText()
                    + "' fix is not available for '" + constant.getText() + "' here (its isAvailable is false: e.g. the "
                    + "simplification would break compilation, or it would leave the null branch of a ?: where IntelliJ's "
                    + "NullabilityProblemKind sees a nullability problem, such as an argument to a parameter not annotated "
                    + "@Nullable)");
        }
        String mayChangeSemantics = JavaBundle.message("quickfix.text.suffix.may.change.semantics");
        if (presentation.name().endsWith(mayChangeSemantics)) {
            throw new DaemonException("REFACTORING_FAILED", "IntelliJ's fix is '" + presentation.name() + "': it warns that "
                    + "the simplification may change behaviour (an operand's side effects cannot be kept as statements here)");
        }
        return fix;
    }

    private static void simplifyPointlessBooleanExpression(final Project project, final PsiFile file, final PsiExpression decidedTop,
            final boolean decided) {
        PsiExpression target = PsiUtil.skipParenthesizedExprDown(decidedTop);
        requireEvaluableByTheInspection(target);
        PsiExpression topLevel = ExpressionUtils.getTopLevelExpression(target);
        ProblemsHolder holder = new ProblemsHolder(InspectionManager.getInstance(project), file, false);
        PsiElementVisitor visitor = new PointlessBooleanExpressionInspection().buildVisitor(holder, false);
        PsiTreeUtil.processElements(topLevel, element -> {
            element.accept(visitor);
            return true;
        });
        ProblemDescriptor chosen = null;
        for (ProblemDescriptor descriptor : holder.getResults()) {
            PsiElement reported = descriptor.getPsiElement();
            if (reported != null && PsiTreeUtil.isAncestor(reported, target, false)) {
                chosen = descriptor;
            }
        }
        if (chosen == null || !(chosen.getPsiElement() instanceof PsiExpression)) {
            // What the editor's other fix for the same condition would say: refuses with its "(may change semantics)"
            // title.
            pureSimplifyFix(decidedTop, decided);
            throw new DaemonException("REFACTORING_FAILED", "IntelliJ's 'Pointless boolean expression' inspection offers no "
                    + "simplification of '" + decidedTop.getText() + "' (for example, an operand's side effects cannot be kept "
                    + "as statements here)");
        }
        PsiExpression reported = (PsiExpression) chosen.getPsiElement();
        requireConstantsAreAllowedLiterals(reported);
        QuickFix<?>[] fixes = chosen.getFixes();
        if (fixes == null || fixes.length != 1 || !(fixes[0] instanceof ModCommandQuickFix)) {
            throw new DaemonException("REFACTORING_FAILED", "unexpected quick fixes for '" + reported.getText() + "'");
        }
        ModCommandQuickFix fix = (ModCommandQuickFix) fixes[0];
        requirePureNamed(fix.getName());
        PsiElement statementOrExpression = PsiUtil.skipParenthesizedExprUp(reported.getParent());
        boolean isCondition = statementOrExpression != null && conditionOf(statementOrExpression) != null
                && PsiUtil.skipParenthesizedExprDown(conditionOf(statementOrExpression)) == reported;
        SmartPsiElementPointer<PsiElement> parentPointer = statementOrExpression == null ? null
                : SmartPointerManager.getInstance(project).createSmartPsiElementPointer(statementOrExpression);
        ProblemDescriptor descriptor = chosen;
        ModCommand command = ReadAction.compute(() -> fix.perform(project, descriptor));
        ModCommandExecutor.BatchExecutionResult[] result = new ModCommandExecutor.BatchExecutionResult[1];
        CommandProcessor.getInstance().executeCommand(project,
                () -> result[0] = ModCommandExecutor.getInstance().executeInBatch(ActionContext.from(descriptor), command),
                fix.getName(), null);
        if (result[0] != ModCommandExecutor.Result.SUCCESS) {
            throw new DaemonException("REFACTORING_FAILED", "'" + fix.getName() + "' did not apply: " + result[0].getMessage());
        }
        PsiDocumentManager.getInstance(project).commitAllDocuments();
        if (!isCondition || parentPointer == null) {
            return;
        }
        PsiElement parent = parentPointer.getElement();
        PsiExpression condition = parent == null ? null : conditionOf(parent);
        PsiExpression literal = PsiUtil.skipParenthesizedExprDown(condition);
        if (!(literal instanceof PsiLiteralExpression) || !PsiTypes.booleanType().equals(literal.getType())) {
            return;
        }
        boolean value = Boolean.parseBoolean(literal.getText());
        if (value && (parent instanceof PsiWhileStatement || parent instanceof PsiDoWhileStatement)) {
            return;
        }
        simplifyBooleanExpression(condition, value);
    }

    // The inspection's fix has exactly two titles (its getName): "Simplify" (InspectionGadgetsBundle
    // constant.conditional.expression.simplify.quickfix) and "Extract side effects and simplify"
    // (...quickfix.sideEffect); where it cannot keep an operand's side effects it reports nothing.
    private static void requirePureNamed(final String name) {
        if (!name.equals(InspectionGadgetsBundle.message("constant.conditional.expression.simplify.quickfix"))
                && !name.equals(InspectionGadgetsBundle.message("constant.conditional.expression.simplify.quickfix.sideEffect"))) {
            throw new DaemonException("REFACTORING_FAILED", "IntelliJ's fix is '" + name + "', not one of the titles this op "
                    + "accepts as behaviour-preserving");
        }
    }

    private static PsiExpression conditionOf(final PsiElement element) {
        if (element instanceof PsiIfStatement) {
            return ((PsiIfStatement) element).getCondition();
        }
        if (element instanceof PsiWhileStatement) {
            return ((PsiWhileStatement) element).getCondition();
        }
        if (element instanceof PsiDoWhileStatement) {
            return ((PsiDoWhileStatement) element).getCondition();
        }
        if (element instanceof PsiForStatement) {
            return ((PsiForStatement) element).getCondition();
        }
        if (element instanceof PsiConditionalExpression) {
            return ((PsiConditionalExpression) element).getCondition();
        }
        return null;
    }

    // The inspection evaluates only plain boolean constants: a null == null, an enum comparison or an
    // Objects.equals(null, null) among other operands would be left to look like any other operand.
    private static void requireEvaluableByTheInspection(final PsiExpression expression) {
        PsiExpression e = PsiUtil.skipParenthesizedExprDown(expression);
        if (e instanceof PsiPrefixExpression && ((PsiPrefixExpression) e).getOperand() != null) {
            requireEvaluableByTheInspection(((PsiPrefixExpression) e).getOperand());
        } else if (e instanceof PsiPolyadicExpression && isAndOr((PsiPolyadicExpression) e)) {
            for (PsiExpression operand : ((PsiPolyadicExpression) e).getOperands()) {
                requireEvaluableByTheInspection(operand);
            }
        } else if (e != null && isLiteralBuilt(e) && !(e instanceof PsiLiteralExpression) && jlsConstant(e) == null) {
            throw new DaemonException("REFACTORING_FAILED", "'" + e.getText() + "' is one of the allowed literals, but not one "
                    + "IntelliJ's 'Pointless boolean expression' fix evaluates among other operands: simplify it on its own "
                    + "first (point at its first character), then this condition");
        }
    }

    private static void requireConstantsAreAllowedLiterals(final PsiExpression reported) {
        PsiExpression e = PsiUtil.skipParenthesizedExprDown(reported);
        if (e == null || isLiteralBuilt(e)) {
            return;
        }
        if (e instanceof PsiPrefixExpression && ((PsiPrefixExpression) e).getOperand() != null) {
            requireConstantsAreAllowedLiterals(((PsiPrefixExpression) e).getOperand());
            return;
        }
        if (e instanceof PsiPolyadicExpression && PsiTypes.booleanType().equals(e.getType())) {
            for (PsiExpression operand : ((PsiPolyadicExpression) e).getOperands()) {
                requireConstantsAreAllowedLiterals(operand);
            }
            return;
        }
        boolean otherConstant = PsiUtil.isConstantExpression(e) || BoolUtils.fromBoxedConstantReference(e) != null
                || e instanceof PsiAssignmentExpression
                || (e instanceof PsiMethodCallExpression && MethodCallUtils.isEqualsCall((PsiMethodCallExpression) e)
                        && BoolUtils.fromBoxedConstantReference(((PsiMethodCallExpression) e).getMethodExpression().getQualifierExpression()) != null);
        if (otherConstant) {
            throw new DaemonException("REFACTORING_FAILED", "simplifying '" + reported.getText() + "' would rest on '" + e.getText()
                    + "', which is not one of the allowed literals");
        }
    }

    private static PsiExpression selectedExpression(final PsiFile file, final TextRange range) {
        PsiElement leaf = file.findElementAt(range.getStartOffset());
        if (leaf == null) {
            throw new DaemonException("RANGE_NOT_RESOLVED", "nothing at " + range);
        }
        if (leaf.getTextRange().equals(range)) {
            if (leaf instanceof PsiKeyword) {
                PsiElement statement = leaf.getParent();
                PsiExpression condition = null;
                if (statement instanceof PsiIfStatement && ((PsiIfStatement) statement).getFirstChild() == leaf) {
                    condition = ((PsiIfStatement) statement).getCondition();
                } else if (statement instanceof PsiWhileStatement) {
                    condition = ((PsiWhileStatement) statement).getCondition();
                } else if (statement instanceof PsiDoWhileStatement && "while".equals(leaf.getText())) {
                    condition = ((PsiDoWhileStatement) statement).getCondition();
                }
                if (condition != null) {
                    return condition;
                }
            }
            if (leaf instanceof PsiJavaToken && ((PsiJavaToken) leaf).getTokenType() == JavaTokenType.QUEST
                    && leaf.getParent() instanceof PsiConditionalExpression) {
                return ((PsiConditionalExpression) leaf.getParent()).getCondition();
            }
        }
        if (range.getLength() != 1) {
            throw new DaemonException("RANGE_NOT_RESOLVED", "range " + range + " is not an if/while keyword, the '?' of a "
                    + "conditional expression, or the first character of a boolean expression");
        }
        PsiExpression best = null;
        for (PsiElement e = leaf; e != null && !(e instanceof PsiFile); e = e.getParent()) {
            if (e instanceof PsiExpression && e.getTextRange().getStartOffset() == range.getStartOffset()
                    && PsiTypes.booleanType().equals(((PsiExpression) e).getType()) && isLiteralBuilt((PsiExpression) e)) {
                best = (PsiExpression) e;
            }
        }
        if (best == null) {
            PsiExpression any = null;
            for (PsiElement e = leaf; e != null && !(e instanceof PsiFile); e = e.getParent()) {
                if (e instanceof PsiExpression && e.getTextRange().getStartOffset() == range.getStartOffset()) {
                    any = (PsiExpression) e;
                }
            }
            throw new DaemonException("REFACTORING_FAILED", "no boolean expression built only from the allowed literals starts at "
                    + range + (any == null ? "" : " (outermost expression there: '" + any.getText() + "')"));
        }
        return best;
    }

    private static PsiExpression widenWhileDecided(final PsiExpression expression) {
        PsiExpression current = expression;
        while (current.getParent() instanceof PsiExpression) {
            PsiExpression parent = (PsiExpression) current.getParent();
            boolean logical = parent instanceof PsiParenthesizedExpression
                    || (parent instanceof PsiPrefixExpression && ((PsiPrefixExpression) parent).getOperationTokenType() == JavaTokenType.EXCL)
                    || (parent instanceof PsiPolyadicExpression && isAndOr((PsiPolyadicExpression) parent));
            if (!logical || literalValue(parent) == null) {
                return current;
            }
            current = parent;
        }
        return current;
    }

    // The operands SimplifyBooleanExpressionFix on constant would drop because they never run (after the constant in a
    // chain it short-circuits) are all side-effect free by IntelliJ's SideEffectChecker, which is exactly when that fix
    // drops them (it keeps them otherwise).
    private static boolean onlyDropsSideEffectFreeOperands(final PsiExpression constant, final boolean constantValue) {
        PsiExpression current = constant;
        boolean value = constantValue;
        while (current.getParent() instanceof PsiExpression) {
            PsiExpression parent = (PsiExpression) current.getParent();
            if (parent instanceof PsiParenthesizedExpression) {
                current = parent;
            } else if (parent instanceof PsiPrefixExpression && ((PsiPrefixExpression) parent).getOperationTokenType() == JavaTokenType.EXCL) {
                value = !value;
                current = parent;
            } else if (parent instanceof PsiPolyadicExpression && isAndOr((PsiPolyadicExpression) parent)) {
                PsiPolyadicExpression polyadic = (PsiPolyadicExpression) parent;
                if (value == (polyadic.getOperationTokenType() == JavaTokenType.ANDAND)) {
                    return true;
                }
                boolean after = false;
                for (PsiExpression operand : polyadic.getOperands()) {
                    if (after && SideEffectChecker.mayHaveSideEffects(operand)) {
                        return false;
                    }
                    after |= operand == current;
                }
                current = parent;
            } else {
                return true;
            }
        }
        return true;
    }

    // Walking up from constant through parentheses, !, && and ||: wherever its value short-circuits the operator, every
    // operand before it (which runs) is itself built only from the allowed literals.
    private static boolean dropsNoEvaluatedOperand(final PsiExpression constant, final boolean constantValue) {
        PsiExpression current = constant;
        boolean value = constantValue;
        while (current.getParent() instanceof PsiExpression) {
            PsiExpression parent = (PsiExpression) current.getParent();
            if (parent instanceof PsiParenthesizedExpression) {
                current = parent;
            } else if (parent instanceof PsiPrefixExpression && ((PsiPrefixExpression) parent).getOperationTokenType() == JavaTokenType.EXCL) {
                value = !value;
                current = parent;
            } else if (parent instanceof PsiPolyadicExpression && isAndOr((PsiPolyadicExpression) parent)) {
                PsiPolyadicExpression polyadic = (PsiPolyadicExpression) parent;
                boolean isAnd = polyadic.getOperationTokenType() == JavaTokenType.ANDAND;
                if (value == isAnd) {
                    return true;
                }
                for (PsiExpression operand : polyadic.getOperands()) {
                    if (operand == current) {
                        break;
                    }
                    if (!isLiteralBuilt(operand)) {
                        return false;
                    }
                }
                current = parent;
            } else {
                return true;
            }
        }
        return true;
    }

    private static boolean isAndOr(final PsiPolyadicExpression polyadic) {
        return polyadic.getOperationTokenType() == JavaTokenType.ANDAND || polyadic.getOperationTokenType() == JavaTokenType.OROR;
    }

    static boolean isLiteralBuilt(final PsiExpression expression) {
        PsiExpression e = PsiUtil.skipParenthesizedExprDown(expression);
        if (e instanceof PsiLiteralExpression) {
            return e.getType() != null && PsiTypes.booleanType().equals(e.getType());
        }
        if (e instanceof PsiPrefixExpression) {
            PsiPrefixExpression prefix = (PsiPrefixExpression) e;
            return prefix.getOperationTokenType() == JavaTokenType.EXCL && prefix.getOperand() != null && isLiteralBuilt(prefix.getOperand());
        }
        if (e instanceof PsiPolyadicExpression) {
            PsiPolyadicExpression polyadic = (PsiPolyadicExpression) e;
            IElementType token = polyadic.getOperationTokenType();
            PsiExpression[] operands = polyadic.getOperands();
            if (token == JavaTokenType.ANDAND || token == JavaTokenType.OROR) {
                for (PsiExpression operand : operands) {
                    if (!isLiteralBuilt(operand)) {
                        return false;
                    }
                }
                return true;
            }
            if ((token == JavaTokenType.EQEQ || token == JavaTokenType.NE) && operands.length == 2
                    && (bothNull(operands[0], operands[1]) || sameEnum(operands[0], operands[1]))) {
                return true;
            }
        }
        return isObjectsEqualsOfTwoNulls(e) || jlsConstant(e) != null;
    }

    // The value the allowed literals decide for expression, whatever its other operands evaluate to; null if they do not
    // decide it. a && b is false as soon as one operand is, true when all are; || dually.
    static Boolean literalValue(final PsiExpression expression) {
        PsiExpression e = PsiUtil.skipParenthesizedExprDown(expression);
        if (e instanceof PsiLiteralExpression) {
            Object value = ((PsiLiteralExpression) e).getValue();
            return value instanceof Boolean && PsiTypes.booleanType().equals(e.getType()) ? (Boolean) value : null;
        }
        if (e instanceof PsiPrefixExpression) {
            PsiPrefixExpression prefix = (PsiPrefixExpression) e;
            if (prefix.getOperationTokenType() != JavaTokenType.EXCL || prefix.getOperand() == null) {
                return null;
            }
            Boolean operand = literalValue(prefix.getOperand());
            return operand == null ? null : !operand;
        }
        if (e instanceof PsiPolyadicExpression) {
            PsiPolyadicExpression polyadic = (PsiPolyadicExpression) e;
            IElementType token = polyadic.getOperationTokenType();
            PsiExpression[] operands = polyadic.getOperands();
            if (token == JavaTokenType.ANDAND || token == JavaTokenType.OROR) {
                boolean shortCircuit = token == JavaTokenType.OROR;
                boolean undecided = false;
                for (PsiExpression operand : operands) {
                    Boolean value = literalValue(operand);
                    if (value == null) {
                        undecided = true;
                    } else if (value == shortCircuit) {
                        return shortCircuit;
                    }
                }
                return undecided ? null : !shortCircuit;
            }
            if ((token == JavaTokenType.EQEQ || token == JavaTokenType.NE) && operands.length == 2) {
                boolean equal;
                if (bothNull(operands[0], operands[1])) {
                    equal = true;
                } else if (sameEnum(operands[0], operands[1])) {
                    equal = enumConstant(operands[0]).equals(enumConstant(operands[1]));
                } else {
                    return jlsConstant(e);
                }
                return token == JavaTokenType.EQEQ ? equal : !equal;
            }
        }
        return isObjectsEqualsOfTwoNulls(e) ? Boolean.TRUE : jlsConstant(e);
    }

    // The value of a boolean expression that is a constant expression of JLS 15.29 ((long) -1 > (long) -1, 1 == 2, a
    // constant variable), as IntelliJ's PsiConstantEvaluationHelper computes it, which is its own JLS 15.29 evaluator
    // (the one the compiler-error "constant expression required" checks use); null for anything else (Boolean.TRUE is a
    // boxed reference, not a constant expression) and always null under constants=literals (records made before the
    // setting).
    private static Boolean jlsConstant(final PsiExpression e) {
        if (!OpModes.jlsConstants() || !PsiTypes.booleanType().equals(e.getType())) {
            return null;
        }
        Object value = JavaPsiFacade.getInstance(e.getProject()).getConstantEvaluationHelper().computeConstantExpression(e);
        return value instanceof Boolean ? (Boolean) value : null;
    }

    private static boolean isObjectsEqualsOfTwoNulls(final PsiExpression e) {
        if (!(e instanceof PsiMethodCallExpression)) {
            return false;
        }
        PsiMethodCallExpression call = (PsiMethodCallExpression) e;
        PsiExpression[] arguments = call.getArgumentList().getExpressions();
        if (!"equals".equals(call.getMethodExpression().getReferenceName()) || arguments.length != 2
                || !isNullLiteral(arguments[0]) || !isNullLiteral(arguments[1])) {
            return false;
        }
        PsiMethod method = call.resolveMethod();
        return method != null && method.getContainingClass() != null
                && "java.util.Objects".equals(method.getContainingClass().getQualifiedName());
    }

    private static boolean bothNull(final PsiExpression left, final PsiExpression right) {
        return isNullLiteral(left) && isNullLiteral(right);
    }

    private static boolean isNullLiteral(final PsiExpression expression) {
        PsiExpression e = PsiUtil.skipParenthesizedExprDown(expression);
        if (OpModes.jlsConstants() && e instanceof PsiTypeCastExpression) {
            PsiTypeCastExpression cast = (PsiTypeCastExpression) e;
            PsiTypeElement type = cast.getCastType();
            return type != null && (type.getType() instanceof PsiClassType || type.getType() instanceof PsiArrayType)
                    && cast.getOperand() != null && isNullLiteral(cast.getOperand());
        }
        return e instanceof PsiLiteralExpression && ((PsiLiteralExpression) e).getValue() == null && e.getText().equals("null");
    }

    private static boolean sameEnum(final PsiExpression left, final PsiExpression right) {
        PsiEnumConstant a = enumConstant(left);
        PsiEnumConstant b = enumConstant(right);
        return a != null && b != null && a.getContainingClass() != null && a.getContainingClass().equals(b.getContainingClass());
    }

    private static PsiEnumConstant enumConstant(final PsiExpression expression) {
        PsiExpression e = PsiUtil.skipParenthesizedExprDown(expression);
        if (e instanceof PsiReferenceExpression) {
            PsiElement target = ((PsiReferenceExpression) e).resolve();
            if (target instanceof PsiEnumConstant) {
                return (PsiEnumConstant) target;
            }
        }
        return null;
    }
}
