package com.mongodb.tools.intellijrefactor.daemon;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

// Which def <name> declarations of a Scala file can override a Java method, from the file's tokens alone (IntelliJ
// Community has no Scala plugin).
final class ScalaTemplates {

    private ScalaTemplates() {
    }

    private static final class Token {
        final String text;
        final int offset;

        Token(final String text, final int offset) {
            this.text = text;
            this.offset = offset;
        }
    }

    private static final class Template {
        String name;
        final List<String> parents = new ArrayList<>();
        int bodyStart = -1;
        int bodyEnd = -1;
    }

    static List<Integer> overridingDefs(final String text, final String methodName, final Set<String> typeNames) {
        List<Token> tokens = tokens(text);
        Map<String, String> renamed = renames(tokens);
        List<Template> templates = templates(tokens, renamed);
        Set<String> names = new HashSet<>(typeNames);
        Set<Template> relevant = new HashSet<>();
        boolean grew = true;
        while (grew) {
            grew = false;
            for (Template template : templates) {
                if (relevant.contains(template)) {
                    continue;
                }
                boolean extendsIt = template.parents.stream().anyMatch(names::contains);
                if (extendsIt || template.name != null && names.contains(template.name)) {
                    relevant.add(template);
                    if (template.name != null) {
                        names.add(template.name);
                    }
                    // a trait mixed in may supply the overriding def
                    names.addAll(template.parents);
                    grew = true;
                }
            }
        }
        List<Integer> result = new ArrayList<>();
        for (int i = 0; i + 1 < tokens.size(); i++) {
            if (!tokens.get(i).text.equals("def") || !tokens.get(i + 1).text.equals(methodName)) {
                continue;
            }
            int offset = tokens.get(i).offset;
            Template innermost = null;
            for (Template template : templates) {
                if (template.bodyStart >= 0 && template.bodyStart < offset && offset < template.bodyEnd
                        && (innermost == null || template.bodyStart > innermost.bodyStart)) {
                    innermost = template;
                }
            }
            if (innermost != null && relevant.contains(innermost)) {
                result.add(offset);
            }
        }
        return result;
    }

    private static List<Template> templates(final List<Token> tokens, final Map<String, String> renamed) {
        List<Template> templates = new ArrayList<>();
        for (int i = 0; i < tokens.size(); i++) {
            String word = tokens.get(i).text;
            boolean named = word.equals("class") || word.equals("trait") || word.equals("object");
            if (!named && !word.equals("new")) {
                continue;
            }
            Template template = new Template();
            int j = i + 1;
            if (named) {
                if (j >= tokens.size() || !isIdentifier(tokens.get(j).text)) {
                    continue;
                }
                template.name = tokens.get(j).text;
                j++;
            }
            boolean parents = !named;
            int depth = 0;
            for (; j < tokens.size(); j++) {
                String t = tokens.get(j).text;
                if (t.equals("(") || t.equals("[")) {
                    depth++;
                } else if (t.equals(")") || t.equals("]")) {
                    depth--;
                } else if (depth == 0 && t.equals("extends")) {
                    parents = true;
                } else if (depth == 0 && t.equals("{")) {
                    template.bodyStart = tokens.get(j).offset;
                    template.bodyEnd = matchingBrace(tokens, j);
                    break;
                } else if (depth == 0 && (t.equals("}") || t.equals(";") || t.equals("=") || t.equals("class") || t.equals("trait")
                        || t.equals("object") || t.equals("def") || t.equals("val") || t.equals("var") || t.equals("new"))) {
                    break;
                } else if (depth == 0 && parents && isIdentifier(t) && !t.equals("with")
                        && (j + 1 >= tokens.size() || !tokens.get(j + 1).text.equals("."))) {
                    template.parents.add(renamed.getOrDefault(t, t));
                }
            }
            if (named || template.bodyStart >= 0) {
                templates.add(template);
            }
        }
        return templates;
    }

    private static Map<String, String> renames(final List<Token> tokens) {
        Map<String, String> renamed = new HashMap<>();
        for (int i = 1; i + 1 < tokens.size(); i++) {
            if (tokens.get(i).text.equals("=>") && isIdentifier(tokens.get(i - 1).text) && isIdentifier(tokens.get(i + 1).text)
                    && i >= 2 && (tokens.get(i - 2).text.equals("{") || tokens.get(i - 2).text.equals(","))) {
                renamed.put(tokens.get(i + 1).text, tokens.get(i - 1).text);
            }
        }
        return renamed;
    }

    private static int matchingBrace(final List<Token> tokens, final int open) {
        int depth = 0;
        for (int k = open; k < tokens.size(); k++) {
            if (tokens.get(k).text.equals("{")) {
                depth++;
            } else if (tokens.get(k).text.equals("}") && --depth == 0) {
                return tokens.get(k).offset;
            }
        }
        return Integer.MAX_VALUE;
    }

    private static boolean isIdentifier(final String token) {
        return !token.isEmpty() && (Character.isJavaIdentifierStart(token.charAt(0)));
    }

    private static List<Token> tokens(final String text) {
        List<Token> tokens = new ArrayList<>();
        int i = 0;
        int n = text.length();
        while (i < n) {
            char c = text.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
            } else if (text.startsWith("//", i)) {
                while (i < n && text.charAt(i) != '\n') {
                    i++;
                }
            } else if (text.startsWith("/*", i)) {
                int depth = 0;
                while (i < n) {
                    if (text.startsWith("/*", i)) {
                        depth++;
                        i += 2;
                    } else if (text.startsWith("*/", i)) {
                        i += 2;
                        if (--depth == 0) {
                            break;
                        }
                    } else {
                        i++;
                    }
                }
            } else if (text.startsWith("\"\"\"", i)) {
                int end = text.indexOf("\"\"\"", i + 3);
                i = end < 0 ? n : end + 3;
                while (i < n && text.charAt(i) == '"') {
                    i++;
                }
            } else if (c == '"') {
                i++;
                while (i < n && text.charAt(i) != '"' && text.charAt(i) != '\n') {
                    i += text.charAt(i) == '\\' ? 2 : 1;
                }
                i++;
            } else if (c == '\'' && i + 2 < n && (text.charAt(i + 2) == '\'' || text.charAt(i + 1) == '\\')) {
                int end = text.indexOf('\'', i + 2);
                i = end < 0 ? n : end + 1;
            } else if (c == '`') {
                int end = text.indexOf('`', i + 1);
                if (end < 0) {
                    break;
                }
                tokens.add(new Token(text.substring(i + 1, end), i));
                i = end + 1;
            } else if (Character.isJavaIdentifierStart(c)) {
                int start = i;
                while (i < n && Character.isJavaIdentifierPart(text.charAt(i))) {
                    i++;
                }
                tokens.add(new Token(text.substring(start, i), start));
            } else if (text.startsWith("=>", i)) {
                tokens.add(new Token("=>", i));
                i += 2;
            } else {
                tokens.add(new Token(String.valueOf(c), i));
                i++;
            }
        }
        return tokens;
    }
}
