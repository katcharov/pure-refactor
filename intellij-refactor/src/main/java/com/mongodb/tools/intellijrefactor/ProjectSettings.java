package com.mongodb.tools.intellijrefactor;

import com.intellij.pom.java.LanguageLevel;
import com.mongodb.tools.intellijrefactor.daemon.DaemonException;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Settings a request states ("settings":{...}), each optional: the ones a record's Refactor-Engine-Config names, so a
 * record replays with the settings it was made with.
 */
public final class ProjectSettings {

    /** The value of a generation setting that leaves IntelliJ's own default / the project's code style alone. */
    public static final String IDE_DEFAULT = "ide-default";
    public static final String CODE_STYLE = "code-style";
    /** importCleanup: every unused import of every file the op changed is deleted (the default). */
    public static final String IMPORTS_UNUSED_IN_CHANGED_FILES = "unused-in-changed-files";
    /** importCleanup: each op's handling of imports before that setting existed (see ImportCleanup). */
    public static final String IMPORTS_OP_MADE_UNUSED = "op-made-unused";
    /** codeStyleScope: the whole op runs with the code style of the file it names (the default). */
    public static final String CODE_STYLE_OP_FILE = "op-file";
    /** codeStyleScope: each IntelliJ code path looks its settings up itself (what a record without the setting replays). */
    public static final String CODE_STYLE_PER_LOOKUP = "per-lookup";
    /** constantConditions: simplify_literal_condition also decides JLS 15.29 constant expressions (the default). */
    public static final String CONSTANTS_JLS = "jls-15.29";
    /** constantConditions: only the literal grammar (what a record without the setting replays). */
    public static final String CONSTANTS_LITERALS = "literals";
    /** nonJavaUsages: IntelliJ rewrites resolved Groovy/Kotlin usages and unresolved mentions refuse (the default). */
    public static final String NON_JAVA_IDE_REWRITE = "ide-rewrite";
    /** nonJavaUsages: any resolved usage outside Java is a refusal (what a record without the setting replays). */
    public static final String NON_JAVA_REFUSE = "refuse";
    /**
     * kotlinRoots: directories that own Kotlin files are source roots, so IntelliJ's K2 resolves Kotlin (the default).
     */
    public static final String KOTLIN_ROOTS_ON = "on";
    /** kotlinRoots: only directories that own Java files are source roots (what a record without the setting replays). */
    public static final String KOTLIN_ROOTS_OFF = "off";
    /** inlineParameter: the steps of IntelliJ's Inline Parameter handler (the default). */
    public static final String INLINE_PARAMETER_HANDLER = "handler";
    /** inlineParameter: the "same value" inspection's pieces (what a record without the setting replays). */
    public static final String INLINE_PARAMETER_INSPECTION = "inspection";

    /**
     * apiGuard: a public or protected member of a type visible outside its package, in a main source set and in a
     * package with no internal segment, is public API: the ops that delete, rename or change its signature refuse it
     * (the default).
     */
    public static final String API_GUARD_INTERNAL_PACKAGES = "internal-packages";
    /** apiGuard: no op refuses public API (what a record without the setting replays). */
    public static final String API_GUARD_OFF = "off";

    /**
     * producedStyle: IntelliJ's own inspection fixes (statement lambda to expression lambda, lambda to method
     * reference) are applied to the lambdas an op created or changed (the default).
     */
    public static final String PRODUCED_STYLE_INSPECTION_FIXES = "inspection-fixes";
    /** producedStyle: an op leaves the code as its processor produced it (what a record without the setting replays). */
    public static final String PRODUCED_STYLE_OFF = "off";

    /**
     * unnecessaryReturn: IntelliJ's "Unnecessary 'return' statement" fix is applied to the return; statements an op
     * produced (the default).
     */
    public static final String UNNECESSARY_RETURN_INSPECTION_FIX = "inspection-fix";
    /** unnecessaryReturn: an op leaves a redundant return; it produced (what a record without the setting replays). */
    public static final String UNNECESSARY_RETURN_OFF = "off";

    /**
     * rparenAfterDelete: IntelliJ's Join Lines joins a ) that an op's deletion of the last argument or parameter left
     * alone on a line to the line before it (the default).
     */
    public static final String RPAREN_AFTER_DELETE_JOIN_LINES = "join-lines";
    /** rparenAfterDelete: such a ) stays on its own line (what a record without the setting replays). */
    public static final String RPAREN_AFTER_DELETE_OFF = "off";

    /**
     * groovyUsages: a Groovy usage that IntelliJ cannot resolve or an op does not rewrite does not refuse: the op goes
     * ahead and records it as info (the default).
     */
    public static final String GROOVY_USAGES_INFO = "info";
    /** groovyUsages: such a Groovy usage refuses (what a record without the setting replays). */
    public static final String GROOVY_USAGES_REFUSE = "refuse";

    /** jdk: the record states no project JDK (made before that setting existed): none is checked or stated. */
    public static final String JDK_UNSTATED = "unstated";

    /**
     * lambdaScope: a lambda counts as changed by an op only when an edit of the op lies inside it (a deletion right
     * before or after it does not) (the default).
     */
    public static final String LAMBDA_SCOPE_INTERIOR = "interior";
    /**
     * lambdaScope: a deletion that touches a lambda's start or end counts as changing it (what a record without the setting replays).
     */
    public static final String LAMBDA_SCOPE_OFF = "off";

    /**
     * blockBlankLines: IntelliJ's formatter, with keep-blank-lines 0, takes the blank line out of the whitespace an
     * op's deletion left right after a block's opening brace or before its closing brace, where that whitespace is the
     * token's previous PSI leaf.
     */
    public static final String BLOCK_BLANK_LINES_FORMATTER = "formatter";
    /**
     * blockBlankLines: as BLOCK_BLANK_LINES_FORMATTER, and the whitespace before the token is found past empty PSI
     * elements (PsiTreeUtil.prevLeaf(token, true)), so the blank line before a local declaration without modifiers
     * (its empty modifier list stands between the whitespace and the type) goes too (the default).
     */
    public static final String BLOCK_BLANK_LINES_FORMATTER_SKIP_EMPTY = "formatter-skip-empty";
    /** blockBlankLines: such a blank line stays (what a record without the setting replays). */
    public static final String BLOCK_BLANK_LINES_OFF = "off";

    /**
     * realignAfterDelete: IntelliJ's formatter, with the list's alignment on, puts a parameter or argument of a hand-
     * aligned list back under the first one after an op deleted the element before it (the default).
     */
    public static final String REALIGN_AFTER_DELETE_FORMATTER = "formatter";
    /**
     * realignAfterDelete: it keeps the continuation indent the file's code style gives it (what a record without the setting replays).
     */
    public static final String REALIGN_AFTER_DELETE_OFF = "off";

    /**
     * foreignOverriders: a safe_delete of a method deletes its Kotlin overriders as their Kotlin declarations and
     * refuses a Scala declaration of a method of that name (the default).
     */
    public static final String FOREIGN_OVERRIDERS_KOTLIN = "kotlin";
    /**
     * foreignOverriders: Kotlin overriders are handed to Safe Delete as light methods (left in place) and Scala is
     * only gated (what a record without the setting replays).
     */
    public static final String FOREIGN_OVERRIDERS_OFF = "off";

    /**
     * groovyLayout: rparenAfterDelete and realignAfterDelete also work in Groovy files, with the Groovy plugin's PSI
     * and formatter (the default).
     */
    public static final String GROOVY_LAYOUT_ON = "on";
    /** groovyLayout: they work in Java files only (what a record without the setting replays). */
    public static final String GROOVY_LAYOUT_OFF = "off";

    /**
     * conditionalToIf: conditional_to_if puts braces around both branches of the if statement it creates, with
     * IntelliJ's "Control flow statement without braces" fix (the default).
     */
    public static final String CONDITIONAL_TO_IF_BRACES = "braces";
    /**
     * conditionalToIf: the if statement takes the braces the file's code style gives it (ij_java_if_brace_force), as
     * before that setting existed.
     */
    public static final String CONDITIONAL_TO_IF_CODE_STYLE = "code-style";

    /**
     * inlineStaticImports: a static member the body inline_method inlined used through a static import of its own file
     * gets that static import in the file it goes into, with IntelliJ's "Add static import" intention (the default).
     */
    public static final String INLINE_STATIC_IMPORTS_SOURCE = "source";
    /**
     * inlineStaticImports: IntelliJ's inliner writes such a member qualified with its class (what a record without the setting replays).
     */
    public static final String INLINE_STATIC_IMPORTS_QUALIFIED = "qualified";

    private static final Set<String> KEYS = Set.of("jdk", "languageLevel", "nullable", "notNull", "methodParametersWrap",
            "methodParametersLparenOnNewLine", "importCleanup", "codeStyleScope", "constantConditions", "inlineParameter", "nonJavaUsages", "kotlinRoots", "apiGuard", "producedStyle", "groovyUsages", "unnecessaryReturn", "rparenAfterDelete", "lambdaScope", "blockBlankLines", "realignAfterDelete", "foreignOverriders", "groovyLayout", "conditionalToIf", "inlineStaticImports");
    private static final List<String> IMPORT_VALUES = List.of(IMPORTS_UNUSED_IN_CHANGED_FILES, IMPORTS_OP_MADE_UNUSED);
    private static final List<String> CODE_STYLE_SCOPE_VALUES = List.of(CODE_STYLE_OP_FILE, CODE_STYLE_PER_LOOKUP);
    private static final List<String> CONSTANTS_VALUES = List.of(CONSTANTS_JLS, CONSTANTS_LITERALS);
    private static final List<String> KOTLIN_ROOTS_VALUES = List.of(KOTLIN_ROOTS_ON, KOTLIN_ROOTS_OFF);
    private static final List<String> NON_JAVA_VALUES = List.of(NON_JAVA_IDE_REWRITE, NON_JAVA_REFUSE);
    private static final List<String> INLINE_PARAMETER_VALUES = List.of(INLINE_PARAMETER_HANDLER, INLINE_PARAMETER_INSPECTION);
    private static final List<String> API_GUARD_VALUES = List.of(API_GUARD_INTERNAL_PACKAGES, API_GUARD_OFF);
    private static final List<String> PRODUCED_STYLE_VALUES = List.of(PRODUCED_STYLE_INSPECTION_FIXES, PRODUCED_STYLE_OFF);
    private static final List<String> UNNECESSARY_RETURN_VALUES = List.of(UNNECESSARY_RETURN_INSPECTION_FIX, UNNECESSARY_RETURN_OFF);
    private static final List<String> RPAREN_AFTER_DELETE_VALUES = List.of(RPAREN_AFTER_DELETE_JOIN_LINES, RPAREN_AFTER_DELETE_OFF);
    private static final List<String> GROOVY_USAGES_VALUES = List.of(GROOVY_USAGES_INFO, GROOVY_USAGES_REFUSE);
    private static final List<String> WRAP_VALUES = List.of(CODE_STYLE, "do-not-wrap", "wrap-if-long", "chop-down-if-long",
            "wrap-always");
    private static final List<String> LPAREN_VALUES = List.of(CODE_STYLE, "on", "off");
    private static final List<String> LAMBDASCOPE_VALUES = List.of(LAMBDA_SCOPE_INTERIOR, LAMBDA_SCOPE_OFF);
    private static final List<String> BLOCKBLANKLINES_VALUES = List.of(BLOCK_BLANK_LINES_FORMATTER_SKIP_EMPTY, BLOCK_BLANK_LINES_FORMATTER, BLOCK_BLANK_LINES_OFF);
    private static final List<String> REALIGNAFTERDELETE_VALUES = List.of(REALIGN_AFTER_DELETE_FORMATTER, REALIGN_AFTER_DELETE_OFF);
    private static final List<String> GROOVYLAYOUT_VALUES = List.of(GROOVY_LAYOUT_ON, GROOVY_LAYOUT_OFF);
    private static final List<String> CONDITIONALTOIF_VALUES = List.of(CONDITIONAL_TO_IF_BRACES, CONDITIONAL_TO_IF_CODE_STYLE);
    private static final List<String> INLINESTATICIMPORTS_VALUES = List.of(INLINE_STATIC_IMPORTS_SOURCE, INLINE_STATIC_IMPORTS_QUALIFIED);
    private static final List<String> FOREIGNOVERRIDERS_VALUES = List.of(FOREIGN_OVERRIDERS_KOTLIN, FOREIGN_OVERRIDERS_OFF);

    private final String jdk;
    private final String languageLevel;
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
    private final String apiGuard;
    private final String producedStyle;
    private final String groovyUsages;
    private final String unnecessaryReturn;
    private final String rparenAfterDelete;
    private final String lambdaScope;
    private final String blockBlankLines;
    private final String realignAfterDelete;
    private final String foreignOverriders;
    private final String groovyLayout;
    private final String conditionalToIf;
    private final String inlineStaticImports;
    private final boolean nullabilityStated;

    private ProjectSettings(final Map<String, Object> map) {
        for (String key : map.keySet()) {
            if (!KEYS.contains(key)) {
                throw new DaemonException("BAD_REQUEST", "unknown setting '" + key + "' (known: " + KEYS + ")");
            }
        }
        jdk = string(map, "jdk", null);
        languageLevel = string(map, "languageLevel", null);
        if (languageLevel != null) {
            try {
                LanguageLevel.valueOf(languageLevel);
            } catch (IllegalArgumentException e) {
                throw new DaemonException("BAD_REQUEST", "unknown languageLevel '" + languageLevel + "' (IntelliJ's LanguageLevel "
                        + "names, e.g. JDK_1_8, JDK_17)");
            }
        }
        nullable = annotation(map, "nullable");
        notNull = annotation(map, "notNull");
        nullabilityStated = map.containsKey("nullable") || map.containsKey("notNull");
        methodParametersWrap = oneOf(map, "methodParametersWrap", WRAP_VALUES);
        methodParametersLparenOnNewLine = oneOf(map, "methodParametersLparenOnNewLine", LPAREN_VALUES);
        importCleanup = oneOf(map, "importCleanup", IMPORT_VALUES, IMPORTS_UNUSED_IN_CHANGED_FILES);
        codeStyleScope = oneOf(map, "codeStyleScope", CODE_STYLE_SCOPE_VALUES, CODE_STYLE_OP_FILE);
        constantConditions = oneOf(map, "constantConditions", CONSTANTS_VALUES, CONSTANTS_JLS);
        inlineParameter = oneOf(map, "inlineParameter", INLINE_PARAMETER_VALUES, INLINE_PARAMETER_HANDLER);
        nonJavaUsages = oneOf(map, "nonJavaUsages", NON_JAVA_VALUES, NON_JAVA_IDE_REWRITE);
        kotlinRoots = oneOf(map, "kotlinRoots", KOTLIN_ROOTS_VALUES, KOTLIN_ROOTS_ON);
        groovyUsages = oneOf(map, "groovyUsages", GROOVY_USAGES_VALUES, GROOVY_USAGES_INFO);
        producedStyle = oneOf(map, "producedStyle", PRODUCED_STYLE_VALUES, PRODUCED_STYLE_INSPECTION_FIXES);
        apiGuard = oneOf(map, "apiGuard", API_GUARD_VALUES, API_GUARD_INTERNAL_PACKAGES);
        unnecessaryReturn = oneOf(map, "unnecessaryReturn", UNNECESSARY_RETURN_VALUES, UNNECESSARY_RETURN_INSPECTION_FIX);
        foreignOverriders = oneOf(map, "foreignOverriders", FOREIGNOVERRIDERS_VALUES, FOREIGN_OVERRIDERS_KOTLIN);
        groovyLayout = oneOf(map, "groovyLayout", GROOVYLAYOUT_VALUES, GROOVY_LAYOUT_ON);
        conditionalToIf = oneOf(map, "conditionalToIf", CONDITIONALTOIF_VALUES, CONDITIONAL_TO_IF_BRACES);
        inlineStaticImports = oneOf(map, "inlineStaticImports", INLINESTATICIMPORTS_VALUES, INLINE_STATIC_IMPORTS_SOURCE);
        realignAfterDelete = oneOf(map, "realignAfterDelete", REALIGNAFTERDELETE_VALUES, REALIGN_AFTER_DELETE_FORMATTER);
        blockBlankLines = oneOf(map, "blockBlankLines", BLOCKBLANKLINES_VALUES, BLOCK_BLANK_LINES_FORMATTER_SKIP_EMPTY);
        lambdaScope = oneOf(map, "lambdaScope", LAMBDASCOPE_VALUES, LAMBDA_SCOPE_INTERIOR);
        rparenAfterDelete = oneOf(map, "rparenAfterDelete", RPAREN_AFTER_DELETE_VALUES, RPAREN_AFTER_DELETE_JOIN_LINES);
    }

    private ProjectSettings(final ProjectSettings base, final String nullable, final String notNull) {
        this.jdk = base.jdk;
        this.languageLevel = base.languageLevel;
        this.nullable = nullable;
        this.notNull = notNull;
        this.methodParametersWrap = base.methodParametersWrap;
        this.methodParametersLparenOnNewLine = base.methodParametersLparenOnNewLine;
        this.importCleanup = base.importCleanup;
        this.codeStyleScope = base.codeStyleScope;
        this.constantConditions = base.constantConditions;
        this.inlineParameter = base.inlineParameter;
        this.nonJavaUsages = base.nonJavaUsages;
        this.kotlinRoots = base.kotlinRoots;
        this.groovyUsages = base.groovyUsages;
        this.producedStyle = base.producedStyle;
        this.apiGuard = base.apiGuard;
        this.unnecessaryReturn = base.unnecessaryReturn;
        this.rparenAfterDelete = base.rparenAfterDelete;
        this.lambdaScope = base.lambdaScope;
        this.blockBlankLines = base.blockBlankLines;
        this.realignAfterDelete = base.realignAfterDelete;
        this.foreignOverriders = base.foreignOverriders;
        this.groovyLayout = base.groovyLayout;
        this.conditionalToIf = base.conditionalToIf;
        this.inlineStaticImports = base.inlineStaticImports;
        this.nullabilityStated = true;
    }

    /** value is the request's settings object, or null for all defaults. */
    public static ProjectSettings fromRequest(final Object value) {
        if (value == null) {
            return new ProjectSettings(Map.of());
        }
        if (!(value instanceof Map)) {
            throw new DaemonException("BAD_REQUEST", "settings must be an object");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> map = (Map<String, Object>) value;
        return new ProjectSettings(map);
    }

    /**
     * The project JDK a record was made with (a JavaSdkVersion name such as JDK_17: the daemon refuses another),
     * JDK_UNSTATED for a record made before it was stated, or null: state the daemon's own.
     */
    public String jdk() {
        return jdk;
    }

    /** The requested language level, or null for the build's own. */
    public String languageLevel() {
        return languageLevel;
    }

    /** The default @Nullable annotation, or null for IntelliJ's own (or when not stated: statesNullability). */
    public String nullable() {
        return nullable;
    }

    public String notNull() {
        return notNull;
    }

    public String methodParametersWrap() {
        return methodParametersWrap;
    }

    public String methodParametersLparenOnNewLine() {
        return methodParametersLparenOnNewLine;
    }

    /** IMPORTS_UNUSED_IN_CHANGED_FILES unless a record made before that setting states IMPORTS_OP_MADE_UNUSED. */
    public String importCleanup() {
        return importCleanup;
    }

    /** CODE_STYLE_OP_FILE unless a record made before that setting states CODE_STYLE_PER_LOOKUP. */
    public String codeStyleScope() {
        return codeStyleScope;
    }

    /** CONSTANTS_JLS unless a record made before that setting states CONSTANTS_LITERALS. */
    public String constantConditions() {
        return constantConditions;
    }

    /** INLINE_PARAMETER_HANDLER unless a record made before that setting states INLINE_PARAMETER_INSPECTION. */
    public String inlineParameter() {
        return inlineParameter;
    }

    /** NON_JAVA_IDE_REWRITE unless a record made before that setting states NON_JAVA_REFUSE. */
    public String nonJavaUsages() {
        return nonJavaUsages;
    }

    /** KOTLIN_ROOTS_ON unless a record made before that setting states KOTLIN_ROOTS_OFF. */
    public String kotlinRoots() {
        return kotlinRoots;
    }

    /** API_GUARD_INTERNAL_PACKAGES unless a record made before that setting states API_GUARD_OFF. */
    public String apiGuard() {
        return apiGuard;
    }

    /** PRODUCED_STYLE_INSPECTION_FIXES unless a record made before that setting states PRODUCED_STYLE_OFF. */
    public String producedStyle() {
        return producedStyle;
    }

    /** UNNECESSARY_RETURN_INSPECTION_FIX unless a record made before that setting states UNNECESSARY_RETURN_OFF. */
    public String unnecessaryReturn() {
        return unnecessaryReturn;
    }

    /** RPAREN_AFTER_DELETE_JOIN_LINES unless a record made before that setting states RPAREN_AFTER_DELETE_OFF. */
    public String rparenAfterDelete() {
        return rparenAfterDelete;
    }

    /** LAMBDA_SCOPE_INTERIOR unless a record made before that setting states LAMBDA_SCOPE_OFF. */
    public String lambdaScope() {
        return lambdaScope;
    }

    /**
     * BLOCK_BLANK_LINES_FORMATTER_SKIP_EMPTY unless an older record states BLOCK_BLANK_LINES_FORMATTER or
     * BLOCK_BLANK_LINES_OFF.
     */
    public String blockBlankLines() {
        return blockBlankLines;
    }

    /** REALIGN_AFTER_DELETE_FORMATTER unless a record made before that setting states REALIGN_AFTER_DELETE_OFF. */
    public String realignAfterDelete() {
        return realignAfterDelete;
    }

    /** FOREIGN_OVERRIDERS_KOTLIN unless a record made before that setting states FOREIGN_OVERRIDERS_OFF. */
    public String foreignOverriders() {
        return foreignOverriders;
    }

    /** GROOVY_LAYOUT_ON unless a record made before that setting states GROOVY_LAYOUT_OFF. */
    public String groovyLayout() {
        return groovyLayout;
    }

    /** CONDITIONAL_TO_IF_BRACES unless a record made before that setting states CONDITIONAL_TO_IF_CODE_STYLE. */
    public String conditionalToIf() {
        return conditionalToIf;
    }

    /**
     * INLINE_STATIC_IMPORTS_SOURCE unless a record made before that setting states INLINE_STATIC_IMPORTS_QUALIFIED.
     */
    public String inlineStaticImports() {
        return inlineStaticImports;
    }

    /** GROOVY_USAGES_INFO unless a record made before that setting states GROOVY_USAGES_REFUSE. */
    public String groovyUsages() {
        return groovyUsages;
    }

    /**
     * Whether the nullability annotations are stated (by the request, either key, ide-default included, or by
     * withNullability); if not, they are derived from the project's sources.
     */
    public boolean statesNullability() {
        return nullabilityStated;
    }

    /** These settings with the given nullability annotations (null: IntelliJ's own default). */
    public ProjectSettings withNullability(final String newNullable, final String newNotNull) {
        return new ProjectSettings(this, newNullable, newNotNull);
    }

    /** What decides the state of NullableNotNullManager: a different value needs a freshly opened project. */
    public String nullabilityKey() {
        return "nullable=" + Objects.toString(nullable, IDE_DEFAULT) + ";notnull=" + Objects.toString(notNull, IDE_DEFAULT);
    }

    private static String string(final Map<String, Object> map, final String key, final String defaultValue) {
        Object value = map.get(key);
        if (value == null) {
            return defaultValue;
        }
        if (!(value instanceof String) || ((String) value).isEmpty()) {
            throw new DaemonException("BAD_REQUEST", "setting '" + key + "' must be a non-empty string");
        }
        return (String) value;
    }

    private static String annotation(final Map<String, Object> map, final String key) {
        String value = string(map, key, null);
        return IDE_DEFAULT.equals(value) ? null : value;
    }

    private static String oneOf(final Map<String, Object> map, final String key, final List<String> allowed) {
        return oneOf(map, key, allowed, CODE_STYLE);
    }

    private static String oneOf(final Map<String, Object> map, final String key, final List<String> allowed, final String defaultValue) {
        String value = string(map, key, defaultValue);
        if (!allowed.contains(value)) {
            throw new DaemonException("BAD_REQUEST", "setting '" + key + "' must be one of " + allowed + ", not '" + value + "'");
        }
        return value;
    }
}
