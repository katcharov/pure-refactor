package com.mongodb.tools.intellijrefactor.daemon;

import com.intellij.openapi.util.TextRange;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.util.PsiTreeUtil;
import org.jetbrains.plugins.groovy.lang.psi.GroovyFileBase;
import org.jetbrains.plugins.groovy.lang.psi.api.statements.arguments.GrArgumentList;
import org.jetbrains.plugins.groovy.lang.psi.api.statements.params.GrParameterList;
import org.jetbrains.plugins.groovy.lang.psi.impl.PsiImplUtil;

import java.util.Arrays;
import java.util.List;

// The Groovy PSI that groovy-layout=on needs for rparen-after-delete and realign-after-delete in a Groovy file (bundled
// Groovy plugin): a call's GrArgumentList and a declaration's GrParameterList take the places of Java's
// PsiExpressionList and PsiParameterList, and a line break inside them may be a Groovy new-line token (mNLS) next to
// whitespace, both in TokenSets.WHITE_SPACES_SET (PsiImplUtil.isWhiteSpaceOrNls(PsiElement)).
final class GroovyLayout {

    private GroovyLayout() {
    }

    static boolean isGroovy(final PsiFile file) {
        return file instanceof GroovyFileBase;
    }

    static boolean isListRparen(final PsiElement leaf) {
        PsiElement parent = leaf.getParent();
        if (parent instanceof GrArgumentList) {
            return ((GrArgumentList) parent).getRightParen() == leaf;
        }
        return parent instanceof GrParameterList && ((GrParameterList) parent).getRParen() == leaf;
    }

    static boolean isList(final PsiElement element) {
        return element instanceof GrArgumentList || element instanceof GrParameterList;
    }

    static boolean isCall(final PsiElement list) {
        return list instanceof GrArgumentList;
    }

    static List<PsiElement> elements(final PsiElement list) {
        return list instanceof GrArgumentList ? Arrays.asList(((GrArgumentList) list).getAllArguments())
                : Arrays.asList(((GrParameterList) list).getParameters());
    }

    // The whitespace and new-line leaves right before element, as one range; null if there are none.
    static TextRange whitespaceBefore(final PsiElement element) {
        PsiElement first = null;
        for (PsiElement leaf = PsiTreeUtil.prevLeaf(element); PsiImplUtil.isWhiteSpaceOrNls(leaf); leaf = PsiTreeUtil.prevLeaf(leaf)) {
            first = leaf;
        }
        return first == null ? null : new TextRange(first.getTextRange().getStartOffset(), element.getTextRange().getStartOffset());
    }
}
