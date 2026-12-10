package com.mongodb.tools.refactorops;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What every op the intellij engine implements takes, for refactor-ops ops / describe <op> and the README's examples
 * (a test keeps the two in step).
 */
public final class OpCatalog {

    /** One op-specific field. */
    public static final class Field {
        private final String name;
        private final String type;
        private final boolean required;
        private final String meaning;

        Field(final String name, final String type, final boolean required, final String meaning) {
            this.name = name;
            this.type = type;
            this.required = required;
            this.meaning = meaning;
        }

        public String name() {
            return name;
        }

        public String type() {
            return type;
        }

        public boolean required() {
            return required;
        }

        public String meaning() {
            return meaning;
        }
    }

    /** One op: what it does, what its range covers, its own fields and an example. */
    public static final class Entry {
        private final String op;
        private final String summary;
        private final String range;
        private final List<Field> fields;
        private final String example;

        Entry(final String op, final String summary, final String range, final List<Field> fields, final String example) {
            this.op = op;
            this.summary = summary;
            this.range = range;
            this.fields = Collections.unmodifiableList(new ArrayList<>(fields));
            this.example = example;
        }

        public String op() {
            return op;
        }

        public String summary() {
            return summary;
        }

        public String range() {
            return range;
        }

        public List<Field> fields() {
            return fields;
        }

        /** One op as JSON, one key per line, as the README shows it. */
        public String example() {
            return example;
        }
    }

    private static final Map<String, Entry> ENTRIES = new LinkedHashMap<>();

    static {
        add("rename", "IntelliJ's Rename of a class, method, field, local or parameter; every reference follows.",
                "the name in the declaration",
                List.of(new Field("newName", "string", true, "the new name")),
                "src/main/java/org/example/Greeter.java", "Greeter#oldName()", "[5, 19, 5, 25]", "\"newName\": \"newName\"");
        add("extract_method", "Extract Method with the dialog's defaults, the new method named directly.",
                "exactly one expression, or whole statements (first character of the first to the last of the last)",
                List.of(new Field("name", "string", true, "the new method's name")),
                "src/main/java/org/example/Orders.java", "Orders#place(Order)", "[12, 9, 15, 10]", "\"name\": \"validate\"");
        add("extract_variable", "Introduce Variable for that one occurrence: a local before the enclosing statement.",
                "exactly one expression", List.of(new Field("name", "string", true, "the new local's name")),
                "src/main/java/org/example/Orders.java", "Orders#total(Order)", "[20, 16, 20, 38]", "\"name\": \"subtotal\"");
        add("inline_variable", "Inline Variable: every use of a local becomes its initializer (or, on one use, that use only).",
                "the local's name in its declaration (every use; the declaration goes), or the name of one read (that read only; "
                        + "\"This reference only\", the declaration stays)", List.of(),
                "src/main/java/org/example/Orders.java", "Orders#total(Order)", "[21, 14, 21, 18]", null);
        add("inline_method", "Inline Method: every call (or the one call / method reference the range names) becomes the body.",
                "the method's name in its declaration (every call), or the name of one call or in one `Type::name` (that usage only)",
                List.of(new Field("keepDeclaration", "boolean", false,
                        "range on the declaration: inline every call and keep the method (\"Inline all and keep the method\")")),
                "src/main/java/org/example/Orders.java", "Orders#discount(Order)", "[30, 12, 30, 19]", null);
        add("inline_field", "Inline Field/Constant: every read becomes the initializer; the field goes.",
                "the field's name in its declaration", List.of(),
                "src/main/java/org/example/Orders.java", "Orders#LIMIT", "[8, 30, 8, 34]", null);
        add("inline_parameter", "Inline Parameter: every call passes the same value; it replaces the parameter, which goes.",
                "the parameter's name in its declaration", List.of(),
                "src/main/java/org/example/Orders.java", "Orders#ship(Order,boolean)", "[40, 41, 40, 47]", null);
        add("change_signature", "Change Signature reordering the parameters, at the declaration, every call, overrider and @param.",
                "the method's name in its declaration",
                List.of(new Field("order", "array of strings", true, "every current parameter name, in the new order")),
                "src/main/java/org/example/Orders.java", "Orders#ship(Order,boolean)", "[40, 10, 40, 13]",
                "\"order\": [\"express\", \"order\"]");
        add("remove_parameter", "Change Signature removing one unused parameter and its argument at every call.",
                "the parameter's name in its declaration", List.of(),
                "src/main/java/org/example/Orders.java", "Orders#ship(Order,boolean)", "[40, 41, 40, 47]", null);
        add("safe_delete", "Safe Delete of an unused class, method, field or parameter (with its argument at every call).",
                "the name in the declaration",
                List.of(new Field("includeOverriders", "boolean", false,
                        "also delete the overriders of a method / the matching parameter of the whole hierarchy")),
                "src/main/java/org/example/Orders.java", "Orders#unused()", "[50, 10, 50, 15]", null);
        add("simplify_literal_condition", "IntelliJ's fixes for a condition the allowed literals decide (`if (false) ...`).",
                "the `if`/`while` keyword, the `?` of a conditional, or the first character of a boolean literal expression",
                List.of(), "src/main/java/org/example/Orders.java", "Orders#ship(Order,boolean)", "[42, 9, 42, 10]", null);
        add("if_to_conditional", "\"Replace 'if else' with '?:'\": `if (c) return a; return b;` becomes `return c ? a : b;`.",
                "the `if` keyword", List.of(),
                "src/main/java/org/example/Orders.java", "Orders#label(Order)", "[60, 9, 60, 10]", null);
        add("conditional_to_if", "\"Replace with 'if' statement\": `return c ? a : b;` becomes an if/else.",
                "the `?` of the conditional", List.of(),
                "src/main/java/org/example/Orders.java", "Orders#label(Order)", "[60, 25, 60, 25]", null);
        add("remove_self_assignment", "IntelliJ's fix for a self-assignment statement (`x = x;`).",
                "the `=` of the assignment", List.of(),
                "src/main/java/org/example/Orders.java", "Orders#reset()", "[70, 15, 70, 15]", null);
        add("remove_empty_if", "IntelliJ's fix for an `if` with an empty block, no else and a side-effect-free condition.",
                "the `if` keyword", List.of(),
                "src/main/java/org/example/Orders.java", "Orders#reset()", "[71, 9, 71, 10]", null);
        add("remove_unused_variable", "IntelliJ's \"Remove variable\" fix for a local never used or never read (its assignments go too).",
                "the local's name in its declaration", List.of(),
                "src/main/java/org/example/Orders.java", "Orders#total(Order)", "[22, 16, 22, 22]", null);
        add("join_declaration", "IntelliJ's \"Join declaration and assignment\": `Foo x; x = e;` becomes `Foo x = e;`.",
                "the local's name in its declaration", List.of(),
                "src/main/java/org/example/Orders.java", "Orders#total(Order)", "[24, 16, 24, 20]", null);
        add("remove_redundant_cast", "IntelliJ's \"Remove redundant cast(s)\" for a cast its inspection reports as redundant.",
                "the cast's type (`Foo` of `(Foo) x`)", List.of(),
                "src/main/java/org/example/Orders.java", "Orders#total(Order)", "[26, 22, 26, 26]", null);
    }

    private OpCatalog() {
    }

    private static void add(final String op, final String summary, final String range, final List<Field> fields, final String file,
            final String anchor, final String rangeJson, final String extra) {
        StringBuilder example = new StringBuilder();
        example.append("{\n  \"op\": \"").append(op).append("\",\n  \"file\": \"").append(file).append("\",\n  \"anchor\": \"")
                .append(anchor).append("\",\n  \"range\": ").append(rangeJson);
        if (extra != null) {
            example.append(",\n  ").append(extra);
        }
        example.append("\n}");
        ENTRIES.put(op, new Entry(op, summary, range, fields, example.toString()));
    }

    /** Every op the intellij engine implements, in the README's order. */
    public static List<Entry> entries() {
        return new ArrayList<>(ENTRIES.values());
    }

    /** The op's entry, or null when no engine implements it. */
    public static Entry entry(final String op) {
        return ENTRIES.get(op);
    }

    private static String row(final String name, final String type, final String meaning) {
        return String.format("  %-18s %-26s %s%n", name, type, meaning);
    }

    /** refactor-ops describe <op>: the fields every op takes, then this op's own, and the example. */
    public static String describe(final Entry entry) {
        StringBuilder text = new StringBuilder();
        text.append(entry.op()).append(": ").append(entry.summary()).append("\n\n");
        text.append("fields:\n");
        text.append(row("op", "string, required", "\"" + entry.op() + "\""));
        text.append(row("file", "string, required", "the Java file, repo-relative"));
        text.append(row("anchor", "string, required", "Class[.Nested][#member]: a cross-check; must contain the range"));
        text.append(row("range", "4 integers, required", "[startLine, startCol, endLine, endCol], 1-based, inclusive: " + entry.range()));
        text.append(row("text", "string, optional", "the exact text the range covers (commit records it; --relocate finds it again)"));
        for (Field field : entry.fields()) {
            text.append(row(field.name(), field.type() + (field.required() ? ", required" : ", optional"), field.meaning()));
        }
        text.append("\nexample:\n").append(entry.example()).append("\n");
        return text.toString();
    }
}
