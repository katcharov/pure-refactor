package com.mongodb.tools.intellijrefactor;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.project.IndexNotReadyException;
import com.intellij.ide.startup.ServiceNotReadyException;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.UnindexedFilesScannerExecutor;
import com.intellij.openapi.projectRoots.ProjectJdkTable;
import com.intellij.openapi.projectRoots.Sdk;
import com.intellij.openapi.roots.ModuleRootEvent;
import com.intellij.openapi.roots.ModuleRootListener;
import com.intellij.openapi.roots.ProjectRootManager;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiFile;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.util.messages.MessageBusConnection;
import com.mongodb.tools.intellijrefactor.daemon.DaemonException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Whether the open project may be refactored: smart mode, the project SDK present, probe types resolving, and no
 * unexplained model change since readiness was declared (a watchdog on the JDK table and the module roots).
 */
public final class ProjectReadiness {

    /**
     * JDK types that must always resolve. java.util.function.Supplier is here because a half-indexed java.base has
     * been seen to resolve java.lang but not java.util.*, which makes Extract Method infer void where a lambda says
     * Void; java.sql.SQLException stands for the JDK's modules other than java.base.
     */
    public static final List<String> JDK_PROBE_CLASSES = List.of(
            "java.lang.RuntimeException",
            "java.util.function.Supplier",
            "java.sql.SQLException");

    private static final Object WATCHDOG_LOCK = new Object();
    private static volatile boolean watchdogArmed;
    private static String pendingWatchdogEvent;

    private ProjectReadiness() {
    }

    /** The built-in JDK probes followed by the project's own (StaticProjectModel.Spec.probeClasses()). */
    public static List<String> probes(final List<String> projectProbes) {
        List<String> all = new ArrayList<>(JDK_PROBE_CLASSES);
        for (String probe : projectProbes) {
            if (!all.contains(probe)) {
                all.add(probe);
            }
        }
        return all;
    }

    /** Waits (without blocking the EDT) until the project is in smart mode and every probe type resolves. */
    public static void awaitSmartAndResolving(final Project project, final List<String> probes, final long budgetMs) {
        long deadline = System.currentTimeMillis() + budgetMs;
        CountDownLatch[] nextExit = {new CountDownLatch(1)};
        MessageBusConnection connection = project.getMessageBus().connect();
        try {
            connection.subscribe(DumbService.DUMB_MODE, new DumbService.DumbModeListener() {
                @Override
                public void enteredDumbMode() {
                    DaemonLog.log("DumbService: enteredDumbMode");
                }

                @Override
                public void exitDumbMode() {
                    DaemonLog.log("DumbService: exitDumbMode");
                    nextExit[0].countDown();
                }
            });
            while (true) {
                DaemonLog.log("waiting for smart mode (indexing), budget=" + Math.max(0, deadline - System.currentTimeMillis()) + "ms...");
                CountDownLatch smart = new CountDownLatch(1);
                DumbService.getInstance(project).runWhenSmart(smart::countDown);
                boolean reached;
                try {
                    reached = smart.await(Math.max(0, deadline - System.currentTimeMillis()), TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new DaemonException("INTERRUPTED", "interrupted while waiting for smart mode");
                }
                if (!reached) {
                    throw new DaemonException("PROJECT_NOT_READY", "smart mode not reached within the budget");
                }
                Map<String, Boolean> resolved;
                boolean rebuildPending = false;
                try {
                    resolved = probeProjectWide(project, probes);
                } catch (IndexNotReadyException | ServiceNotReadyException e) {
                    // IntelliJ itself says an index is being rebuilt (it was asked to, e.g. by SandboxState after an
                    // unclean exit): its rebuild scan is on its way and ends in the next exit from dumb mode.
                    DaemonLog.log("an index is being rebuilt (" + e.getMessage() + ")");
                    resolved = new LinkedHashMap<>();
                    for (String probe : probes) {
                        resolved.put(probe, false);
                    }
                    rebuildPending = true;
                }
                if (!resolved.containsValue(false)) {
                    DaemonLog.log("smart mode reached and every probe type resolves - the project is indexed and usable");
                    return;
                }
                if (!rebuildPending && nothingPending(project)) {
                    throw new DaemonException("PROJECT_NOT_READY", "IntelliJ has finished scanning and indexing the project, "
                            + "but it does not resolve these probe types: " + resolved + ". Project SDK: "
                            + ProjectJdk.describe(project) + ". Its index does not cover the project model's roots; the "
                            + "daemon recovers an index left by an unclean exit by itself at start (logged as 'sandbox "
                            + "state'), so this is a new problem: report it with the daemon log.");
                }
                DaemonLog.log("smart mode reached but the model does not resolve its probe types yet and IntelliJ still has "
                        + "scanning or indexing queued - waiting for the next indexing cycle to finish: " + resolved);
                nextExit[0] = new CountDownLatch(1);
                boolean exited;
                try {
                    exited = nextExit[0].await(Math.max(0, deadline - System.currentTimeMillis()), TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new DaemonException("INTERRUPTED", "interrupted while waiting for indexing");
                }
                if (!exited) {
                    throw new DaemonException("PROJECT_NOT_READY", "the project model does not resolve its probe types "
                            + resolved + " and no further indexing finished within the budget.");
                }
            }
        } finally {
            connection.disconnect();
        }
    }

    private static boolean nothingPending(final Project project) {
        UnindexedFilesScannerExecutor scanner = UnindexedFilesScannerExecutor.Companion.getInstance(project);
        return !DumbService.getInstance(project).isDumb() && !scanner.isRunning().getValue() && !scanner.getHasQueuedTasks();
    }

    private static Map<String, Boolean> probeProjectWide(final Project project, final List<String> probes) {
        return ReadAction.compute(() -> {
            GlobalSearchScope scope = GlobalSearchScope.allScope(project);
            Map<String, Boolean> result = new LinkedHashMap<>();
            JavaPsiFacade facade = JavaPsiFacade.getInstance(project);
            for (String name : probes) {
                result.put(name, facade.findClass(name, scope) != null);
            }
            return result;
        });
    }

    /**
     * The hard readiness gate checked before every request and before every op of a sequence: out of dumb mode,
     * project SDK present and in the table, every probe resolving project-wide and in the target file's own resolve
     * scope, and no unexplained model change since readiness was declared.
     */
    public static void assertReady(final Project project, final PsiFile file, final List<String> probes,
            final String verifiedModel, final Supplier<String> currentModel) {
        adjudicateWatchdog(verifiedModel, currentModel);
        String problem = ReadAction.compute(() -> {
            if (DumbService.getInstance(project).isDumb()) {
                return "the project is in dumb mode";
            }
            Sdk sdk = ProjectRootManager.getInstance(project).getProjectSdk();
            if (sdk == null || ProjectJdkTable.getInstance().findJdk(sdk.getName()) == null) {
                return "the project SDK is missing from the project or the JDK table: " + sdk;
            }
            List<String> failed = new ArrayList<>();
            JavaPsiFacade facade = JavaPsiFacade.getInstance(project);
            GlobalSearchScope all = GlobalSearchScope.allScope(project);
            for (String name : probes) {
                if (facade.findClass(name, all) == null) {
                    failed.add(name + "(allScope)");
                }
                if (file != null && facade.findClass(name, file.getResolveScope()) == null) {
                    failed.add(name + "(fileScope)");
                }
            }
            return failed.isEmpty() ? null : "probe types do not resolve: " + failed;
        });
        if (problem != null) {
            throw new DaemonException("PROJECT_NOT_READY", problem);
        }
    }

    /** Subscribes, for the project's lifetime, to the two topics a silent model rewrite would show up on. */
    public static void installWatchdog(final Project project) {
        MessageBusConnection app = ApplicationManager.getApplication().getMessageBus().connect(project);
        app.subscribe(ProjectJdkTable.JDK_TABLE_TOPIC, new ProjectJdkTable.Listener() {
            @Override
            public void jdkAdded(final Sdk jdk) {
                recordPostReadinessEvent("ProjectJdkTable jdkAdded " + jdk.getName());
            }

            @Override
            public void jdkRemoved(final Sdk jdk) {
                recordPostReadinessEvent("ProjectJdkTable jdkRemoved " + jdk.getName());
            }

            @Override
            public void jdkNameChanged(final Sdk jdk, final String previousName) {
                recordPostReadinessEvent("ProjectJdkTable jdkNameChanged " + previousName + " -> " + jdk.getName());
            }
        });
        project.getMessageBus().connect(project).subscribe(ModuleRootListener.TOPIC, new ModuleRootListener() {
            @Override
            public void rootsChanged(final ModuleRootEvent event) {
                DaemonLog.log("ModuleRootListener: rootsChanged (fromFileTypeChange=" + event.isCausedByFileTypesChange() + ")");
                recordPostReadinessEvent("ModuleRootListener rootsChanged");
            }
        });
        DaemonLog.log("installed the model-change watchdog");
    }

    public static void armWatchdog() {
        synchronized (WATCHDOG_LOCK) {
            pendingWatchdogEvent = null;
            watchdogArmed = true;
        }
        DaemonLog.log("model readiness declared; post-readiness model-change watchdog armed");
    }

    public static void disarmWatchdog() {
        synchronized (WATCHDOG_LOCK) {
            watchdogArmed = false;
            pendingWatchdogEvent = null;
        }
    }

    private static void recordPostReadinessEvent(final String event) {
        synchronized (WATCHDOG_LOCK) {
            if (!watchdogArmed || pendingWatchdogEvent != null) {
                return;
            }
            pendingWatchdogEvent = event + " raised from:\n" + DaemonLog.stackTrace(new Exception("model event"));
        }
        DaemonLog.log("POST-READINESS MODEL EVENT: " + event);
    }

    // An event after readiness is compared against the model verified at open time: a changed model is a hard refusal,
    // an unchanged one is logged as benign and cleared.
    private static void adjudicateWatchdog(final String verifiedModel, final Supplier<String> currentModel) {
        String event;
        synchronized (WATCHDOG_LOCK) {
            event = pendingWatchdogEvent;
        }
        String now = currentModel.get();
        if (!now.equals(verifiedModel)) {
            throw new DaemonException("PROJECT_MODEL_CHANGED", "the loaded project model no longer matches the one verified "
                    + "at open time" + (event == null ? "" : "; first event: " + event));
        }
        if (event != null) {
            DaemonLog.log("post-readiness model event observed and adjudicated BENIGN (the model description is byte-identical to "
                    + "the one built and verified at open time). Event: " + event);
            synchronized (WATCHDOG_LOCK) {
                pendingWatchdogEvent = null;
            }
        }
    }
}
