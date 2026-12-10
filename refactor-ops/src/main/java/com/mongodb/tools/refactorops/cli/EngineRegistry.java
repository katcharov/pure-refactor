package com.mongodb.tools.refactorops.cli;

import com.mongodb.tools.refactorops.EchoEngine;
import com.mongodb.tools.refactorops.RefactorEngine;
import com.mongodb.tools.refactorops.RefactorException;
import com.mongodb.tools.refactorops.intellij.IntellijEngine;

/** Engines by name: intellij (real refactorings) and echo (a literal-rename test double). */
public final class EngineRegistry {

    private EngineRegistry() {
    }

    public static RefactorEngine create(final String name) throws RefactorException {
        switch (name) {
            case IntellijEngine.NAME:
                return new IntellijEngine();
            case EchoEngine.NAME:
                return new EchoEngine();
            default:
                throw new RefactorException("unknown engine '" + name + "' (known: " + IntellijEngine.NAME + ", " + EchoEngine.NAME + ")");
        }
    }
}
