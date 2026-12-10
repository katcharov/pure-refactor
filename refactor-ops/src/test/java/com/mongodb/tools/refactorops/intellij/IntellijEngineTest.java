package com.mongodb.tools.refactorops.intellij;

import com.mongodb.tools.refactorops.RefactorException;
import com.mongodb.tools.refactorops.RefactorOp;
import com.mongodb.tools.refactorops.UnsupportedOpException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class IntellijEngineTest {

    @Test
    void nameAndVersionAreStable(@TempDir final Path dir) throws Exception {
        IntellijEngine engine = new IntellijEngine(dir, dir);
        assertEquals("intellij", engine.name());
        assertEquals("0.6.1", engine.version());
    }

    @Test
    void configDigestIsUnresolvedUntilTheDaemonHasAnswered(@TempDir final Path dir) throws Exception {
        assertEquals(IntellijEngine.UNRESOLVED_DIGEST, new IntellijEngine(dir, dir).configDigest());
    }

    @Test
    void theSettingsSentAreTheAdoptedRecordsOnly(@TempDir final Path dir) throws Exception {
        IntellijEngine engine = new IntellijEngine(dir, dir);
        assertEquals(Collections.emptyMap(), engine.settings());
        engine.adoptRecordedConfig("model=static;lang=JDK_1_8;editorconfig-plugin=on;nullable=org.example.Nullable;"
                + "notnull=ide-default;extract-annotations=off;method-parameters-wrap=chop-down-if-long;lparen-newline=on;"
                + "classpath=0123456789abcdef");
        Map<String, Object> expected = new LinkedHashMap<>();
        expected.put("languageLevel", "JDK_1_8");
        expected.put("nullable", "org.example.Nullable");
        expected.put("notNull", "ide-default");
        expected.put("methodParametersWrap", "chop-down-if-long");
        expected.put("methodParametersLparenOnNewLine", "on");
        expected.put("importCleanup", "op-made-unused");
        expected.put("codeStyleScope", "per-lookup");
        expected.put("constantConditions", "literals");
        expected.put("inlineParameter", "inspection");
        expected.put("nonJavaUsages", "refuse");
        expected.put("kotlinRoots", "off");
        expected.put("apiGuard", "off");
        expected.put("producedStyle", "off");
        expected.put("groovyUsages", "refuse");
        expected.put("unnecessaryReturn", "off");
        expected.put("rparenAfterDelete", "off");
        expected.put("lambdaScope", "off");
        expected.put("blockBlankLines", "off");
        expected.put("realignAfterDelete", "off");
        expected.put("foreignOverriders", "off");
        expected.put("groovyLayout", "off");
        expected.put("conditionalToIf", "code-style");
        expected.put("inlineStaticImports", "qualified");
        expected.put("jdk", "unstated");
        assertEquals(expected, engine.settings(), "a record without imports= replays each op's import handling of then");
        engine.adoptRecordedConfig("model=static;lang=JDK_1_8;editorconfig-plugin=on;nullable=ide-default;notnull=ide-default;"
                + "extract-annotations=off;method-parameters-wrap=code-style;lparen-newline=code-style;imports=unused-in-changed-files;"
                + "code-style=op-file;classpath=0123456789abcdef");
        assertEquals("unused-in-changed-files", engine.settings().get("importCleanup"));
        assertEquals("op-file", engine.settings().get("codeStyleScope"));
        engine.adoptRecordedConfig(null);
        assertEquals(Collections.emptyMap(), engine.settings());
        assertThrows(RefactorException.class, () -> engine.adoptRecordedConfig("model=static;lang"));
    }

    @Test
    void refusesOpsItDoesNotImplement() throws Exception {
        RefactorOp op = RefactorOp.listFromJson("[{\"op\":\"replace_duplicates\",\"file\":\"f\",\"anchor\":\"A\",\"range\":[1,1,1,1]}]").get(0);
        assertThrows(UnsupportedOpException.class, () -> IntellijEngine.requireSupported(op));
    }

    @Test
    void implementsTheDeletionAndSimplificationOps() throws Exception {
        for (String kind : new String[] {"safe_delete", "simplify_literal_condition", "inline_field"}) {
            RefactorOp op = RefactorOp.listFromJson("[{\"op\":\"" + kind + "\",\"file\":\"f\",\"anchor\":\"A\",\"range\":[1,1,1,1]}]").get(0);
            IntellijEngine.requireSupported(op);
        }
    }
}
