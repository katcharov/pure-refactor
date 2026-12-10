package com.mongodb.tools.refactorops;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Tokenizes an anchor string; turning it into a location is always the engine's job. anchor := className ("."
 * nestedClassName)* ["#" member] member := methodName "(" [paramType ("," paramType)*] ")" // method | fieldName //
 * field Parameter types are written unqualified, preferably without type arguments; type arguments are accepted
 * (commas inside them do not split the list) and matched by erasure.
 */
public final class AnchorGrammar {

    private final List<String> classPath;
    private final String memberName;
    private final List<String> paramTypes;

    private AnchorGrammar(final List<String> classPath, final String memberName, final List<String> paramTypes) {
        this.classPath = classPath;
        this.memberName = memberName;
        this.paramTypes = paramTypes;
    }

    public static AnchorGrammar parse(final String anchor) {
        if (anchor == null || anchor.trim().isEmpty()) {
            throw new IllegalArgumentException("empty anchor");
        }
        String classPart = anchor;
        String member = null;
        int hash = anchor.indexOf('#');
        if (hash >= 0) {
            classPart = anchor.substring(0, hash);
            member = anchor.substring(hash + 1);
            if (member.indexOf('#') >= 0) {
                throw new IllegalArgumentException("more than one '#'");
            }
        }
        List<String> classes = Arrays.asList(classPart.split("\\.", -1));
        for (String name : classes) {
            requireIdentifier(name, "class name");
        }
        if (member == null) {
            return new AnchorGrammar(Collections.unmodifiableList(classes), null, null);
        }
        int paren = member.indexOf('(');
        if (paren < 0) {
            requireIdentifier(member, "field name");
            return new AnchorGrammar(Collections.unmodifiableList(classes), member, null);
        }
        if (!member.endsWith(")") || member.indexOf(')') != member.length() - 1) {
            throw new IllegalArgumentException("method member must end with ')': " + member);
        }
        String name = member.substring(0, paren);
        requireIdentifier(name, "method name");
        String inside = member.substring(paren + 1, member.length() - 1).trim();
        List<String> params = new ArrayList<>();
        if (!inside.isEmpty()) {
            for (String token : splitTopLevel(inside)) {
                String type = token.trim();
                if (type.isEmpty()) {
                    throw new IllegalArgumentException("empty parameter type in '" + member + "'");
                }
                params.add(type);
            }
        }
        return new AnchorGrammar(Collections.unmodifiableList(classes), name, Collections.unmodifiableList(params));
    }

    static List<String> splitTopLevel(final String text) {
        List<String> tokens = new ArrayList<>();
        int depth = 0;
        int start = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '<') {
                depth++;
            } else if (c == '>') {
                depth--;
            } else if (c == ',' && depth == 0) {
                tokens.add(text.substring(start, i));
                start = i + 1;
            }
        }
        tokens.add(text.substring(start));
        return tokens;
    }

    private static void requireIdentifier(final String name, final String what) {
        if (name.isEmpty() || !Character.isJavaIdentifierStart(name.charAt(0))) {
            throw new IllegalArgumentException("bad " + what + " '" + name + "'");
        }
        for (int i = 1; i < name.length(); i++) {
            if (!Character.isJavaIdentifierPart(name.charAt(i))) {
                throw new IllegalArgumentException("bad " + what + " '" + name + "'");
            }
        }
    }

    public List<String> getClassPath() {
        return classPath;
    }

    public String getSimpleClassName() {
        return classPath.get(classPath.size() - 1);
    }

    /** Null when the anchor names a class. */
    public String getMemberName() {
        return memberName;
    }

    /** Null unless the anchor names a method. */
    public List<String> getParamTypes() {
        return paramTypes;
    }

    public boolean isMethod() {
        return paramTypes != null;
    }

    public boolean isField() {
        return memberName != null && paramTypes == null;
    }
}
