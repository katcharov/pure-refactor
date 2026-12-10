package com.mongodb.tools.intellijrefactor.daemon;

import com.mongodb.tools.intellijrefactor.GenerationSettings;

// The behaviour settings of the op that is running (Refactor-Engine-Config keys whose value changes what an op accepts
// or produces; a record made before a key existed replays the behaviour of then).
final class OpModes {

    private static volatile boolean nonJavaIdeRewrite = true;
    private static volatile boolean groovyInfo = true;
    private static volatile boolean apiGuard = true;

    private OpModes() {
    }

    static void begin(final GenerationSettings generation) {
        nonJavaIdeRewrite = generation.nonJavaIdeRewrite();
        groovyInfo = generation.groovyUnverifiedInfo();
        apiGuard = generation.apiGuardInternalPackages();
    }

    static boolean nonJavaIdeRewrite() {
        return nonJavaIdeRewrite;
    }

    // Whether public API (see ApiGuard) may not be deleted, renamed or have its signature changed by an op (api-
    // guard=internal-packages).
    static boolean apiGuard() {
        return apiGuard;
    }

    // Whether Groovy usages an op cannot verify are recorded as info instead of refusing (groovy-unverified=info).
    static boolean groovyInfo() {
        return groovyInfo;
    }
}
