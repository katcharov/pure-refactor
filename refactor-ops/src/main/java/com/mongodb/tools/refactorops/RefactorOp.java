package com.mongodb.tools.refactorops;

import com.mongodb.tools.refactorops.json.Json;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * One recorded refactoring: {"op", "file", "anchor", "range": [sl, sc, el, ec], ...params}. range is 1-based and
 * inclusive and is the primary address of the op's target; anchor (Class[.Nested].member(ParamTypes)) is an
 * independent cross-check that must contain it.
 */
public final class RefactorOp {

    public static final Set<String> KNOWN_OPS = Collections.unmodifiableSet(new java.util.LinkedHashSet<>(Arrays.asList(
            "rename", "extract_method", "inline_method", "extract_variable", "extract_constant", "change_signature",
            "inline_variable", "replace_duplicates", "move_method", "format", "safe_delete", "simplify_literal_condition",
            "inline_field", "remove_parameter", "inline_parameter", "if_to_conditional",
            "conditional_to_if", "remove_self_assignment", "remove_empty_if", "remove_unused_variable", "join_declaration",
            "remove_redundant_cast")));

    public static final String UNVERIFIED_GROOVY = "unverifiedGroovy";

    /** The text the range covers in the file the op runs on (optional; commit records it). */
    public static final String TEXT = "text";

    private final String op;
    private final String file;
    private final String anchor;
    private final int[] range;
    private final String text;
    private final Map<String, Object> params;
    private final List<Object> unverifiedGroovy;

    public RefactorOp(final String op, final String file, final String anchor, final int[] range, final Map<String, Object> params) {
        this(op, file, anchor, range, null, params, Collections.emptyList());
    }

    public RefactorOp(final String op, final String file, final String anchor, final int[] range, final String text,
            final Map<String, Object> params, final List<Object> unverifiedGroovy) {
        this.op = op;
        this.file = file;
        this.anchor = anchor;
        this.range = range.clone();
        this.text = text;
        this.params = Collections.unmodifiableMap(new LinkedHashMap<>(params));
        this.unverifiedGroovy = Collections.unmodifiableList(new ArrayList<>(unverifiedGroovy));
    }

    /**
     * The Groovy usages the engine went ahead with unverified when it made this op: {file, line, kind} each; may be
     * empty.
     */
    public List<Object> getUnverifiedGroovy() {
        return unverifiedGroovy;
    }

    /** This op with usages as its unverifiedGroovy info. */
    public RefactorOp withUnverifiedGroovy(final List<Object> usages) {
        return new RefactorOp(op, file, anchor, range, text, params, usages);
    }

    /** This op on newRange, which covers newText (the range and text an engine ran it on). */
    public RefactorOp withRange(final int[] newRange, final String newText) {
        return new RefactorOp(op, file, anchor, newRange, newText, params, unverifiedGroovy);
    }

    /**
     * The text the range covers in the file the op runs on, or null when the op does not state it (records made before
     * commit recorded it).
     */
    public String getText() {
        return text;
    }

    public String getOp() {
        return op;
    }

    public String getFile() {
        return file;
    }

    public String getAnchor() {
        return anchor;
    }

    public int[] getRange() {
        return range.clone();
    }

    public Map<String, Object> getParams() {
        return params;
    }

    public Object getParam(final String key) {
        return params.get(key);
    }

    @SuppressWarnings("unchecked")
    public static RefactorOp fromJson(final Object value) throws RefactorException {
        if (!(value instanceof Map)) {
            throw new RefactorException("an op must be a JSON object: " + Json.write(value));
        }
        Map<String, Object> map = (Map<String, Object>) value;
        String op = requireString(map, "op");
        if (!KNOWN_OPS.contains(op)) {
            throw new RefactorException("unknown op '" + op + "' in " + Json.write(map));
        }
        String file = requireString(map, "file");
        String anchor = requireString(map, "anchor");
        Object rangeValue = map.get("range");
        if (!(rangeValue instanceof List) || ((List<?>) rangeValue).size() != 4) {
            throw new RefactorException("'range' must be [startLine, startCol, endLine, endCol]: " + Json.write(map));
        }
        int[] range = new int[4];
        for (int i = 0; i < 4; i++) {
            Object element = ((List<?>) rangeValue).get(i);
            if (!(element instanceof Long) || (Long) element < 1) {
                throw new RefactorException("'range' must hold positive integers: " + Json.write(map));
            }
            range[i] = ((Long) element).intValue();
        }
        if (range[0] > range[2] || (range[0] == range[2] && range[1] > range[3])) {
            throw new RefactorException("'range' ends before it starts: " + Json.write(map));
        }
        try {
            AnchorGrammar.parse(anchor);
        } catch (IllegalArgumentException e) {
            throw new RefactorException("malformed anchor in " + Json.write(map) + ": " + e.getMessage());
        }
        Map<String, Object> params = new LinkedHashMap<>(map);
        params.remove("op");
        params.remove("file");
        params.remove("anchor");
        params.remove("range");
        Object textValue = params.remove(TEXT);
        if (textValue != null && (!(textValue instanceof String) || ((String) textValue).isEmpty())) {
            throw new RefactorException("'" + TEXT + "' must be a non-empty string: " + Json.write(map));
        }
        Object info = params.remove(UNVERIFIED_GROOVY);
        if (info != null && !(info instanceof List)) {
            throw new RefactorException("'" + UNVERIFIED_GROOVY + "' must be an array: " + Json.write(map));
        }
        return new RefactorOp(op, file, anchor, range, (String) textValue, params,
                info == null ? Collections.emptyList() : new ArrayList<>((List<?>) info));
    }

    public static List<RefactorOp> listFromJson(final String json) throws RefactorException {
        Object value;
        try {
            value = Json.parse(json);
        } catch (IllegalArgumentException e) {
            throw new RefactorException("invalid ops JSON: " + e.getMessage(), e);
        }
        if (!(value instanceof List) || ((List<?>) value).isEmpty()) {
            throw new RefactorException("ops must be a non-empty JSON array");
        }
        List<RefactorOp> ops = new ArrayList<>();
        for (Object element : (List<?>) value) {
            ops.add(fromJson(element));
        }
        return ops;
    }

    public Map<String, Object> toJsonMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("op", op);
        map.put("file", file);
        map.put("anchor", anchor);
        List<Object> rangeList = new ArrayList<>();
        for (int i : range) {
            rangeList.add((long) i);
        }
        map.put("range", rangeList);
        if (text != null) {
            map.put(TEXT, text);
        }
        map.putAll(params);
        if (!unverifiedGroovy.isEmpty()) {
            map.put(UNVERIFIED_GROOVY, new ArrayList<>(unverifiedGroovy));
        }
        return map;
    }

    public String toJson() {
        return Json.write(toJsonMap());
    }

    private static String requireString(final Map<String, Object> map, final String key) throws RefactorException {
        Object value = map.get(key);
        if (!(value instanceof String) || ((String) value).isEmpty()) {
            throw new RefactorException("op is missing a non-empty string '" + key + "': " + Json.write(map));
        }
        return (String) value;
    }

    @Override
    public String toString() {
        return toJson();
    }
}
