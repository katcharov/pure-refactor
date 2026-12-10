package com.mongodb.tools.refactorops.intellij;

import com.mongodb.tools.refactorops.RefactorException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// The IntelliJ IDEA install the daemon runs on: IDEA_HOME when set; otherwise the one standard install location that
// holds the build the engine is for (IntellijEngine.IDE_BUILD, read from the install's product-info.json).
final class IdeaInstall {

    private static final Pattern PRODUCT_CODE = Pattern.compile("\"productCode\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern BUILD_NUMBER = Pattern.compile("\"buildNumber\"\\s*:\\s*\"([^\"]+)\"");

    private IdeaInstall() {
    }

    static String fromEnvironment(final Map<String, String> environment) {
        String home = environment.get("IDEA_HOME");
        return home == null || home.isEmpty() ? null : home;
    }

    static Path discover(final Path userHome, final List<Path> systemRoots, final String build) throws RefactorException {
        Map<Path, String> found = new LinkedHashMap<>();
        for (Path candidate : candidates(userHome, systemRoots)) {
            String candidateBuild = buildOf(candidate);
            if (candidateBuild == null) {
                continue;
            }
            try {
                found.putIfAbsent(candidate.toRealPath(), candidateBuild);
            } catch (IOException e) {
                found.putIfAbsent(candidate, candidateBuild);
            }
        }
        List<Path> matching = new ArrayList<>();
        for (Map.Entry<Path, String> entry : found.entrySet()) {
            if (entry.getValue().equals(build)) {
                matching.add(entry.getKey());
            }
        }
        if (matching.size() == 1) {
            return matching.get(0);
        }
        StringBuilder seen = new StringBuilder();
        for (Map.Entry<Path, String> entry : found.entrySet()) {
            seen.append("\n  ").append(entry.getKey()).append(" (").append(entry.getValue()).append(")");
        }
        throw new RefactorException((matching.isEmpty() ? "no IntelliJ IDEA install of build " + build + " in the standard locations"
                : matching.size() + " IntelliJ IDEA installs of build " + build + " in the standard locations")
                + (found.isEmpty() ? " (none found at all)" : "; found:" + seen)
                + "\nset IDEA_HOME to the IntelliJ IDEA Community 2025.2 install (build " + build + ") the daemon should run on");
    }

    static List<Path> candidates(final Path userHome, final List<Path> systemRoots) {
        List<Path> candidates = new ArrayList<>();
        List<Path> applications = new ArrayList<>();
        for (Path root : systemRoots) {
            applications.add(root.resolve("Applications"));
        }
        applications.add(userHome.resolve("Applications"));
        for (Path dir : applications) {
            candidates.add(dir.resolve("IntelliJ IDEA Community Edition.app"));
            candidates.add(dir.resolve("IntelliJ IDEA CE.app"));
        }
        Path toolbox = userHome.resolve("Library/Application Support/JetBrains/Toolbox/apps");
        Path linuxToolbox = userHome.resolve(".local/share/JetBrains/Toolbox/apps");
        for (Path apps : List.of(toolbox, linuxToolbox)) {
            candidates.add(apps.resolve("intellij-idea-community-edition"));
            // The Toolbox 1.x layout: IDEA-C/<channel>/<build>/[IntelliJ IDEA CE.app]
            for (Path channel : children(apps.resolve("IDEA-C"))) {
                for (Path version : children(channel)) {
                    candidates.add(version);
                    candidates.addAll(children(version));
                }
            }
        }
        for (Path root : systemRoots) {
            for (Path dir : children(root.resolve("opt"))) {
                if (dir.getFileName().toString().startsWith("idea-IC") || dir.getFileName().toString().startsWith("idea-community")) {
                    candidates.add(dir);
                }
            }
            candidates.add(root.resolve("snap/intellij-idea-community/current"));
        }
        return candidates;
    }

    static String buildOf(final Path install) {
        for (Path info : List.of(install.resolve("Contents/Resources/product-info.json"), install.resolve("product-info.json"))) {
            if (!Files.isRegularFile(info)) {
                continue;
            }
            try {
                String json = new String(Files.readAllBytes(info), StandardCharsets.UTF_8);
                Matcher code = PRODUCT_CODE.matcher(json);
                Matcher build = BUILD_NUMBER.matcher(json);
                if (code.find() && build.find()) {
                    return code.group(1) + "-" + build.group(1);
                }
            } catch (IOException e) {
                return null;
            }
        }
        return null;
    }

    private static List<Path> children(final Path dir) {
        List<Path> children = new ArrayList<>();
        if (!Files.isDirectory(dir)) {
            return children;
        }
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir)) {
            for (Path child : stream) {
                if (Files.isDirectory(child)) {
                    children.add(child);
                }
            }
        } catch (IOException e) {
            return children;
        }
        children.sort(null);
        return children;
    }
}
