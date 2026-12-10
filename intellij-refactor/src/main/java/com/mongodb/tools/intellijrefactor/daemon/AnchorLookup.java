package com.mongodb.tools.intellijrefactor.daemon;

import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiField;
import com.intellij.psi.PsiJavaFile;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiParameter;
import com.intellij.psi.PsiType;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.psi.util.TypeConversionUtil;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * Resolves an anchor (Class[.Nested]*[.member], member := name(ParamType,...) | field) to the PSI element it names,
 * inside the op's own file.
 */
public final class AnchorLookup {

    private AnchorLookup() {
    }

    public static PsiElement resolve(final PsiJavaFile file, final String anchor) {
        String classPart = anchor;
        String member = null;
        int hash = anchor.indexOf('#');
        if (hash >= 0) {
            classPart = anchor.substring(0, hash);
            member = anchor.substring(hash + 1);
        }
        if (classPart.isEmpty()) {
            throw mismatch(anchor, "no class name");
        }
        PsiClass psiClass = resolveClassPath(file, classPart, anchor);
        if (member == null) {
            return psiClass;
        }
        int paren = member.indexOf('(');
        if (paren < 0) {
            PsiField field = psiClass.findFieldByName(member, false);
            if (field == null) {
                throw mismatch(anchor, "no field '" + member + "' in " + psiClass.getQualifiedName());
            }
            return field;
        }
        if (!member.endsWith(")")) {
            throw mismatch(anchor, "malformed member");
        }
        String name = member.substring(0, paren);
        String paramText = member.substring(paren + 1, member.length() - 1).trim();
        List<String> params = new ArrayList<>();
        if (!paramText.isEmpty()) {
            int depth = 0;
            int start = 0;
            for (int i = 0; i < paramText.length(); i++) {
                char c = paramText.charAt(i);
                if (c == '<') {
                    depth++;
                } else if (c == '>') {
                    depth--;
                } else if (c == ',' && depth == 0) {
                    params.add(paramText.substring(start, i).trim());
                    start = i + 1;
                }
            }
            params.add(paramText.substring(start).trim());
        }
        List<PsiMethod> matches = new ArrayList<>();
        for (PsiMethod method : psiClass.getMethods()) {
            if (!method.getName().equals(name)) {
                continue;
            }
            PsiParameter[] declared = method.getParameterList().getParameters();
            if (declared.length != params.size()) {
                continue;
            }
            boolean all = true;
            for (int i = 0; i < declared.length && all; i++) {
                all = typeMatchesToken(declared[i].getType(), params.get(i));
            }
            if (all) {
                matches.add(method);
            }
        }
        if (matches.size() != 1) {
            throw mismatch(anchor, matches.size() + " methods match in " + psiClass.getQualifiedName());
        }
        return matches.get(0);
    }

    private static PsiClass resolveClassPath(final PsiJavaFile file, final String classPart, final String anchor) {
        String[] segments = classPart.split("\\.");
        List<PsiClass> candidates = new ArrayList<>();
        for (PsiClass psiClass : PsiTreeUtil.findChildrenOfType(file, PsiClass.class)) {
            if (segments[0].equals(psiClass.getName()) && psiClass.getQualifiedName() != null) {
                candidates.add(psiClass);
            }
        }
        for (PsiClass top : file.getClasses()) {
            if (segments[0].equals(top.getName()) && !candidates.contains(top)) {
                candidates.add(top);
            }
        }
        for (int i = 1; i < segments.length; i++) {
            List<PsiClass> next = new ArrayList<>();
            for (PsiClass candidate : candidates) {
                PsiClass inner = candidate.findInnerClassByName(segments[i], false);
                if (inner != null) {
                    next.add(inner);
                }
            }
            candidates = next;
        }
        if (candidates.size() != 1) {
            throw mismatch(anchor, candidates.size() + " classes named '" + classPart + "' in " + file.getName());
        }
        return candidates.get(0);
    }

    static boolean typeMatchesToken(final PsiType type, final String token) {
        String erasedToken = eraseTypeArguments(token);
        Collection<String> spellings = new ArrayList<>();
        spellings.add(type.getPresentableText());
        spellings.add(type.getCanonicalText());
        spellings.add(simpleName(type.getCanonicalText()));
        PsiType erased = TypeConversionUtil.erasure(type);
        if (erased != null) {
            spellings.add(erased.getPresentableText());
            spellings.add(erased.getCanonicalText());
            spellings.add(simpleName(erased.getCanonicalText()));
        }
        for (String spelling : spellings) {
            if (spelling.equals(token) || eraseTypeArguments(spelling).equals(erasedToken)) {
                return true;
            }
        }
        return false;
    }

    private static String simpleName(final String canonical) {
        String erased = eraseTypeArguments(canonical);
        int dot = erased.lastIndexOf('.');
        return dot < 0 ? erased : erased.substring(dot + 1);
    }

    static String eraseTypeArguments(final String text) {
        StringBuilder out = new StringBuilder();
        int depth = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '<') {
                depth++;
            } else if (c == '>') {
                depth--;
            } else if (depth == 0 && !Character.isWhitespace(c)) {
                out.append(c);
            }
        }
        return out.toString();
    }

    private static DaemonException mismatch(final String anchor, final String detail) {
        return new DaemonException("ANCHOR_MISMATCH", "anchor '" + anchor + "' does not resolve to exactly one element: " + detail);
    }
}
