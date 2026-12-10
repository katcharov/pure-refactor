package com.mongodb.tools.intellijrefactor;

import com.intellij.configurationStore.StoreUtil;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.projectRoots.JavaSdk;
import com.intellij.openapi.projectRoots.JavaSdkVersion;
import com.intellij.openapi.projectRoots.ProjectJdkTable;
import com.intellij.openapi.projectRoots.Sdk;
import com.intellij.openapi.roots.OrderRootType;
import com.intellij.openapi.roots.ProjectRootManager;
import com.mongodb.tools.intellijrefactor.daemon.DaemonException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/** The one project SDK every static model names, registered from JAVA_HOME. */
public final class ProjectJdk {

    /** The SDK name the static model's misc.xml refers to. */
    public static final String JDK_NAME = "intellij-refactor-jdk";

    private ProjectJdk() {
    }

    /**
     * Registers JDK_NAME from JAVA_HOME (else the running JVM's java.home) and persists the JDK table before any
     * project opens.
     */
    public static void registerAndPersist() {
        String javaHome = System.getenv("JAVA_HOME");
        if (javaHome == null || javaHome.isEmpty()) {
            javaHome = System.getProperty("java.home");
        }
        String home = javaHome;
        DaemonLog.log("registering project SDK from JAVA_HOME = " + home);
        Edt.run(() -> ApplicationManager.getApplication().runWriteAction(() -> {
            ProjectJdkTable table = ProjectJdkTable.getInstance();
            Sdk existing = table.findJdk(JDK_NAME);
            if (existing != null && home.equals(existing.getHomePath())) {
                DaemonLog.log("reusing already-registered JDK '" + JDK_NAME + "'");
                return;
            }
            if (existing != null) {
                table.removeJdk(existing);
            }
            Sdk sdk = JavaSdk.getInstance().createJdk(JDK_NAME, home, false);
            table.addJdk(sdk);
            DaemonLog.log("added JDK '" + JDK_NAME + "' to ProjectJdkTable (version " + sdk.getVersionString() + ")");
        }));
        StoreUtil.saveSettings(ApplicationManager.getApplication(), true);
        Path jdkTable = Paths.get(PathManager.getOptionsPath(), "jdk.table.xml");
        boolean named;
        try {
            named = Files.exists(jdkTable) && Files.readString(jdkTable).contains("\"" + JDK_NAME + "\"");
        } catch (IOException e) {
            named = false;
        }
        DaemonLog.log("saved global settings; " + jdkTable + " names '" + JDK_NAME + "': " + named);
    }

    /** The highest language level the registered JDK supports, e.g. JDK_17: the default module level. */
    public static String defaultLanguageLevel() {
        return ReadAction.compute(() -> {
            Sdk sdk = ProjectJdkTable.getInstance().findJdk(JDK_NAME);
            JavaSdkVersion version = sdk == null ? null : JavaSdk.getInstance().getVersion(sdk);
            if (version == null) {
                throw new DaemonException("PROJECT_NOT_READY", "cannot tell the language level of the project JDK " + sdk
                        + "; set languageLevel explicitly");
            }
            return version.getMaxLanguageLevel().name();
        });
    }

    /** The registered project JDK's version as JavaSdkVersion names it (e.g. JDK_17): jdk= in the config. */
    public static String versionName() {
        return ReadAction.compute(() -> {
            Sdk sdk = ProjectJdkTable.getInstance().findJdk(JDK_NAME);
            JavaSdkVersion version = sdk == null ? null : JavaSdk.getInstance().getVersion(sdk);
            if (version == null) {
                throw new DaemonException("PROJECT_NOT_READY", "cannot tell the version of the project JDK " + sdk
                        + " (JAVA_HOME of the daemon)");
            }
            return version.name();
        });
    }

    public static String describe(final Project project) {
        return ReadAction.compute(() -> {
            Sdk sdk = ProjectRootManager.getInstance(project).getProjectSdk();
            if (sdk == null) {
                return "projectSdk=null";
            }
            return "projectSdk=" + sdk.getName() + " @ " + sdk.getHomePath() + " classRoots="
                    + sdk.getRootProvider().getFiles(OrderRootType.CLASSES).length;
        });
    }
}
