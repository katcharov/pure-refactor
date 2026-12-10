package com.mongodb.tools.intellijrefactor.daemon;

import com.intellij.ide.plugins.PluginManagerCore;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.extensions.PluginId;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ex.ProjectManagerEx;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileVisitor;
import com.mongodb.tools.intellijrefactor.DaemonLog;
import com.mongodb.tools.intellijrefactor.Edt;
import com.mongodb.tools.intellijrefactor.BuildModel;
import com.mongodb.tools.intellijrefactor.GenerationSettings;
import com.mongodb.tools.intellijrefactor.NullabilityConvention;
import com.mongodb.tools.intellijrefactor.ProjectJdk;
import com.mongodb.tools.intellijrefactor.ProjectReadiness;
import com.mongodb.tools.intellijrefactor.ProjectSettings;
import com.mongodb.tools.intellijrefactor.SandboxState;
import com.mongodb.tools.intellijrefactor.StaticProjectModel;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

// The daemon's one open project (one slot, not an LRU: a request for another path closes the current project first).
final class ProjectRegistry {

    private static final String EDITORCONFIG_PLUGIN = "org.editorconfig.editorconfigjetbrains";

    private final Path cacheDir;
    private final long budgetMs;
    private Project project;
    private Path projectPath;
    private StaticProjectModel.Spec spec;
    private String nullabilityKey;
    private String verifiedModel;
    private ProjectSettings settings;
    private List<String> probes;

    ProjectRegistry(final Path cacheDir, final long budgetMs) {
        this.cacheDir = cacheDir;
        this.budgetMs = budgetMs;
    }

    synchronized boolean hasOpenProject() {
        return project != null && !project.isDisposed();
    }

    synchronized String verifiedModel() {
        return verifiedModel;
    }

    private java.util.Set<Path> editorconfigs = new java.util.TreeSet<>();

    synchronized List<String> probes() {
        return probes;
    }

    synchronized GenerationSettings generationSettings() {
        return new GenerationSettings(settings);
    }

    synchronized String engineConfig() {
        boolean editorconfig = !PluginManagerCore.isDisabled(PluginId.getId(EDITORCONFIG_PLUGIN))
                && PluginManagerCore.getPlugin(PluginId.getId(EDITORCONFIG_PLUGIN)) != null;
        return "model=static;lang=" + spec.languageLevel() + ";editorconfig-plugin=" + (editorconfig ? "on" : "off")
                + ";" + generationSettings().digest()
                + (ProjectSettings.JDK_UNSTATED.equals(settings.jdk()) ? "" : ";jdk=" + ProjectJdk.versionName())
                + ";classpath=" + StaticProjectModel.jarsDigest(spec.jars());
    }

    synchronized Project projectFor(final Path path, final ProjectSettings requested) {
        requireRecordedJdk(requested);
        if (project != null && !project.isDisposed() && path.equals(projectPath)) {
            StaticProjectModel.Spec current = computeSpec(path, requested);
            if (current.describe().equals(spec.describe())) {
                refreshSourceRoots(current);
                refreshEditorconfigs(path);
                List<String> currentProbes = ProjectReadiness.probes(current.probeClasses());
                ProjectReadiness.awaitSmartAndResolving(project, currentProbes, budgetMs);
                ProjectSettings effective = withNullability(project, requested);
                if (effective.nullabilityKey().equals(nullabilityKey)) {
                    DaemonLog.log("ProjectRegistry: reusing the open project for " + path);
                    settings = effective;
                    probes = currentProbes;
                    return project;
                }
                DaemonLog.log("ProjectRegistry: the nullability settings changed (" + nullabilityKey + " -> "
                        + effective.nullabilityKey() + ") - closing and reopening");
            } else {
                DaemonLog.log("ProjectRegistry: the model spec changed (" + spec.digest() + " -> " + current.digest()
                        + ") - closing and reopening");
            }
            close();
        } else if (project != null) {
            DaemonLog.log("ProjectRegistry: evicting " + projectPath + " for " + path);
            close();
        }
        open(path, requested);
        return project;
    }

    // A record made with another project JDK resolves JDK classes differently: refused, never replayed with this one.
    private static void requireRecordedJdk(final ProjectSettings requested) {
        String recorded = requested.jdk();
        if (recorded == null || ProjectSettings.JDK_UNSTATED.equals(recorded)) {
            return;
        }
        String own = ProjectJdk.versionName();
        if (!own.equals(recorded)) {
            throw new DaemonException("PROJECT_MODEL_MISMATCH", "the record was made with project JDK " + recorded + ", this daemon's is "
                    + own + " (its JAVA_HOME at start): run 'refactor-ops stop-daemon', set JAVA_HOME to a " + recorded + " JDK and retry");
        }
    }

    private StaticProjectModel.Spec computeSpec(final Path path, final ProjectSettings requested) {
        BuildModel build = BuildModel.load(path, cacheDir);
        String languageLevel = requested.languageLevel() != null ? requested.languageLevel()
                : build.languageLevel() != null ? build.languageLevel() : ProjectJdk.defaultLanguageLevel();
        return StaticProjectModel.computeSpec(path, build, languageLevel, new GenerationSettings(requested).kotlinRoots());
    }

    // requested, with the nullability annotations derived from the project's sources unless it states them.
    private static ProjectSettings withNullability(final Project project, final ProjectSettings requested) {
        if (requested.statesNullability()) {
            return requested;
        }
        String[] inferred = NullabilityConvention.infer(project);
        return requested.withNullability(inferred[0], inferred[1]);
    }

    private void open(final Path path, final ProjectSettings requested) {
        SandboxState.recoverIndexesIfPending();
        StaticProjectModel.Spec newSpec = computeSpec(path, requested);
        DaemonLog.log("static model spec: " + newSpec.summary() + ", jarsDigest=" + StaticProjectModel.jarsDigest(newSpec.jars()));
        Path ideDir = StaticProjectModel.ideProjectDir(path, newSpec.digest());
        StaticProjectModel.write(newSpec, ideDir);
        VirtualFile ideDirFile = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(ideDir);
        if (ideDirFile != null) {
            VfsUtil.markDirtyAndRefresh(false, true, true, ideDirFile);
        }
        ProjectReadiness.disarmWatchdog();
        Project opened = StaticProjectModel.open(ideDir, budgetMs);
        try {
            ProjectReadiness.installWatchdog(opened);
            String loaded = StaticProjectModel.describeLoaded(opened);
            if (!loaded.equals(newSpec.describe())) {
                throw new DaemonException("PROJECT_MODEL_MISMATCH", "the loaded project model does not match its spec:\n--- spec\n"
                        + newSpec.describe() + "--- loaded\n" + loaded);
            }
            DaemonLog.log("the loaded project model matches its spec exactly (digest=" + newSpec.digest() + ")");
            // With the project open, so the changes the refresh finds (files the shadow's checkout changed while no
            // daemon ran) are indexed for this project before readiness is declared.
            refreshSourceRoots(newSpec);
            refreshEditorconfigs(path);
            List<String> newProbes = ProjectReadiness.probes(newSpec.probeClasses());
            ProjectReadiness.awaitSmartAndResolving(opened, newProbes, budgetMs);
            DaemonLog.log("project SDK after readiness: " + ProjectJdk.describe(opened));
            ProjectSettings effective = withNullability(opened, requested);
            project = opened;
            projectPath = path;
            spec = newSpec;
            nullabilityKey = effective.nullabilityKey();
            settings = effective;
            probes = newProbes;
            verifiedModel = loaded;
            ProjectReadiness.armWatchdog();
        } catch (RuntimeException e) {
            DaemonLog.log("ProjectRegistry: closing the project that failed to open cleanly: " + e.getMessage());
            Edt.run(() -> ProjectManagerEx.getInstanceEx().forceCloseProject(opened));
            throw e;
        }
    }

    private void refreshSourceRoots(final StaticProjectModel.Spec current) {
        long start = System.currentTimeMillis();
        List<VirtualFile> roots = new ArrayList<>();
        for (Path root : current.sourceRoots()) {
            VirtualFile file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(root);
            if (file != null) {
                roots.add(file);
            }
        }
        // markDirtyRecursively only reaches children the VFS has loaded in this process; a fresh daemon has loaded none,
        // so files changed on disk while no daemon ran (the shadow moving to another commit) would keep their persisted,
        // stale content.
        int[] files = {0};
        ReadAction.run(() -> {
            for (VirtualFile root : roots) {
                VfsUtilCore.visitChildrenRecursively(root, new VirtualFileVisitor<Void>() {
                    @Override
                    public boolean visitFile(final VirtualFile file) {
                        files[0]++;
                        return true;
                    }
                });
            }
        });
        VfsUtil.markDirtyAndRefresh(false, true, true, roots.toArray(VirtualFile.EMPTY_ARRAY));
        DaemonLog.log("refreshed " + roots.size() + " source roots (" + files[0] + " files) from disk in "
                + (System.currentTimeMillis() - start) + "ms");
    }

    // Refreshes every .editorconfig of the project (outside .git and build output) and the directories holding them, and
    // those of the last refresh: the code style is read from them, and they lie outside the source roots, so a warm
    // project whose tree moved to another commit would otherwise keep formatting by the old ones (verified: a warm
    // daemon kept ij_java_generate_final_locals of the previous commit).
    private void refreshEditorconfigs(final Path projectDir) {
        java.util.Set<Path> files = new java.util.TreeSet<>(editorconfigs);
        try {
            java.nio.file.Files.walkFileTree(projectDir, new java.nio.file.SimpleFileVisitor<Path>() {
                @Override
                public java.nio.file.FileVisitResult preVisitDirectory(final Path dir, final java.nio.file.attribute.BasicFileAttributes attrs) {
                    return dir.equals(projectDir) || !EXCLUDED_DIRS.contains(dir.getFileName().toString())
                            ? java.nio.file.FileVisitResult.CONTINUE : java.nio.file.FileVisitResult.SKIP_SUBTREE;
                }

                @Override
                public java.nio.file.FileVisitResult visitFile(final Path file, final java.nio.file.attribute.BasicFileAttributes attrs) {
                    if (".editorconfig".equals(file.getFileName().toString())) {
                        files.add(file);
                    }
                    return java.nio.file.FileVisitResult.CONTINUE;
                }
            });
        } catch (java.io.IOException e) {
            throw new DaemonException("PROJECT_NOT_READY", "cannot list the .editorconfig files of " + projectDir + ": " + e);
        }
        java.util.Set<Path> toRefresh = new java.util.LinkedHashSet<>();
        for (Path file : files) {
            toRefresh.add(file.getParent());
            toRefresh.add(file);
        }
        LocalFileSystem.getInstance().refreshNioFiles(toRefresh);
        editorconfigs = files;
        DaemonLog.log("refreshed " + files.size() + " .editorconfig file(s)");
    }

    private static final java.util.Set<String> EXCLUDED_DIRS = java.util.Set.of(".git", ".gradle", ".kotlin", "build", "out");

    private void close() {
        Project old = project;
        project = null;
        projectPath = null;
        spec = null;
        nullabilityKey = null;
        verifiedModel = null;
        probes = null;
        ProjectReadiness.disarmWatchdog();
        if (old != null && !old.isDisposed()) {
            Edt.run(() -> ProjectManagerEx.getInstanceEx().forceCloseProject(old));
        }
    }
}
