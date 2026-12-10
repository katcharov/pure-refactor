package com.mongodb.tools.intellijrefactor;

import com.mongodb.tools.intellijrefactor.daemon.DaemonException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** What the target repo's own build says about it: everything the static project model is made from. */
public interface BuildModel {

    record SourceSet(String project, String name, List<Path> dirs) {

        /** Whether the source set holds production code (main); every other one holds tests. */
        public boolean production() {
            return name.equals("main");
        }
    }

    List<Path> jars();

    List<SourceSet> sourceSets();

    List<Path> projectDirs();

    String languageLevel();

    static BuildModel load(final Path repo, final Path cacheDir) {
        if (Files.isRegularFile(repo.resolve("gradlew"))) {
            return GradleBuildModel.load(repo, cacheDir);
        }
        throw new DaemonException("MODEL_FAILED", "no supported build at " + repo + ": the supported build is Gradle, through "
                + "the repo's own wrapper (./gradlew)");
    }
}
