package com.mongodb.tools.intellijrefactor;

import com.intellij.pom.java.LanguageLevel;
import com.mongodb.tools.intellijrefactor.daemon.DaemonException;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The target repo's Gradle build, read by running the repo's own ./gradlew once, as an ordinary external process, with
 * refactor-model.init.gradle; cached in <cacheDir>/gradle-model-<hash>.txt, keyed by a hash of every build file that
 * could change the answer.
 */
public final class GradleBuildModel implements BuildModel {

    private static final String INIT_SCRIPT = "refactor-model.init.gradle";
    private static final String TASK = "printRefactorModel";
    private static final String CACHE_FORMAT = "gradle-model-2";
    private static final String CLASSPATH = "REFACTOR_CP";
    private static final String CLASSPATH_ERROR = "REFACTOR_CP_ERROR";
    private static final String PROJECT = "REFACTOR_PROJECT";
    private static final String LEVEL = "REFACTOR_LEVEL";
    private static final String SOURCES = "REFACTOR_SOURCES";
    // Below the daemon's default request timeout (10 minutes), so a hung model read fails its request instead of
    // outliving it.
    private static final long GRADLE_TIMEOUT_MINUTES = 8;

    private final List<Path> jars;
    private final List<SourceSet> sourceSets;
    private final List<Path> projectDirs;
    private final String languageLevel;

    private GradleBuildModel(final List<Path> jars, final List<SourceSet> sourceSets, final List<Path> projectDirs,
            final String languageLevel) {
        this.jars = List.copyOf(jars);
        this.sourceSets = List.copyOf(sourceSets);
        this.projectDirs = List.copyOf(projectDirs);
        this.languageLevel = languageLevel;
    }

    @Override
    public List<Path> jars() {
        return jars;
    }

    @Override
    public List<SourceSet> sourceSets() {
        return sourceSets;
    }

    @Override
    public List<Path> projectDirs() {
        return projectDirs;
    }

    @Override
    public String languageLevel() {
        return languageLevel;
    }

    static GradleBuildModel load(final Path repo, final Path cacheDir) {
        Path cached = cacheDir.resolve("gradle-model-" + buildFilesDigest(repo) + ".txt");
        if (Files.isRegularFile(cached)) {
            GradleBuildModel model = parse(repo, readLines(cached));
            List<Path> missing = model.jars.stream().filter(jar -> !Files.isRegularFile(jar)).collect(Collectors.toList());
            if (missing.isEmpty()) {
                DaemonLog.log("reusing the cached Gradle build model (" + model.jars.size() + " jars, " + cached.getFileName() + ")");
                return model;
            }
            DaemonLog.log("the cached build model " + cached.getFileName() + " names " + missing.size()
                    + " jar(s) that no longer exist (e.g. " + missing.get(0) + ") - re-reading the build");
        } else {
            DaemonLog.log("reading the Gradle build model (no cache entry " + cached.getFileName() + ")");
        }
        List<String> lines = relativized(repo, runGradle(repo, cacheDir));
        // A configuration that does not resolve would leave a model (and a record's classpath=) with jars missing.
        List<String> errors = lines.stream().filter(line -> line.startsWith(CLASSPATH_ERROR + "\t")).collect(Collectors.toList());
        if (!errors.isEmpty()) {
            throw new DaemonException("MODEL_FAILED", "the build could not resolve " + errors.size() + " classpath configuration(s), so the "
                    + "model would miss their jars; make them resolve (./gradlew in the repo) and retry:\n" + String.join("\n", errors));
        }
        try {
            Files.write(cached, lines, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new DaemonException("MODEL_FAILED", "cannot write " + cached, e);
        }
        return parse(repo, lines);
    }

    static GradleBuildModel parse(final Path repo, final List<String> lines) {
        TreeSet<Path> jars = new TreeSet<>();
        Map<String, Map<String, List<Path>>> sources = new LinkedHashMap<>();
        TreeSet<Path> projectDirs = new TreeSet<>();
        LanguageLevel lowest = null;
        for (String line : lines) {
            String[] fields = line.split("\t", -1);
            switch (fields[0]) {
                case CLASSPATH:
                    jars.add(Path.of(fields[1].trim()));
                    break;
                case CLASSPATH_ERROR:
                    DaemonLog.log("classpath resolution problem: " + line);
                    break;
                case PROJECT:
                    projectDirs.add(repo.resolve(fields[2]).normalize());
                    break;
                case LEVEL:
                    LanguageLevel level = LanguageLevel.parse(fields[2]);
                    if (level == null) {
                        DaemonLog.log("project " + fields[1] + " compiles for Java " + fields[2] + ", which this IntelliJ has no "
                                + "language level for - not counted for the model's language level");
                    } else if (lowest == null || level.isLessThan(lowest)) {
                        lowest = level;
                    }
                    break;
                case SOURCES:
                    sources.computeIfAbsent(fields[1], project -> new LinkedHashMap<>())
                            .computeIfAbsent(fields[2], name -> new ArrayList<>())
                            .add(repo.resolve(fields[3]).normalize());
                    break;
                default:
                    break;
            }
        }
        if (!projectDirs.contains(repo.normalize())) {
            throw new DaemonException("MODEL_FAILED", "the Gradle build at " + repo + " reports no project at " + repo
                    + " (projects at " + projectDirs + ")");
        }
        List<SourceSet> sourceSets = new ArrayList<>();
        sources.forEach((project, sets) -> sets.forEach((name, dirs) -> sourceSets.add(new SourceSet(project, name, dirs))));
        return new GradleBuildModel(new ArrayList<>(jars), sourceSets, new ArrayList<>(projectDirs),
                lowest == null ? null : lowest.name());
    }

    // The init script's marker lines, with every path inside repo made relative to it, and without jars that do not
    // exist (so a cached entry naming a missing jar means the jar went away since).
    static List<String> relativized(final Path repo, final List<String> output) {
        List<String> lines = new ArrayList<>();
        for (String line : output) {
            String[] fields = line.split("\t", -1);
            switch (fields[0]) {
                case PROJECT:
                    lines.add(fields[0] + "\t" + fields[1] + "\t" + relative(repo, fields[2]));
                    break;
                case SOURCES:
                    lines.add(fields[0] + "\t" + fields[1] + "\t" + fields[2] + "\t" + relative(repo, fields[3]));
                    break;
                case CLASSPATH:
                    if (Files.isRegularFile(Path.of(fields[1].trim()))) {
                        lines.add(line);
                    }
                    break;
                case CLASSPATH_ERROR:
                case LEVEL:
                    lines.add(line);
                    break;
                default:
                    break;
            }
        }
        return lines;
    }

    private static String relative(final Path repo, final String path) {
        Path absolute = Path.of(path).normalize();
        return absolute.startsWith(repo) ? repo.relativize(absolute).toString() : absolute.toString();
    }

    private static List<String> runGradle(final Path repo, final Path cacheDir) {
        Path script = cacheDir.resolve(INIT_SCRIPT);
        try (InputStream in = GradleBuildModel.class.getResourceAsStream("/" + INIT_SCRIPT)) {
            if (in == null) {
                throw new DaemonException("MODEL_FAILED", "missing resource " + INIT_SCRIPT);
            }
            Files.copy(in, script, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new DaemonException("MODEL_FAILED", "cannot write " + script, e);
        }
        Path gradlew = repo.resolve("gradlew");
        if (!Files.isExecutable(gradlew)) {
            throw new DaemonException("MODEL_FAILED", "the target repo's Gradle wrapper " + gradlew + " is not executable");
        }
        List<String> command = List.of(gradlew.toString(), "-q", "--init-script", script.toString(),
                "--project-cache-dir", cacheDir.resolve("gradle-project-cache").toString(), TASK);
        DaemonLog.log("running " + String.join(" ", command));
        long start = System.currentTimeMillis();
        Path output = cacheDir.resolve("gradle-model.out");
        Process process;
        try {
            process = new ProcessBuilder(command).directory(repo.toFile()).redirectErrorStream(true)
                    .redirectOutput(output.toFile()).start();
            if (!process.waitFor(GRADLE_TIMEOUT_MINUTES, TimeUnit.MINUTES)) {
                process.destroyForcibly();
                throw new DaemonException("MODEL_FAILED", "gradle did not finish within " + GRADLE_TIMEOUT_MINUTES + " minutes");
            }
        } catch (IOException e) {
            throw new DaemonException("MODEL_FAILED", "cannot run " + command, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DaemonException("INTERRUPTED", "interrupted while reading the build model");
        }
        List<String> lines = readLines(output);
        if (process.exitValue() != 0) {
            throw new DaemonException("MODEL_FAILED", "gradle exited with " + process.exitValue() + ": "
                    + String.join("\n", lines.subList(Math.max(0, lines.size() - 30), lines.size())));
        }
        DaemonLog.log("read the Gradle build model in " + (System.currentTimeMillis() - start) + "ms");
        return lines;
    }

    static String buildFilesDigest(final Path repo) {
        List<Path> files = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(repo)) {
            walk.filter(Files::isRegularFile)
                    .filter(path -> !StaticProjectModel.isUnderSkippedDirectory(repo, path))
                    .filter(path -> {
                        String rel = repo.relativize(path).toString().replace('\\', '/');
                        String name = path.getFileName().toString();
                        return name.endsWith(".gradle") || name.endsWith(".gradle.kts") || name.equals("gradle.properties")
                                || (rel.startsWith("gradle/") && name.endsWith(".toml")) || rel.startsWith("buildSrc/src/")
                                || rel.equals("gradle/wrapper/gradle-wrapper.properties");
                    })
                    .forEach(files::add);
        } catch (IOException e) {
            throw new DaemonException("MODEL_FAILED", "cannot walk " + repo, e);
        }
        files.sort((a, b) -> repo.relativize(a).toString().compareTo(repo.relativize(b).toString()));
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(CACHE_FORMAT.getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            for (Path file : files) {
                digest.update(repo.relativize(file).toString().replace('\\', '/').getBytes(StandardCharsets.UTF_8));
                digest.update((byte) 0);
                digest.update(Files.readAllBytes(file));
                digest.update((byte) 0);
            }
            return StaticProjectModel.hex(digest.digest()).substring(0, 16);
        } catch (IOException | NoSuchAlgorithmException e) {
            throw new DaemonException("MODEL_FAILED", "cannot hash the build files of " + repo, e);
        }
    }

    private static List<String> readLines(final Path file) {
        try {
            return Files.readAllLines(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new DaemonException("MODEL_FAILED", "cannot read " + file, e);
        }
    }
}
