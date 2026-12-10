package com.mongodb.tools.refactorops;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A test double: rename only, as a literal replacement of the identifier at the op's range; anchors are resolved by a
 * plain text scan.
 */
public final class EchoEngine implements RefactorEngine {

    public static final String NAME = "echo";
    public static final String VERSION = "1";

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public String version() {
        return VERSION;
    }

    @Override
    public String configDigest() {
        return "literal";
    }

    @Override
    public int[] resolveAnchor(final String anchor, final Path file) throws RefactorException {
        AnchorGrammar grammar;
        try {
            grammar = AnchorGrammar.parse(anchor);
        } catch (IllegalArgumentException e) {
            throw new AnchorMismatchException("malformed anchor '" + anchor + "': " + e.getMessage());
        }
        List<String> lines = readLines(file);
        int[] classRange = declarationRange(lines, Pattern.compile("\\b(class|interface|enum|record)\\s+"
                + Pattern.quote(grammar.getSimpleClassName()) + "\\b"), anchor);
        if (grammar.getMemberName() == null) {
            return classRange;
        }
        Pattern member = grammar.isMethod()
                ? Pattern.compile("^\\s*[\\w<>\\[\\],.?\\s@]*\\b" + Pattern.quote(grammar.getMemberName()) + "\\s*\\(")
                : Pattern.compile("^\\s*[\\w<>\\[\\],.?\\s@]*\\b" + Pattern.quote(grammar.getMemberName()) + "\\s*(=|;)");
        List<int[]> matches = new ArrayList<>();
        for (int i = classRange[0] - 1; i < classRange[2]; i++) {
            Matcher matcher = member.matcher(lines.get(i));
            String trimmed = lines.get(i).trim();
            if (matcher.find() && !trimmed.startsWith("return") && !trimmed.startsWith("new ")) {
                if (grammar.isMethod()) {
                    int paramCount = countParams(lines, i);
                    if (paramCount != grammar.getParamTypes().size()) {
                        continue;
                    }
                    matches.add(blockRange(lines, i, anchor));
                } else {
                    matches.add(new int[] {i + 1, 1, i + 1, Math.max(1, lines.get(i).length())});
                }
            }
        }
        if (matches.size() != 1) {
            throw new AnchorMismatchException("anchor '" + anchor + "' matches " + matches.size() + " members in " + file);
        }
        return matches.get(0);
    }

    private static int countParams(final List<String> lines, final int start) {
        StringBuilder text = new StringBuilder();
        for (int i = start; i < lines.size(); i++) {
            text.append(lines.get(i)).append('\n');
            if (lines.get(i).contains(")")) {
                break;
            }
        }
        String all = text.toString();
        String inside = all.substring(all.indexOf('(') + 1, all.indexOf(')') < 0 ? all.length() : all.indexOf(')')).trim();
        if (inside.isEmpty()) {
            return 0;
        }
        int depth = 0;
        int count = 1;
        for (char c : inside.toCharArray()) {
            if (c == '<') {
                depth++;
            } else if (c == '>') {
                depth--;
            } else if (c == ',' && depth == 0) {
                count++;
            }
        }
        return count;
    }

    private static int[] declarationRange(final List<String> lines, final Pattern pattern, final String anchor) throws RefactorException {
        List<int[]> matches = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            if (pattern.matcher(lines.get(i)).find()) {
                matches.add(blockRange(lines, i, anchor));
            }
        }
        if (matches.size() != 1) {
            throw new AnchorMismatchException("anchor '" + anchor + "': " + matches.size() + " class declarations match");
        }
        return matches.get(0);
    }

    private static int[] blockRange(final List<String> lines, final int start, final String anchor) throws RefactorException {
        int depth = 0;
        boolean opened = false;
        for (int i = start; i < lines.size(); i++) {
            String line = lines.get(i);
            for (int c = 0; c < line.length(); c++) {
                if (line.charAt(c) == '{') {
                    depth++;
                    opened = true;
                } else if (line.charAt(c) == '}') {
                    depth--;
                    if (opened && depth == 0) {
                        return new int[] {start + 1, 1, i + 1, c + 1};
                    }
                } else if (line.charAt(c) == ';' && !opened) {
                    return new int[] {start + 1, 1, i + 1, c + 1};
                }
            }
        }
        throw new AnchorMismatchException("anchor '" + anchor + "': unbalanced braces");
    }

    @Override
    public void apply(final RefactorOp op, final Path workingDir) throws RefactorException {
        if (!"rename".equals(op.getOp())) {
            throw new UnsupportedOpException("EchoEngine implements only 'rename', not '" + op.getOp() + "'");
        }
        Object newName = op.getParam("newName");
        if (!(newName instanceof String)) {
            throw new RefactorException("'rename' needs a string 'newName': " + op.toJson());
        }
        Path file = GitUtil.toplevel(workingDir).resolve(op.getFile());
        String text = readText(file);
        int[] range = op.getRange();
        int start = LineIndex.offset(text, range[0], range[1]);
        int end = LineIndex.offset(text, range[2], range[3]);
        if (start < 0 || end < 0 || range[0] != range[2]) {
            throw new RefactorException("range " + LineIndex.format(range) + " is not inside one line of " + op.getFile());
        }
        String old = text.substring(start, end + 1);
        if (!old.matches("[A-Za-z_$][A-Za-z0-9_$]*")) {
            throw new RefactorException("range " + LineIndex.format(range) + " is not an identifier: '" + old + "'");
        }
        try {
            Files.write(file, (text.substring(0, start) + newName + text.substring(end + 1)).getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new RefactorException("cannot write " + file, e);
        }
    }

    private static List<String> readLines(final Path file) throws RefactorException {
        try {
            return Files.readAllLines(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new RefactorException("cannot read " + file, e);
        }
    }

    private static String readText(final Path file) throws RefactorException {
        try {
            return new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new RefactorException("cannot read " + file, e);
        }
    }
}
