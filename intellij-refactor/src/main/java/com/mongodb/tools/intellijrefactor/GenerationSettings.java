package com.mongodb.tools.intellijrefactor;

import com.intellij.codeInsight.NullableNotNullManager;
import com.intellij.ide.util.PropertiesComponent;
import com.intellij.lang.java.JavaLanguage;
import com.intellij.openapi.project.Project;
import com.intellij.psi.codeStyle.CodeStyleSettings;
import com.intellij.psi.codeStyle.CommonCodeStyleSettings;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * The engine's own IntelliJ settings for generated code - the ones that are not taken from the target project's
 * .editorconfig - derived from ProjectSettings in one place so that digest() (part of the Refactor-Engine-Config
 * string) cannot drift from what is actually applied.
 */
public final class GenerationSettings {

    private final String nullable;
    private final String notNull;
    private final String methodParametersWrap;
    private final String methodParametersLparenOnNewLine;
    private final String importCleanup;
    private final String codeStyleScope;
    private final String constantConditions;
    private final String inlineParameter;
    private final String nonJavaUsages;
    private final String kotlinRoots;
    private final String groovyUsages;
    private final String apiGuard;
    private final String foreignOverriders;
    private final String conditionalToIf;

    public GenerationSettings(final ProjectSettings settings) {
        this.nullable = settings.nullable();
        this.notNull = settings.notNull();
        this.methodParametersWrap = settings.methodParametersWrap();
        this.methodParametersLparenOnNewLine = settings.methodParametersLparenOnNewLine();
        this.importCleanup = settings.importCleanup();
        this.codeStyleScope = settings.codeStyleScope();
        this.constantConditions = settings.constantConditions();
        this.inlineParameter = settings.inlineParameter();
        this.nonJavaUsages = settings.nonJavaUsages();
        this.kotlinRoots = settings.kotlinRoots();
        this.groovyUsages = settings.groovyUsages();
        this.apiGuard = settings.apiGuard();
        this.foreignOverriders = settings.foreignOverriders();
        this.conditionalToIf = settings.conditionalToIf();
    }

    /**
     * The Refactor-Engine-Config segment describing everything this class applies. imports= is stated only for
     * ProjectSettings.IMPORTS_UNUSED_IN_CHANGED_FILES: the records made before that setting, which replay with
     * ProjectSettings.IMPORTS_OP_MADE_UNUSED, have no such entry; likewise code-style= for
     * ProjectSettings.CODE_STYLE_OP_FILE (older records: ProjectSettings.CODE_STYLE_PER_LOOKUP), constants= for
     * ProjectSettings.CONSTANTS_JLS (older: ProjectSettings.CONSTANTS_LITERALS), inline-parameter= for
     * ProjectSettings.INLINE_PARAMETER_HANDLER (older: ProjectSettings.INLINE_PARAMETER_INSPECTION), non-java= for
     * ProjectSettings.NON_JAVA_IDE_REWRITE (older: ProjectSettings.NON_JAVA_REFUSE), kotlin-roots= for
     * ProjectSettings.KOTLIN_ROOTS_ON (older: ProjectSettings.KOTLIN_ROOTS_OFF).
     */
    public String digest() {
        return "nullable=" + Objects.toString(nullable, ProjectSettings.IDE_DEFAULT)
                + ";notnull=" + Objects.toString(notNull, ProjectSettings.IDE_DEFAULT)
                + ";extract-annotations=off"
                + ";method-parameters-wrap=" + methodParametersWrap
                + ";lparen-newline=" + methodParametersLparenOnNewLine
                + (ProjectSettings.IMPORTS_OP_MADE_UNUSED.equals(importCleanup) ? "" : ";imports=" + importCleanup)
                + (ProjectSettings.CODE_STYLE_PER_LOOKUP.equals(codeStyleScope) ? "" : ";code-style=" + codeStyleScope)
                + (ProjectSettings.CONSTANTS_LITERALS.equals(constantConditions) ? "" : ";constants=" + constantConditions)
                + (ProjectSettings.INLINE_PARAMETER_INSPECTION.equals(inlineParameter) ? "" : ";inline-parameter=" + inlineParameter)
                + (ProjectSettings.NON_JAVA_REFUSE.equals(nonJavaUsages) ? "" : ";non-java=" + nonJavaUsages)
                + (ProjectSettings.KOTLIN_ROOTS_OFF.equals(kotlinRoots) ? "" : ";kotlin-roots=" + kotlinRoots)
                + (ProjectSettings.API_GUARD_OFF.equals(apiGuard) ? "" : ";api-guard=" + apiGuard)
                + (ProjectSettings.GROOVY_USAGES_REFUSE.equals(groovyUsages) ? "" : ";groovy-unverified=" + groovyUsages)
                + (ProjectSettings.FOREIGN_OVERRIDERS_OFF.equals(foreignOverriders) ? "" : ";foreign-overriders=" + foreignOverriders)
                + (ProjectSettings.CONDITIONAL_TO_IF_CODE_STYLE.equals(conditionalToIf) ? "" : ";conditional-to-if=" + conditionalToIf);
    }

    /** Whether simplify_literal_condition decides JLS 15.29 constant expressions (see ConditionOps). */
    public boolean jlsConstantConditions() {
        return ProjectSettings.CONSTANTS_JLS.equals(constantConditions);
    }

    /** Whether inline_parameter runs the steps of IntelliJ's Inline Parameter handler (see InlineParameterOps). */
    public boolean inlineParameterByHandler() {
        return ProjectSettings.INLINE_PARAMETER_HANDLER.equals(inlineParameter);
    }

    /** Whether usages outside Java are rewritten by IntelliJ and cross-checked (see ForeignUsages). */
    public boolean nonJavaIdeRewrite() {
        return ProjectSettings.NON_JAVA_IDE_REWRITE.equals(nonJavaUsages);
    }

    /** Whether directories owning Kotlin files are source roots of the model (see StaticProjectModel). */
    public boolean kotlinRoots() {
        return ProjectSettings.KOTLIN_ROOTS_ON.equals(kotlinRoots);
    }

    /**
     * Whether public API (see ApiGuard) may not be deleted, renamed or have its signature changed by an op (api-
     * guard=internal-packages).
     */
    public boolean apiGuardInternalPackages() {
        return ProjectSettings.API_GUARD_INTERNAL_PACKAGES.equals(apiGuard);
    }

    /** Whether Groovy usages an op cannot verify are recorded as info instead of refusing (groovy-unverified=info). */
    public boolean groovyUnverifiedInfo() {
        return ProjectSettings.GROOVY_USAGES_INFO.equals(groovyUsages);
    }

    /**
     * Whether a safe_delete of a method deletes its Kotlin overriders as their Kotlin declarations and refuses a Scala
     * declaration of a method of that name (foreign-overriders=kotlin).
     */
    public boolean foreignOverridersKotlin() {
        return ProjectSettings.FOREIGN_OVERRIDERS_KOTLIN.equals(foreignOverriders);
    }

    /**
     * Whether conditional_to_if adds braces to both branches of the if statement it creates, with IntelliJ's own fix
     * (conditional-to-if=braces).
     */
    public boolean conditionalToIfBraces() {
        return ProjectSettings.CONDITIONAL_TO_IF_BRACES.equals(conditionalToIf);
    }

    /** The importCleanup setting in force (see ImportCleanup). */
    public String importCleanup() {
        return importCleanup;
    }

    /** Whether the whole op runs with the code style of the file it names (CodeStyle.runWithLocalSettings). */
    public boolean opFileCodeStyle() {
        return ProjectSettings.CODE_STYLE_OP_FILE.equals(codeStyleScope);
    }

    /** Pins the project's nullability configuration (when configured) and Extract Method's annotation toggle. */
    public void pinNullability(final Project project) {
        NullableNotNullManager manager = NullableNotNullManager.getInstance(project);
        if (nullable != null) {
            manager.setNullables(withAdded(manager.getNullables(), nullable));
        }
        if (notNull != null) {
            manager.setNotNulls(withAdded(manager.getNotNulls(), notNull));
        }
        if (nullable != null) {
            manager.setDefaultNullable(nullable);
        }
        if (notNull != null) {
            manager.setDefaultNotNull(notNull);
        }
        PropertiesComponent.getInstance(project).setValue("extractMethod.generateAnnotations", false, true);
    }

    /** A copy of base (the file's own code style) with the configured overrides applied. */
    public CodeStyleSettings withOverrides(final CodeStyleSettings base) {
        CodeStyleSettings settings = base.clone();
        CommonCodeStyleSettings java = settings.getCommonSettings(JavaLanguage.INSTANCE);
        switch (methodParametersWrap) {
            case "do-not-wrap":
                java.METHOD_PARAMETERS_WRAP = CommonCodeStyleSettings.DO_NOT_WRAP;
                break;
            case "wrap-if-long":
                java.METHOD_PARAMETERS_WRAP = CommonCodeStyleSettings.WRAP_AS_NEEDED;
                break;
            case "chop-down-if-long":
                java.METHOD_PARAMETERS_WRAP = CommonCodeStyleSettings.WRAP_ON_EVERY_ITEM;
                break;
            case "wrap-always":
                java.METHOD_PARAMETERS_WRAP = CommonCodeStyleSettings.WRAP_ALWAYS;
                break;
            default:
                break;
        }
        if (!ProjectSettings.CODE_STYLE.equals(methodParametersLparenOnNewLine)) {
            java.METHOD_PARAMETERS_LPAREN_ON_NEXT_LINE = "on".equals(methodParametersLparenOnNewLine);
        }
        return settings;
    }

    private static String[] withAdded(final List<String> existing, final String added) {
        List<String> result = new ArrayList<>(existing);
        if (!result.contains(added)) {
            result.add(added);
        }
        return result.toArray(new String[0]);
    }
}
