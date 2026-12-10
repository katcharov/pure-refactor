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

    /** jdk: the record states no project JDK (made before that setting existed): none is checked or stated. */
    public static final String JDK_UNSTATED = "unstated";

    private static final Set<String> KEYS = Set.of("jdk", "languageLevel", "nullable", "notNull", "methodParametersWrap",
            "methodParametersLparenOnNewLine", "importCleanup", "codeStyleScope");
    private static final List<String> IMPORT_VALUES = List.of(IMPORTS_UNUSED_IN_CHANGED_FILES, IMPORTS_OP_MADE_UNUSED);
    private static final List<String> CODE_STYLE_SCOPE_VALUES = List.of(CODE_STYLE_OP_FILE, CODE_STYLE_PER_LOOKUP);
    private static final List<String> WRAP_VALUES = List.of(CODE_STYLE, "do-not-wrap", "wrap-if-long", "chop-down-if-long",
            "wrap-always");
    private static final List<String> LPAREN_VALUES = List.of(CODE_STYLE, "on", "off");

    private final String jdk;
    private final String languageLevel;
    private final String nullable;
    private final String notNull;
    private final String methodParametersWrap;
    private final String methodParametersLparenOnNewLine;
    private final String importCleanup;
    private final String codeStyleScope;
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
