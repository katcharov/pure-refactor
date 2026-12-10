package com.mongodb.tools.refactorops.intellij;

import com.mongodb.tools.refactorops.RefactorException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IdeaInstallTest {

    private static final String BUILD = IntellijEngine.IDE_BUILD;

    @TempDir
    Path dir;

    @Test
    void ideaHomeFromTheEnvironmentWins() {
        assertEquals("/x", IdeaInstall.fromEnvironment(Map.of("IDEA_HOME", "/x")));
        assertNull(IdeaInstall.fromEnvironment(Map.of()));
        assertNull(IdeaInstall.fromEnvironment(Map.of("IDEA_HOME", "")));
    }

    @Test
    void findsTheOneInstallOfTheBuild() throws Exception {
        Path home = Files.createDirectories(dir.resolve("home"));
        Path root = Files.createDirectories(dir.resolve("root"));
        Path wanted = mac(home.resolve("Applications/IntelliJ IDEA Community Edition.app"), "IC", "252.26830.84");
        mac(root.resolve("Applications/IntelliJ IDEA CE.app"), "IC", "252.99999.1");
        linux(root.resolve("opt/idea-IC-251.1"), "IC", "251.1");
        assertEquals(wanted.toRealPath(), IdeaInstall.discover(home, List.of(root), BUILD));
    }

    @Test
    void findsAToolboxOrLinuxInstall() throws Exception {
        Path home = Files.createDirectories(dir.resolve("home"));
        Path root = Files.createDirectories(dir.resolve("root"));
        Path wanted = linux(home.resolve(".local/share/JetBrains/Toolbox/apps/IDEA-C/ch-0/252.26830.84"), "IC", "252.26830.84");
        assertEquals(wanted.toRealPath(), IdeaInstall.discover(home, List.of(root), BUILD));
    }

    @Test
    void refusesNoneOrSeveralNamingWhatItFound() throws Exception {
        Path home = Files.createDirectories(dir.resolve("home"));
        Path root = Files.createDirectories(dir.resolve("root"));
        Path other = mac(root.resolve("Applications/IntelliJ IDEA CE.app"), "IC", "252.99999.1");
        RefactorException none = assertThrows(RefactorException.class, () -> IdeaInstall.discover(home, List.of(root), BUILD));
        assertTrue(none.getMessage().contains("no IntelliJ IDEA install of build " + BUILD), none.getMessage());
        assertTrue(none.getMessage().contains(other.toRealPath() + " (IC-252.99999.1)"), none.getMessage());
        assertTrue(none.getMessage().contains("set IDEA_HOME"), none.getMessage());
        mac(home.resolve("Applications/IntelliJ IDEA Community Edition.app"), "IC", "252.26830.84");
        linux(root.resolve("opt/idea-IC-252.26830.84"), "IC", "252.26830.84");
        RefactorException several = assertThrows(RefactorException.class, () -> IdeaInstall.discover(home, List.of(root), BUILD));
        assertTrue(several.getMessage().contains("2 IntelliJ IDEA installs of build " + BUILD), several.getMessage());
        RefactorException empty = assertThrows(RefactorException.class,
                () -> IdeaInstall.discover(dir.resolve("nohome"), List.of(dir.resolve("noroot")), BUILD));
        assertTrue(empty.getMessage().contains("none found at all"), empty.getMessage());
    }

    @Test
    void anUltimateInstallOfTheSameBuildNumberIsNotIt() throws Exception {
        Path home = Files.createDirectories(dir.resolve("home"));
        mac(home.resolve("Applications/IntelliJ IDEA CE.app"), "IU", "252.26830.84");
        assertThrows(RefactorException.class, () -> IdeaInstall.discover(home, List.of(), BUILD));
    }

    private static Path mac(final Path app, final String code, final String build) throws Exception {
        info(app.resolve("Contents/Resources/product-info.json"), code, build);
        return app;
    }

    private static Path linux(final Path install, final String code, final String build) throws Exception {
        info(install.resolve("product-info.json"), code, build);
        return install;
    }

    private static void info(final Path file, final String code, final String build) throws Exception {
        Files.createDirectories(file.getParent());
        Files.write(file, ("{\n  \"name\": \"IntelliJ IDEA\",\n  \"version\": \"2025.2\",\n  \"buildNumber\": \"" + build
                + "\",\n  \"productCode\": \"" + code + "\"\n}\n").getBytes(StandardCharsets.UTF_8));
    }
}
