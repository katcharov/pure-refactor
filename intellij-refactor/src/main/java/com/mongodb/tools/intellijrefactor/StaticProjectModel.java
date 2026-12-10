package com.mongodb.tools.intellijrefactor;

import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.LanguageLevelUtil;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.project.ModuleListener;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ex.ProjectManagerEx;
import com.intellij.openapi.projectRoots.Sdk;
import com.intellij.openapi.roots.ContentEntry;
import com.intellij.openapi.roots.LanguageLevelProjectExtension;
import com.intellij.openapi.roots.LibraryOrderEntry;
import com.intellij.openapi.roots.ModuleRootManager;
import com.intellij.openapi.roots.OrderEntry;
import com.intellij.openapi.roots.OrderRootType;
import com.intellij.openapi.roots.ProjectRootManager;
import com.intellij.openapi.roots.SourceFolder;
import com.intellij.openapi.roots.libraries.Library;
import com.intellij.util.messages.MessageBusConnection;
import com.mongodb.tools.intellijrefactor.daemon.DaemonException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * The daemon's project model: IntelliJ's own JPS project files, written next to the repo (<repo>-ide-project, not
 * inside it) and then opened.
 */
public final class StaticProjectModel {

    public static final String MODULE_NAME = "refactor-target";
    public static final String LIBRARY_NAME = "gradle-classpath";

    private static final List<String> BUILD_OUTPUT_DIRS = List.of(".gradle", ".kotlin", "build", "out");
    private static final Pattern PACKAGE = Pattern.compile("^\\s*package\\s+([\\w.]+)\\s*;", Pattern.MULTILINE);

    private StaticProjectModel() {
    }

    /** The model a commit's tree and classpath determine. */
    public static final class Spec {
        final Path repo;
        final List<Path> productionRoots;
        final List<Path> testRoots;
        final List<Path> excludes;
        final List<Path> jars;
        final String languageLevel;

        Spec(final Path repo, final List<Path> productionRoots, final List<Path> testRoots, final List<Path> excludes,
                final List<Path> jars, final String languageLevel) {
            this.repo = repo;
            this.productionRoots = productionRoots;
            this.testRoots = testRoots;
            this.excludes = excludes;
            this.jars = jars;
            this.languageLevel = languageLevel;
        }

        public String languageLevel() {
            return languageLevel;
        }

        public List<Path> jars() {
            return jars;
        }

        public List<Path> sourceRoots() {
            List<Path> all = new ArrayList<>(productionRoots);
            all.addAll(testRoots);
            return all;
        }

        /** Canonical text of the model, comparable with describeLoaded. */
        public String describe() {
            StringBuilder out = new StringBuilder();
            out.append("module=").append(MODULE_NAME).append('\n');
            out.append("content=").append(fileUrl(repo)).append('\n');
            for (Path root : productionRoots) {
                out.append("source=").append(fileUrl(root)).append('\n');
            }
            for (Path root : testRoots) {
                out.append("test=").append(fileUrl(root)).append('\n');
            }
            for (Path exclude : excludes) {
                out.append("exclude=").append(fileUrl(exclude)).append('\n');
            }
            out.append("sdk=inherited:").append(ProjectJdk.JDK_NAME).append('\n');
            out.append("languageLevel=").append(languageLevel).append('\n');
            out.append("library=").append(LIBRARY_NAME).append('\n');
            for (Path jar : jars) {
                out.append("jar=").append(jarUrl(jar)).append('\n');
            }
            return out.toString();
        }

        public String digest() {
            return sha256Hex(describe().getBytes(StandardCharsets.UTF_8)).substring(0, 16);
        }

        /**
         * Classes the opened project must resolve before it is usable, beyond the JDK's: the first top-level class of
         * the first source root (the project's own sources are indexed) and the first class of the first jar that has
         * one (the dependency library is indexed).
         */
        public List<String> probeClasses() {
            List<String> probes = new ArrayList<>();
            for (Path root : sourceRoots()) {
                String probe = firstSourceClass(root);
                if (probe != null) {
                    probes.add(probe);
                    break;
                }
            }
            for (Path jar : jars) {
                String probe = firstJarClass(jar);
                if (probe != null) {
                    probes.add(probe);
                    break;
                }
            }
            return probes;
        }

        public String summary() {
            return "digest=" + digest() + " sourceRoots=" + productionRoots.size() + " production + " + testRoots.size()
                    + " test, excludes=" + excludes.size() + ", classpath=" + jars.size() + " jars, languageLevel="
                    + languageLevel;
        }
    }

    /** The IDE project directory for repo and a model with this digest. */
    public static Path ideProjectDir(final Path repo, final String specDigest) {
        return repo.resolveSibling(repo.getFileName() + "-ide-project-" + specDigest.substring(0, 8));
    }

    public static Spec computeSpec(final Path repo, final BuildModel build, final String languageLevel, final boolean kotlinRoots) {
        TreeSet<String> production = new TreeSet<>();
        TreeSet<String> test = new TreeSet<>();
        for (BuildModel.SourceSet sourceSet : build.sourceSets()) {
            List<Path> candidates = new ArrayList<>();
            for (Path dir : sourceSet.dirs()) {
                if (dir.startsWith(repo) && !isUnderSkippedDirectory(repo, dir) && Files.isDirectory(dir)
                        && !candidates.contains(dir)) {
                    candidates.add(dir);
                }
            }
            for (Path candidate : candidates) {
                if (directlyOwnsSourceFile(candidate, candidates, kotlinRoots)) {
                    (sourceSet.production() ? production : test).add(candidate.toString());
                }
            }
        }
        TreeSet<String> excludes = new TreeSet<>();
        excludes.add(repo.resolve(".git").toString());
        for (Path dir : build.projectDirs()) {
            if (dir.startsWith(repo)) {
                for (String output : BUILD_OUTPUT_DIRS) {
                    excludes.add(dir.resolve(output).toString());
                }
            }
        }
        return new Spec(repo, toPaths(production), toPaths(test), toPaths(excludes), build.jars(), languageLevel);
    }

    private static List<Path> toPaths(final Set<String> sorted) {
        return sorted.stream().map(Path::of).collect(Collectors.toList());
    }

    private static boolean directlyOwnsSourceFile(final Path candidate, final List<Path> allCandidates, final boolean kotlinRoots) {
        try (Stream<Path> walk = Files.walk(candidate)) {
            return walk.anyMatch(path -> (path.getFileName().toString().endsWith(".java") || kotlinRoots && path.getFileName().toString().endsWith(".kt"))
                    && Files.isRegularFile(path)
                    && allCandidates.stream().noneMatch(other -> !other.equals(candidate) && other.startsWith(candidate)
                            && path.startsWith(other)));
        } catch (IOException e) {
            throw new DaemonException("MODEL_FAILED", "cannot walk " + candidate, e);
        }
    }

    static String firstSourceClass(final Path root) {
        List<Path> files;
        try (Stream<Path> walk = Files.walk(root)) {
            files = walk.filter(path -> path.getFileName().toString().endsWith(".java") && Files.isRegularFile(path))
                    .filter(path -> !path.getFileName().toString().equals("package-info.java")
                            && !path.getFileName().toString().equals("module-info.java"))
                    .sorted().collect(Collectors.toList());
        } catch (IOException e) {
            throw new DaemonException("MODEL_FAILED", "cannot walk " + root, e);
        }
        for (Path file : files) {
            String name = file.getFileName().toString();
            String simpleName = name.substring(0, name.length() - ".java".length());
            String pkg;
            try {
                // ISO-8859-1 decodes any bytes: only the ASCII package declaration matters here.
                Matcher matcher = PACKAGE.matcher(Files.readString(file, StandardCharsets.ISO_8859_1));
                pkg = matcher.find() ? matcher.group(1) : "";
            } catch (IOException e) {
                throw new DaemonException("MODEL_FAILED", "cannot read " + file, e);
            }
            String expectedDir = pkg.replace('.', '/');
            Path parent = root.relativize(file).getParent();
            if ((parent == null ? "" : parent.toString().replace('\\', '/')).equals(expectedDir)) {
                return pkg.isEmpty() ? simpleName : pkg + "." + simpleName;
            }
        }
        return null;
    }

    static String firstJarClass(final Path jar) {
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            return zip.stream().map(ZipEntry::getName)
                    .filter(name -> name.endsWith(".class") && !name.startsWith("META-INF/") && !name.contains("$")
                            && !name.endsWith("module-info.class") && !name.endsWith("package-info.class"))
                    .sorted().findFirst()
                    .map(name -> name.substring(0, name.length() - ".class".length()).replace('/', '.'))
                    .orElse(null);
        } catch (IOException e) {
            DaemonLog.log("cannot read " + jar + " for a readiness probe: " + e);
            return null;
        }
    }

    // .git and any build-output directory are never part of the tree.
    static boolean isUnderSkippedDirectory(final Path repo, final Path path) {
        Path rel = repo.relativize(path);
        for (int i = 0; i < rel.getNameCount(); i++) {
            String name = rel.getName(i).toString();
            if (name.equals(".git") || BUILD_OUTPUT_DIRS.contains(name)) {
                return true;
            }
        }
        return false;
    }

    public static void write(final Spec spec, final Path ideDir) {
        StringBuilder iml = new StringBuilder();
        iml.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        iml.append("<module type=\"JAVA_MODULE\" version=\"4\">\n");
        iml.append("  <component name=\"NewModuleRootManager\" LANGUAGE_LEVEL=\"").append(spec.languageLevel)
                .append("\" inherit-compiler-output=\"true\">\n");
        iml.append("    <exclude-output />\n");
        iml.append("    <content url=\"").append(fileUrl(spec.repo)).append("\">\n");
        for (Path root : spec.productionRoots) {
            iml.append("      <sourceFolder url=\"").append(fileUrl(root)).append("\" isTestSource=\"false\" />\n");
        }
        for (Path root : spec.testRoots) {
            iml.append("      <sourceFolder url=\"").append(fileUrl(root)).append("\" isTestSource=\"true\" />\n");
        }
        for (Path exclude : spec.excludes) {
            iml.append("      <excludeFolder url=\"").append(fileUrl(exclude)).append("\" />\n");
        }
        iml.append("    </content>\n");
        iml.append("    <orderEntry type=\"inheritedJdk\" />\n");
        iml.append("    <orderEntry type=\"sourceFolder\" forTests=\"false\" />\n");
        iml.append("    <orderEntry type=\"library\" name=\"").append(LIBRARY_NAME).append("\" level=\"project\" />\n");
        iml.append("  </component>\n");
        iml.append("</module>");

        String modules = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<project version=\"4\">\n"
                + "  <component name=\"ProjectModuleManager\">\n"
                + "    <modules>\n"
                + "      <module fileurl=\"file://$PROJECT_DIR$/" + MODULE_NAME + ".iml\" filepath=\"$PROJECT_DIR$/" + MODULE_NAME + ".iml\" />\n"
                + "    </modules>\n"
                + "  </component>\n"
                + "</project>";
        String misc = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<project version=\"4\">\n"
                + "  <component name=\"ProjectRootManager\" version=\"2\" languageLevel=\"" + spec.languageLevel
                + "\" default=\"false\" project-jdk-name=\"" + ProjectJdk.JDK_NAME + "\" project-jdk-type=\"JavaSDK\">\n"
                + "    <output url=\"file://$PROJECT_DIR$/out\" />\n"
                + "  </component>\n"
                + "</project>";
        StringBuilder library = new StringBuilder();
        library.append("<component name=\"libraryTable\">\n");
        library.append("  <library name=\"").append(LIBRARY_NAME).append("\">\n");
        library.append("    <CLASSES>\n");
        for (Path jar : spec.jars) {
            library.append("      <root url=\"").append(jarUrl(jar)).append("\" />\n");
        }
        library.append("    </CLASSES>\n");
        library.append("    <JAVADOC />\n");
        library.append("    <SOURCES />\n");
        library.append("  </library>\n");
        library.append("</component>");
        try {
            Files.createDirectories(ideDir.resolve(".idea").resolve("libraries"));
            Files.writeString(ideDir.resolve(".idea").resolve(".gitignore"), "# Default ignored files\n/shelf/\n/workspace.xml\n");
            Files.writeString(ideDir.resolve(MODULE_NAME + ".iml"), iml);
            Files.writeString(ideDir.resolve(".idea").resolve("modules.xml"), modules);
            Files.writeString(ideDir.resolve(".idea").resolve("misc.xml"), misc);
            Files.writeString(ideDir.resolve(".idea").resolve("libraries").resolve("gradle_classpath.xml"), library);
        } catch (IOException e) {
            throw new DaemonException("MODEL_FAILED", "cannot write the project model to " + ideDir, e);
        }
        DaemonLog.log("wrote the static project model to " + ideDir + " (digest=" + spec.digest() + ")");
    }

    /**
     * Opens the written project (never ProjectUtil.openOrImport, which runs the project-open processors that auto-
     * import a build) and waits, bounded, for its module to load: openProject can return before the modules are.
     */
    public static Project open(final Path ideDir, final long budgetMs) {
        Project project = ProjectManagerEx.getInstanceEx().openProject(ideDir, OpenProjectTask.build());
        if (project == null) {
            throw new DaemonException("MODEL_FAILED", "openProject returned null for " + ideDir);
        }
        DaemonLog.log("opened static project " + ideDir.getFileName() + " at " + ideDir + "; modules present at return: "
                + ModuleManager.getInstance(project).getModules().length);
        awaitModuleLoaded(project, budgetMs);
        return project;
    }

    private static void awaitModuleLoaded(final Project project, final long budgetMs) {
        CountDownLatch loaded = new CountDownLatch(1);
        MessageBusConnection connection = project.getMessageBus().connect();
        try {
            connection.subscribe(ModuleListener.TOPIC, new ModuleListener() {
                @Override
                public void modulesAdded(final Project p, final List<? extends Module> modules) {
                    loaded.countDown();
                }
            });
            if (ModuleManager.getInstance(project).findModuleByName(MODULE_NAME) == null) {
                try {
                    loaded.await(budgetMs, TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new DaemonException("INTERRUPTED", "interrupted while waiting for the module to load");
                }
            }
        } finally {
            connection.disconnect();
        }
        if (ModuleManager.getInstance(project).findModuleByName(MODULE_NAME) == null) {
            throw new DaemonException("MODEL_FAILED", "module '" + MODULE_NAME + "' did not load within " + budgetMs + "ms");
        }
        DaemonLog.log("module '" + MODULE_NAME + "' is loaded");
    }

    /** The loaded model, in the same canonical text as Spec.describe(). */
    public static String describeLoaded(final Project project) {
        return ReadAction.compute(() -> {
            StringBuilder out = new StringBuilder();
            Module[] modules = ModuleManager.getInstance(project).getModules();
            if (modules.length != 1) {
                return "modules=" + modules.length;
            }
            Module module = modules[0];
            out.append("module=").append(module.getName()).append('\n');
            ModuleRootManager roots = ModuleRootManager.getInstance(module);
            for (ContentEntry entry : roots.getContentEntries()) {
                out.append("content=").append(entry.getUrl()).append('\n');
                List<String> production = new ArrayList<>();
                List<String> tests = new ArrayList<>();
                for (SourceFolder folder : entry.getSourceFolders()) {
                    (folder.isTestSource() ? tests : production).add(folder.getUrl());
                }
                Collections.sort(production);
                Collections.sort(tests);
                production.forEach(url -> out.append("source=").append(url).append('\n'));
                tests.forEach(url -> out.append("test=").append(url).append('\n'));
                // Explicit exclude folders only: the inherited compiler output is excluded implicitly.
                List<String> excludes = new ArrayList<>();
                for (com.intellij.openapi.roots.ExcludeFolder folder : entry.getExcludeFolders()) {
                    excludes.add(folder.getUrl());
                }
                Collections.sort(excludes);
                excludes.forEach(url -> out.append("exclude=").append(url).append('\n'));
            }
            Sdk projectSdk = ProjectRootManager.getInstance(project).getProjectSdk();
            out.append("sdk=").append(roots.isSdkInherited() ? "inherited:" : "explicit:")
                    .append(projectSdk == null ? "null" : projectSdk.getName()).append('\n');
            out.append("languageLevel=").append(LanguageLevelUtil.getEffectiveLanguageLevel(module).name()).append('\n');
            if (LanguageLevelProjectExtension.getInstance(project).getLanguageLevel() != LanguageLevelUtil.getEffectiveLanguageLevel(module)) {
                out.append("projectLanguageLevel=").append(LanguageLevelProjectExtension.getInstance(project).getLanguageLevel()).append('\n');
            }
            for (OrderEntry entry : roots.getOrderEntries()) {
                if (entry instanceof LibraryOrderEntry) {
                    Library library = ((LibraryOrderEntry) entry).getLibrary();
                    out.append("library=").append(((LibraryOrderEntry) entry).getLibraryName()).append('\n');
                    if (library != null) {
                        for (String url : library.getUrls(OrderRootType.CLASSES)) {
                            out.append("jar=").append(url).append('\n');
                        }
                    }
                }
            }
            return out.toString();
        });
    }

    static String fileUrl(final Path path) {
        return "file://" + path;
    }

    static String jarUrl(final Path path) {
        return "jar://" + path + "!/";
    }

    /** First 16 hex chars of SHA-256 over the sorted jar file names, each followed by a newline. */
    public static String jarsDigest(final List<Path> jars) {
        TreeSet<String> names = new TreeSet<>();
        for (Path jar : jars) {
            names.add(jar.getFileName().toString());
        }
        StringBuilder text = new StringBuilder();
        for (String name : names) {
            text.append(name).append('\n');
        }
        return sha256Hex(text.toString().getBytes(StandardCharsets.UTF_8)).substring(0, 16);
    }

    static String sha256Hex(final byte[] bytes) {
        try {
            return hex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static String hex(final byte[] bytes) {
        StringBuilder out = new StringBuilder();
        for (byte b : bytes) {
            out.append(String.format("%02x", b));
        }
        return out.toString();
    }
}
