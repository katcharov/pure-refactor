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
     * groovyUsages: a Groovy usage that IntelliJ cannot resolve or an op does not rewrite does not refuse: the op goes
     * ahead and records it as info (the default).
     */
    public static final String GROOVY_USAGES_INFO = "info";
    /** groovyUsages: such a Groovy usage refuses (what a record without the setting replays). */
    public static final String GROOVY_USAGES_REFUSE = "refuse";

    /** jdk: the record states no project JDK (made before that setting existed): none is checked or stated. */
    public static final String JDK_UNSTATED = "unstated";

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
     * conditionalToIf: conditional_to_if puts braces around both branches of the if statement it creates, with
     * IntelliJ's "Control flow statement without braces" fix (the default).
     */
    public static final String CONDITIONAL_TO_IF_BRACES = "braces";
    /**
     * conditionalToIf: the if statement takes the braces the file's code style gives it (ij_java_if_brace_force), as
     * before that setting existed.
     */
    public static final String CONDITIONAL_TO_IF_CODE_STYLE = "code-style";

    private static final Set<String> KEYS = Set.of("jdk", "languageLevel", "nullable", "notNull", "methodParametersWrap",
            "methodParametersLparenOnNewLine", "importCleanup", "codeStyleScope", "constantConditions", "inlineParameter", "nonJavaUsages", "kotlinRoots", "apiGuard", "groovyUsages", "foreignOverriders", "conditionalToIf");
    private static final List<String> IMPORT_VALUES = List.of(IMPORTS_UNUSED_IN_CHANGED_FILES, IMPORTS_OP_MADE_UNUSED);
    private static final List<String> CODE_STYLE_SCOPE_VALUES = List.of(CODE_STYLE_OP_FILE, CODE_STYLE_PER_LOOKUP);
    private static final List<String> CONSTANTS_VALUES = List.of(CONSTANTS_JLS, CONSTANTS_LITERALS);
    private static final List<String> KOTLIN_ROOTS_VALUES = List.of(KOTLIN_ROOTS_ON, KOTLIN_ROOTS_OFF);
    private static final List<String> NON_JAVA_VALUES = List.of(NON_JAVA_IDE_REWRITE, NON_JAVA_REFUSE);
    private static final List<String> INLINE_PARAMETER_VALUES = List.of(INLINE_PARAMETER_HANDLER, INLINE_PARAMETER_INSPECTION);
    private static final List<String> API_GUARD_VALUES = List.of(API_GUARD_INTERNAL_PACKAGES, API_GUARD_OFF);
    private static final List<String> GROOVY_USAGES_VALUES = List.of(GROOVY_USAGES_INFO, GROOVY_USAGES_REFUSE);
    private static final List<String> WRAP_VALUES = List.of(CODE_STYLE, "do-not-wrap", "wrap-if-long", "chop-down-if-long",
            "wrap-always");
    private static final List<String> LPAREN_VALUES = List.of(CODE_STYLE, "on", "off");
    private static final List<String> CONDITIONALTOIF_VALUES = List.of(CONDITIONAL_TO_IF_BRACES, CONDITIONAL_TO_IF_CODE_STYLE);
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
    private final String groovyUsages;
    private final String foreignOverriders;
    private final String conditionalToIf;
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
        apiGuard = oneOf(map, "apiGuard", API_GUARD_VALUES, API_GUARD_INTERNAL_PACKAGES);
        foreignOverriders = oneOf(map, "foreignOverriders", FOREIGNOVERRIDERS_VALUES, FOREIGN_OVERRIDERS_KOTLIN);
        conditionalToIf = oneOf(map, "conditionalToIf", CONDITIONALTOIF_VALUES, CONDITIONAL_TO_IF_BRACES);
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
        this.apiGuard = base.apiGuard;
        this.foreignOverriders = base.foreignOverriders;
        this.conditionalToIf = base.conditionalToIf;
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

    /** FOREIGN_OVERRIDERS_KOTLIN unless a record made before that setting states FOREIGN_OVERRIDERS_OFF. */
    public String foreignOverriders() {
        return foreignOverriders;
    }

    /** CONDITIONAL_TO_IF_BRACES unless a record made before that setting states CONDITIONAL_TO_IF_CODE_STYLE. */
    public String conditionalToIf() {
        return conditionalToIf;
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
