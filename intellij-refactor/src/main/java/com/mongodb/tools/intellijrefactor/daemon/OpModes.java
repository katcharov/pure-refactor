package com.mongodb.tools.intellijrefactor.daemon;

import com.mongodb.tools.intellijrefactor.GenerationSettings;

// The behaviour settings of the op that is running (Refactor-Engine-Config keys whose value changes what an op accepts
// or produces; a record made before a key existed replays the behaviour of then).
final class OpModes {

    private static volatile boolean jlsConstants = true;
    private static volatile boolean inlineParameterByHandler = true;
    private static volatile boolean nonJavaIdeRewrite = true;
    private static volatile boolean groovyInfo = true;
    private static volatile boolean apiGuard = true;

    private static volatile boolean foreignOverridersKotlin = true;

    private static volatile boolean conditionalToIfBraces = true;

    private OpModes() {
    }

    static void begin(final GenerationSettings generation) {
        foreignOverridersKotlin = generation.foreignOverridersKotlin();
        conditionalToIfBraces = generation.conditionalToIfBraces();
        jlsConstants = generation.jlsConstantConditions();
        inlineParameterByHandler = generation.inlineParameterByHandler();
        nonJavaIdeRewrite = generation.nonJavaIdeRewrite();
        groovyInfo = generation.groovyUnverifiedInfo();
        apiGuard = generation.apiGuardInternalPackages();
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

    static boolean foreignOverridersKotlin() {
        return foreignOverridersKotlin;
    }

    static boolean conditionalToIfBraces() {
        return conditionalToIfBraces;
    }

    // Whether Groovy usages an op cannot verify are recorded as info instead of refusing (groovy-unverified=info).
    static boolean groovyInfo() {
        return groovyInfo;
    }
}
