package com.mongodb.tools.refactorops.intellij;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

// The engine version is stated twice, once per build; a record is stamped with this side's, the daemon's must be the
// same.
class EngineVersionTest {

    @Test
    void theDaemonStatesTheSameVersion() throws Exception {
        Path starter = Path.of("../intellij-refactor/src/main/java/com/mongodb/tools/intellijrefactor/daemon/RefactorDaemonStarter.java");
        String source = new String(Files.readAllBytes(starter), StandardCharsets.UTF_8);
        Matcher matcher = Pattern.compile("public static final String VERSION = \"([^\"]+)\";").matcher(source);
        assertTrue(matcher.find(), "no VERSION in " + starter);
        assertEquals(IntellijEngine.VERSION, matcher.group(1), "IntellijEngine.VERSION and RefactorDaemonStarter.VERSION");
    }

    @Test
    void theDaemonBuildRequiresTheSameIdeBuild() throws Exception {
        Path build = Path.of("../intellij-refactor/build.gradle.kts");
        String source = new String(Files.readAllBytes(build), StandardCharsets.UTF_8);
        Matcher matcher = Pattern.compile("val REQUIRED_IDE_BUILD = \"([^\"]+)\"").matcher(source);
        assertTrue(matcher.find(), "no REQUIRED_IDE_BUILD in " + build);
        assertEquals(IntellijEngine.IDE_BUILD, matcher.group(1), "IntellijEngine.IDE_BUILD and build.gradle.kts REQUIRED_IDE_BUILD");
    }
}
