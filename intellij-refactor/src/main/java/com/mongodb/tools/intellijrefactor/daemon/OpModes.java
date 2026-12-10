package com.mongodb.tools.intellijrefactor.daemon;

import com.mongodb.tools.intellijrefactor.GenerationSettings;

// The behaviour settings of the op that is running (Refactor-Engine-Config keys whose value changes what an op accepts
// or produces; a record made before a key existed replays the behaviour of then).
final class OpModes {

    private static volatile boolean jlsConstants = true;
    private static volatile boolean inlineParameterByHandler = true;
    private static volatile boolean nonJavaIdeRewrite = true;
    private static volatile boolean groovyInfo = true;
    private static volatile boolean producedStyle = true;
    private static volatile boolean apiGuard = true;
    private static volatile boolean unnecessaryReturn = true;
    private static volatile boolean rparenJoinLines = true;

    private static volatile boolean lambdaScopeInterior = true;

    private static volatile boolean blockBlankLinesFormatter = true;

    private static volatile boolean blockBlankLinesSkipEmpty = true;

    private static volatile boolean realignAfterDeleteFormatter = true;

    private static volatile boolean foreignOverridersKotlin = true;

    private static volatile boolean groovyLayout = true;

    private static volatile boolean conditionalToIfBraces = true;

    private static volatile boolean inlineStaticImportsSource = true;

    private OpModes() {
    }

    static void begin(final GenerationSettings generation) {
        foreignOverridersKotlin = generation.foreignOverridersKotlin();
        groovyLayout = generation.groovyLayout();
        conditionalToIfBraces = generation.conditionalToIfBraces();
        inlineStaticImportsSource = generation.inlineStaticImportsSource();
        realignAfterDeleteFormatter = generation.realignAfterDeleteFormatter();
        blockBlankLinesFormatter = generation.blockBlankLinesFormatter();
        blockBlankLinesSkipEmpty = generation.blockBlankLinesSkipEmpty();
        lambdaScopeInterior = generation.lambdaScopeInterior();
        jlsConstants = generation.jlsConstantConditions();
        inlineParameterByHandler = generation.inlineParameterByHandler();
        nonJavaIdeRewrite = generation.nonJavaIdeRewrite();
        groovyInfo = generation.groovyUnverifiedInfo();
        producedStyle = generation.producedStyleFixes();
        apiGuard = generation.apiGuardInternalPackages();
        unnecessaryReturn = generation.unnecessaryReturnFix();
        rparenJoinLines = generation.rparenJoinLines();
    }

    static boolean nonJavaIdeRewrite() {
        return nonJavaIdeRewrite;
    }

    static boolean inlineParameterByHandler() {
        return inlineParameterByHandler;
    }

    static boolean jlsConstants() {
        return jlsConstants;
    }

    // Whether public API (see ApiGuard) may not be deleted, renamed or have its signature changed by an op (api-
    // guard=internal-packages).
    static boolean apiGuard() {
        return apiGuard;
    }

    static boolean producedStyle() {
        return producedStyle;
    }

    static boolean unnecessaryReturn() {
        return unnecessaryReturn;
    }

    // Whether IntelliJ's Join Lines joins a ) an op's deletion left alone on a line (rparen-after-delete=join-lines, see
    // RparenJoin).
    static boolean rparenJoinLines() {
        return rparenJoinLines;
    }

    // Whether a lambda counts as changed by an op only when an edit of the op lies inside it (a deletion right before or
    // after it does not) (lambda-scope=interior).
    static boolean lambdaScopeInterior() {
        return lambdaScopeInterior;
    }

    // Whether IntelliJ's formatter, with keep-blank-lines 0, takes the blank line out of the whitespace an op's deletion
    // left right after a block's opening brace or before its closing brace (block-blank-lines=formatter).
    static boolean blockBlankLinesFormatter() {
        return blockBlankLinesFormatter;
    }

    static boolean blockBlankLinesSkipEmpty() {
        return blockBlankLinesSkipEmpty;
    }

    // Whether IntelliJ's formatter, with the list's alignment on, puts a parameter or argument of a hand-aligned list
    // back under the first one after an op deleted the element before it (realign-after-delete=formatter).
    static boolean realignAfterDeleteFormatter() {
        return realignAfterDeleteFormatter;
    }

    static boolean foreignOverridersKotlin() {
        return foreignOverridersKotlin;
    }

    // Whether rparen-after-delete and realign-after-delete also work in Groovy files (groovy-layout=on).
    static boolean groovyLayout() {
        return groovyLayout;
    }

    static boolean conditionalToIfBraces() {
        return conditionalToIfBraces;
    }

    static boolean inlineStaticImportsSource() {
        return inlineStaticImportsSource;
    }

    // Whether Groovy usages an op cannot verify are recorded as info instead of refusing (groovy-unverified=info).
    static boolean groovyInfo() {
        return groovyInfo;
    }
}
