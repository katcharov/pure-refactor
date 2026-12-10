package com.mongodb.tools.intellijrefactor.daemon;

import com.intellij.application.options.CodeStyle;
import com.intellij.openapi.application.ApplicationStarter;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiJavaFile;
import com.intellij.psi.PsiManager;
import com.mongodb.tools.intellijrefactor.DaemonLog;
import com.mongodb.tools.intellijrefactor.Edt;
import com.mongodb.tools.intellijrefactor.GenerationSettings;
import com.mongodb.tools.intellijrefactor.ProjectJdk;
import com.mongodb.tools.intellijrefactor.ProjectReadiness;
import com.mongodb.tools.intellijrefactor.ProjectSettings;
import com.mongodb.tools.intellijrefactor.SandboxState;
import com.mongodb.tools.intellijrefactor.StaticProjectModel;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * The reusable headless daemon (appStarter id refactorDaemon): boots the IDE once and serves newline-delimited JSON
 * requests on a loopback TCP socket whose port it writes to <cacheDir>/daemon.port.
 */
public final class RefactorDaemonStarter implements ApplicationStarter {

    /**
     * The engine version refactor-ops pins in every record (intellij@<version>); it changes whenever the same op may
     * produce different bytes (a new IntelliJ build, a different way of driving a refactoring).
     */
    public static final String VERSION = "0.6.1";

    private static final long DEFAULT_REQUEST_TIMEOUT_MS = 600_000L;
    private static final long DEFAULT_IDLE_TIMEOUT_MS = 60L * 60 * 1000;

    private ProjectRegistry registry;
    private ExecutorService worker;
    private long requestTimeoutMs;

    @Override
    public int getRequiredModality() {
        // main() must not run on the EDT: it blocks waiting for indexing, which needs the EDT to finish.
        return NOT_IN_EDT;
    }

    @Override
    public void main(final List<String> args) {
        try {
            run();
        } catch (Throwable t) {
            DaemonLog.log("daemon failed: " + DaemonLog.stackTrace(t));
            Runtime.getRuntime().halt(1);
        }
    }

    private void run() throws IOException {
        Path cacheDir = Path.of(System.getProperty("daemon.cacheDir",
                System.getProperty("user.home") + "/.refactor-ops-cache/intellij"));
        Files.createDirectories(cacheDir);
        cacheDir = cacheDir.toRealPath();
        requestTimeoutMs = Long.getLong("daemon.requestTimeoutMs", DEFAULT_REQUEST_TIMEOUT_MS);
        long idleTimeoutMs = Long.getLong("daemon.idleTimeoutMs", DEFAULT_IDLE_TIMEOUT_MS);
        DaemonLog.log("calling thread=" + Thread.currentThread().getName() + " isDispatchThread="
                + java.awt.EventQueue.isDispatchThread());
        DaemonLog.log("idea.system.path=" + PathManager.getSystemPath() + " indexRoot=" + PathManager.getIndexRoot());

        FileChannel lockChannel = FileChannel.open(cacheDir.resolve("daemon.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        FileLock lock = lockChannel.tryLock();
        if (lock == null) {
            DaemonLog.log("another daemon holds " + cacheDir.resolve("daemon.lock") + " - exiting");
            Runtime.getRuntime().halt(3);
        }

        SandboxState.beginSession();
        ProjectJdk.registerAndPersist();
        registry = new ProjectRegistry(cacheDir, requestTimeoutMs);
        worker = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "refactor-daemon-worker");
            thread.setDaemon(true);
            return thread;
        });

        ServerSocket server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        writeAtomically(cacheDir.resolve("daemon.pid"), Long.toString(ProcessHandle.current().pid()));
        writeAtomically(cacheDir.resolve("daemon.port"), Integer.toString(server.getLocalPort()));
        DaemonLog.log("daemon listening on " + server.getInetAddress().getHostAddress() + ":" + server.getLocalPort()
                + " (engine " + VERSION + ", requestTimeoutMs=" + requestTimeoutMs + ", idleTimeoutMs=" + idleTimeoutMs + ")");
        server.setSoTimeout((int) Math.min(Integer.MAX_VALUE, idleTimeoutMs));
        while (true) {
            Socket socket;
            try {
                socket = server.accept();
            } catch (SocketTimeoutException e) {
                DaemonLog.log("idle for " + idleTimeoutMs + "ms with no requests - shutting down");
                SandboxState.haltAfterFlush(0);
                return;
            }
            try (Socket s = socket) {
                handleOneConnection(s);
            } catch (IOException e) {
                DaemonLog.log("connection failed: " + e);
            }
        }
    }

    private void handleOneConnection(final Socket socket) throws IOException {
        BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
        BufferedWriter out = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8));
        String line;
        while ((line = in.readLine()) != null) {
            if (line.isBlank()) {
                continue;
            }
            Map<String, Object> response;
            boolean shutdown = false;
            Map<String, Object> request = null;
            try {
                request = DaemonJson.parseObject(line);
                shutdown = "shutdown".equals(request.get("op"));
                Map<String, Object> finalRequest = request;
                Future<Map<String, Object>> future = worker.submit(() -> dispatch(finalRequest));
                response = future.get(requestTimeoutMs, TimeUnit.MILLISECONDS);
            } catch (TimeoutException e) {
                response = error("TIMEOUT", "request exceeded " + requestTimeoutMs + "ms; the daemon halts because a hung "
                        + "refactoring may hold IntelliJ's write lock");
                writeLine(out, response);
                DaemonLog.log("request timed out - halting");
                Runtime.getRuntime().halt(4);
                return;
            } catch (ExecutionException e) {
                response = errorFor(e.getCause());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                response = error("INTERRUPTED", "interrupted");
            } catch (DaemonException e) {
                response = errorFor(e);
            }
            writeLine(out, response);
            if (shutdown) {
                DaemonLog.log("shutdown requested - halting");
                SandboxState.haltAfterFlush(0);
            }
        }
    }

    private static void writeLine(final BufferedWriter out, final Map<String, Object> response) throws IOException {
        out.write(DaemonJson.write(response));
        out.write('\n');
        out.flush();
    }

    private static Map<String, Object> errorFor(final Throwable t) {
        if (t instanceof SequenceOpException) {
            Map<String, Object> response = error(((SequenceOpException) t).getCode(), t.getMessage());
            response.put("opIndex", (long) ((SequenceOpException) t).getOpIndex());
            return response;
        }
        if (t instanceof DaemonException) {
            return error(((DaemonException) t).getCode(), t.getMessage());
        }
        DaemonLog.log("unexpected failure: " + DaemonLog.stackTrace(t));
        return error("INTERNAL_ERROR", t + "\n" + DaemonLog.stackTrace(t));
    }

    private static Map<String, Object> error(final String code, final String message) {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("status", "error");
        response.put("code", code);
        response.put("message", message);
        return response;
    }

    private Map<String, Object> dispatch(final Map<String, Object> request) {
        Object op = request.get("op");
        if ("ping".equals(op)) {
            Map<String, Object> response = ok();
            response.put("name", "intellij-daemon");
            response.put("version", VERSION);
            // The IDE build the daemon runs on: refactor-ops refuses a daemon whose build its engine version was not
            // made for.
            response.put("ideBuild", com.intellij.openapi.application.ApplicationInfo.getInstance().getBuild().asString());
            response.put("hasOpenProject", registry.hasOpenProject());
            return response;
        }
        if ("shutdown".equals(op)) {
            return ok();
        }
        if ("resolve_anchor".equals(op)) {
            return resolveAnchorResponse(request);
        }
        if ("apply".equals(op)) {
            Map<String, Object> single = new LinkedHashMap<>(request);
            single.remove("anchor");
            single.remove("settings");
            Map<String, Object> sequence = new LinkedHashMap<>();
            sequence.put("projectPath", request.get("projectPath"));
            sequence.put("settings", request.get("settings"));
            sequence.put("ops", List.of(single));
            return applySequenceResponse(sequence);
        }
        if ("apply_sequence".equals(op)) {
            return applySequenceResponse(request);
        }
        throw new DaemonException("BAD_REQUEST", "unknown op: " + op);
    }

    private static Map<String, Object> ok() {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("status", "ok");
        return response;
    }

    private Map<String, Object> resolveAnchorResponse(final Map<String, Object> request) {
        Path projectPath = projectPath(request);
        Project project = registry.projectFor(projectPath, ProjectSettings.fromRequest(request.get("settings")));
        String anchor = requireString(request, "anchor");
        PsiFile psiFile = resolveFile(project, projectPath, requireString(request, "file"));
        ProjectReadiness.assertReady(project, psiFile, registry.probes(), registry.verifiedModel(),
                () -> StaticProjectModel.describeLoaded(project));
        int[] range = ReadAction.compute(() -> {
            if (!(psiFile instanceof PsiJavaFile)) {
                throw new DaemonException("BAD_REQUEST", "not a Java file: " + psiFile.getName());
            }
            PsiElement element = AnchorLookup.resolve((PsiJavaFile) psiFile, anchor);
            Document document = PsiDocumentManager.getInstance(project).getDocument(psiFile);
            return RangeUtil.fromTextRange(document, element.getTextRange());
        });
        Map<String, Object> response = ok();
        response.put("range", range);
        response.put("engineConfig", registry.engineConfig());
        return response;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> applySequenceResponse(final Map<String, Object> request) {
        Path projectPath = projectPath(request);
        Object opsValue = request.get("ops");
        if (!(opsValue instanceof List) || ((List<?>) opsValue).isEmpty()) {
            throw new DaemonException("BAD_REQUEST", "ops must be a non-empty array");
        }
        List<Map<String, Object>> ops = (List<Map<String, Object>>) opsValue;
        Project project = registry.projectFor(projectPath, ProjectSettings.fromRequest(request.get("settings")));
        discardUnsavedDocuments("before the sequence");
        // Every document an op changes, whether or not something saved it on the way.
        java.util.Set<Document> changed = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        com.intellij.openapi.Disposable listening = com.intellij.openapi.util.Disposer.newDisposable();
        com.intellij.openapi.editor.EditorFactory.getInstance().getEventMulticaster().addDocumentListener(
                new com.intellij.openapi.editor.event.DocumentListener() {
                    @Override
                    public void documentChanged(final com.intellij.openapi.editor.event.DocumentEvent event) {
                        changed.add(event.getDocument());
                    }
                }, listening);
        // Every file an op deletes (Safe Delete of a top-level class takes its file with it).
        java.util.Set<String> deleted = new java.util.LinkedHashSet<>();
        com.intellij.openapi.application.ApplicationManager.getApplication().getMessageBus().connect(listening)
                .subscribe(com.intellij.openapi.vfs.VirtualFileManager.VFS_CHANGES, new com.intellij.openapi.vfs.newvfs.BulkFileListener() {
                    @Override
                    public void before(final List<? extends com.intellij.openapi.vfs.newvfs.events.VFileEvent> events) {
                        for (com.intellij.openapi.vfs.newvfs.events.VFileEvent event : events) {
                            if (event instanceof com.intellij.openapi.vfs.newvfs.events.VFileDeleteEvent
                                    && !event.getFile().isDirectory()) {
                                synchronized (deleted) {
                                    deleted.add(event.getPath());
                                }
                            }
                        }
                    }
                });
        boolean relocate = Boolean.TRUE.equals(request.get("relocate"));
        try {
            return applyOps(project, projectPath, ops, changed, deleted, relocate);
        } finally {
            com.intellij.openapi.util.Disposer.dispose(listening);
        }
    }

    private Map<String, Object> applyOps(final Project project, final Path projectPath, final List<Map<String, Object>> ops,
            final java.util.Set<Document> changed, final java.util.Set<String> deleted, final boolean relocate) {
        ForeignUsages.takeGateFiles();
        ForeignUsages.takeUnverified();
        List<Object> unverifiedByOp = new ArrayList<>();
        List<Object> applied = new ArrayList<>();
        for (int i = 0; i < ops.size(); i++) {
            Map<String, Object> op = ops.get(i);
            try {
                PsiFile psiFile = resolveFile(project, projectPath, requireString(op, "file"));
                applied.add(dispatchOneOp(project, psiFile, op, relocate));
                unverifiedByOp.add(unverifiedGroovy(projectPath));
            } catch (DaemonException e) {
                discardUnsavedDocuments("after op " + i + " failed");
                throw new SequenceOpException(i, e);
            } catch (RuntimeException e) {
                discardUnsavedDocuments("after op " + i + " failed");
                throw new SequenceOpException(i, new DaemonException("REFACTORING_FAILED", e + "\n" + DaemonLog.stackTrace(e)));
            }
        }
        TreeSet<String> touched = new TreeSet<>();
        for (Document document : changed) {
            VirtualFile file = FileDocumentManager.getInstance().getFile(document);
            if (file != null) {
                Path path = Path.of(file.getPath());
                touched.add(path.startsWith(projectPath) ? projectPath.relativize(path).toString() : path.toString());
            }
        }
        Edt.saveAllDocuments();
        Map<String, Object> response = ok();
        response.put("touchedFiles", new ArrayList<>(touched));
        // Files an op deleted and no later op recreated: the caller removes them from its tree.
        TreeSet<String> deletedFiles = new TreeSet<>();
        synchronized (deleted) {
            for (String absolute : deleted) {
                Path path = Path.of(absolute);
                if (!java.nio.file.Files.exists(path) && path.startsWith(projectPath)) {
                    deletedFiles.add(projectPath.relativize(path).toString());
                }
            }
        }
        response.put("deletedFiles", new ArrayList<>(deletedFiles));
        TreeSet<String> gateFiles = new TreeSet<>();
        for (String absolute : ForeignUsages.takeGateFiles()) {
            Path path = Path.of(absolute);
            gateFiles.add(path.startsWith(projectPath) ? projectPath.relativize(path).toString() : path.toString());
        }
        response.put("gateFiles", new ArrayList<>(gateFiles));
        // Per op, the Groovy usages it went ahead with without being able to verify them (groovy-unverified=info).
        response.put("unverifiedGroovy", unverifiedByOp);
        // Per op, the range it ran on and the text that range covered (re-located ones differ from the request's).
        response.put("applied", applied);
        response.put("engineConfig", registry.engineConfig());
        return response;
    }

    private static List<Object> unverifiedGroovy(final Path projectPath) {
        List<Object> list = new ArrayList<>();
        for (String[] entry : ForeignUsages.takeUnverified()) {
            Path path = Path.of(entry[0]);
            Map<String, Object> usage = new LinkedHashMap<>();
            usage.put("file", path.startsWith(projectPath) ? projectPath.relativize(path).toString() : path.toString());
            usage.put("line", Long.parseLong(entry[1]));
            usage.put("kind", entry[2]);
            list.add(usage);
        }
        return list;
    }

    private Map<String, Object> dispatchOneOp(final Project project, final PsiFile psiFile, final Map<String, Object> op,
            final boolean relocate) {
        String kind = requireString(op, "kind");
        int[] requested = RangeUtil.fromJson(op.get("range"));
        Object anchorValue = op.get("anchor");
        Object textValue = op.get("text");
        if (textValue != null && !(textValue instanceof String && !((String) textValue).isEmpty())) {
            throw new DaemonException("BAD_REQUEST", "'text' must be a non-empty string");
        }
        Map<String, Object> applied = new LinkedHashMap<>();
        List<String> probes = registry.probes();
        GenerationSettings generation = registry.generationSettings();
        // On the EDT once the project is smart (DumbService.smartInvokeLater): indexing that starts after a readiness
        // check (e.g. for files the previous op or a refresh changed) cannot start while this runs.
        Edt.computeWhenSmart(project, requestTimeoutMs, () -> {
            ProjectReadiness.assertReady(project, psiFile, probes, registry.verifiedModel(),
                    () -> StaticProjectModel.describeLoaded(project));
            Document document = OpExecutor.documentOf(project, psiFile);
            String before = document.getText();
            TextRange textRange = RangeLocator.locate(psiFile, document, requested, (String) textValue,
                    anchorValue instanceof String ? (String) anchorValue : null, relocate);
            int[] range = RangeUtil.fromTextRange(document, textRange);
            applied.put("range", java.util.Arrays.stream(range).mapToObj(i -> (Object) (long) i).collect(java.util.stream.Collectors.toList()));
            applied.put("text", document.getText(textRange));
            if (anchorValue instanceof String) {
                checkAnchorContainsRange(psiFile, (String) anchorValue, textRange, range);
            }
            ImportCleanup.begin(generation.importCleanup());
            OpModes.begin(generation);
            // The documents this op changes, for its import cleanup.
            java.util.Set<Document> opChanged = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
            ProducedStyle.Regions produced = new ProducedStyle.Regions();
            RparenJoin.Tracker removed = new RparenJoin.Tracker();
            MergedWhitespace.Tracker merged = new MergedWhitespace.Tracker();
            java.util.Set<String> sourceStaticImports = OpModes.inlineStaticImportsSource() && "inline_method".equals(kind)
                    ? InlinedStaticImports.ofInlinedMethod(psiFile, textRange) : java.util.Set.of();
            com.intellij.openapi.Disposable opScope = com.intellij.openapi.util.Disposer.newDisposable();
            try {
                com.intellij.openapi.editor.EditorFactory.getInstance().getEventMulticaster().addDocumentListener(
                        new com.intellij.openapi.editor.event.DocumentListener() {
                            @Override
                            public void beforeDocumentChange(final com.intellij.openapi.editor.event.DocumentEvent event) {
                                removed.beforeChange(event.getDocument());
                            }

                            @Override
                            public void documentChanged(final com.intellij.openapi.editor.event.DocumentEvent event) {
                                opChanged.add(event.getDocument());
                                produced.add(event.getDocument(), event.getOffset(), event.getNewLength());
                                removed.changed(event);
                                merged.changed(event);
                            }
                        }, opScope);
                if (!ImportCleanup.opMadeUnusedOnly()) {
                    OpExecutor.maskImportOptimizer(opScope);
                }
                Runnable run = () -> {
                    dispatchKind(project, psiFile, op, kind, textRange, generation);
                    if (OpModes.producedStyle() || OpModes.unnecessaryReturn()) {
                        ProducedStyle.apply(project, produced, OpModes.producedStyle(), OpModes.unnecessaryReturn());
                    }
                    if (OpModes.rparenJoinLines()) {
                        RparenJoin.apply(project, removed);
                    }
                    if (OpModes.blockBlankLinesFormatter() || OpModes.realignAfterDeleteFormatter()) {
                        MergedWhitespace.apply(project, merged, OpModes.blockBlankLinesFormatter(), OpModes.realignAfterDeleteFormatter());
                    }
                    InlinedStaticImports.apply(project, produced, sourceStaticImports);
                };
                if (generation.opFileCodeStyle()) {
                    // Every code-style lookup during the op gets the op file's (.editorconfig) style; see
                    // GenerationSettings.
                    CodeStyle.runWithLocalSettings(project, CodeStyle.getSettings(psiFile), run);
                } else {
                    run.run();
                }
                if (!ImportCleanup.opMadeUnusedOnly()) {
                    ImportCleanup.deleteEveryUnusedImport(project, opChanged);
                }
            } finally {
                com.intellij.openapi.util.Disposer.dispose(opScope);
            }
            PsiDocumentManager.getInstance(project).commitAllDocuments();
            // An op that deleted the file it was given (Safe Delete of the only class in it) leaves its document as it
            // was.
            boolean fileDeleted = !psiFile.isValid() || !psiFile.getVirtualFile().isValid();
            if (fileDeleted) {
                DaemonLog.log(kind + " " + RangeUtil.format(range) + " deleted " + psiFile.getName());
                return null;
            }
            // The op file itself may stay as it is: inline_method with keepDeclaration changes only the calls' files.
            boolean otherFileChanged = opChanged.stream().anyMatch(changedDocument -> changedDocument != document);
            if (document.getText().equals(before) && !otherFileChanged) {
                throw new DaemonException("REFACTORING_NO_OP", kind + " at " + RangeUtil.format(range)
                        + " completed without reporting an error, but the file's content did not change");
            }
            DaemonLog.log(kind + " " + RangeUtil.format(range) + " applied to " + psiFile.getName());
            return null;
        });
        return applied;
    }

    private static void dispatchKind(final Project project, final PsiFile psiFile, final Map<String, Object> op, final String kind,
            final TextRange textRange, final GenerationSettings generation) {
        switch (kind) {
            case "rename":
                OpExecutor.rename(project, psiFile, textRange, requireString(op, "newName"));
                break;
            case "extract_method":
                OpExecutor.extractMethod(project, psiFile, textRange, requireString(op, "name"), generation);
                break;
            case "extract_variable":
                OpExecutor.extractVariable(project, psiFile, textRange, requireString(op, "name"), generation);
                break;
            case "inline_variable":
                StructuralOps.inlineVariable(project, psiFile, textRange);
                break;
            case "inline_method":
                StructuralOps.inlineMethod(project, psiFile, textRange, optionalBoolean(op, "keepDeclaration"));
                break;
            case "change_signature":
                StructuralOps.changeSignature(project, psiFile, textRange, requireStringList(op, "order"));
                break;
            case "inline_field":
                StructuralOps.inlineField(project, psiFile, textRange);
                break;
            case "safe_delete":
                SafeDeleteOps.safeDelete(project, psiFile, textRange, optionalBoolean(op, "includeOverriders"));
                break;
            case "remove_parameter":
                RemoveParameterOps.removeParameter(project, psiFile, textRange);
                break;
            case "simplify_literal_condition":
                ConditionOps.simplifyLiteralCondition(project, psiFile, textRange);
                break;
            case "inline_parameter":
                InlineParameterOps.inlineParameter(project, psiFile, textRange);
                break;
            case "if_to_conditional":
                IfToConditionalOps.ifToConditional(project, psiFile, textRange);
                break;
            case "conditional_to_if":
                IfToConditionalOps.conditionalToIf(project, psiFile, textRange);
                break;
            case "remove_self_assignment":
                RedundantStatementOps.removeSelfAssignment(project, psiFile, textRange);
                break;
            case "remove_empty_if":
                RedundantStatementOps.removeEmptyIf(project, psiFile, textRange);
                break;
            case "remove_unused_variable":
                LocalCleanupOps.removeUnusedVariable(project, psiFile, textRange);
                break;
            case "join_declaration":
                LocalCleanupOps.joinDeclaration(project, psiFile, textRange);
                break;
            case "remove_redundant_cast":
                LocalCleanupOps.removeRedundantCast(project, psiFile, textRange);
                break;
            default:
                throw new DaemonException("UNSUPPORTED_OP", "unsupported op kind: " + kind);
        }
    }

    private static void checkAnchorContainsRange(final PsiFile psiFile, final String anchor, final TextRange textRange, final int[] range) {
        if (!(psiFile instanceof PsiJavaFile)) {
            throw new DaemonException("BAD_REQUEST", "not a Java file: " + psiFile.getName());
        }
        PsiElement element = AnchorLookup.resolve((PsiJavaFile) psiFile, anchor);
        if (!element.getTextRange().contains(textRange)) {
            throw new DaemonException("ANCHOR_MISMATCH", "anchor '" + anchor + "' resolves to " + element.getTextRange()
                    + ", which does not contain the op's range " + RangeUtil.format(range) + " = " + textRange);
        }
    }

    private static void discardUnsavedDocuments(final String when) {
        Edt.run(() -> {
            for (Document document : FileDocumentManager.getInstance().getUnsavedDocuments()) {
                DaemonLog.log("discarding unsaved in-memory edits " + when + ": " + FileDocumentManager.getInstance().getFile(document));
                FileDocumentManager.getInstance().reloadFromDisk(document);
            }
        });
    }

    private static PsiFile resolveFile(final Project project, final Path projectPath, final String relative) {
        Path path = projectPath.resolve(relative).normalize();
        if (!path.startsWith(projectPath)) {
            throw new DaemonException("BAD_REQUEST", "file escapes the project: " + relative);
        }
        VirtualFile file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path);
        if (file == null) {
            throw new DaemonException("FILE_NOT_FOUND", "no such file: " + path);
        }
        PsiFile psiFile = ReadAction.compute(() -> PsiManager.getInstance(project).findFile(file));
        if (psiFile == null) {
            throw new DaemonException("FILE_NOT_FOUND", "no PSI for " + path);
        }
        return psiFile;
    }

    private static Path projectPath(final Map<String, Object> request) {
        try {
            return Path.of(requireString(request, "projectPath")).toRealPath();
        } catch (IOException e) {
            throw new DaemonException("BAD_REQUEST", "projectPath does not exist: " + request.get("projectPath"));
        }
    }

    private static String requireString(final Map<String, Object> map, final String key) {
        Object value = map.get(key);
        if (!(value instanceof String) || ((String) value).isEmpty()) {
            throw new DaemonException("BAD_REQUEST", "missing string '" + key + "'");
        }
        return (String) value;
    }

    private static boolean optionalBoolean(final Map<String, Object> map, final String key) {
        Object value = map.get(key);
        if (value == null) {
            return false;
        }
        if (!(value instanceof Boolean)) {
            throw new DaemonException("BAD_REQUEST", "'" + key + "' must be true or false");
        }
        return (Boolean) value;
    }

    private static List<String> requireStringList(final Map<String, Object> map, final String key) {
        Object value = map.get(key);
        if (!(value instanceof List)) {
            throw new DaemonException("BAD_REQUEST", "missing array '" + key + "'");
        }
        List<String> result = new ArrayList<>();
        for (Object element : (List<?>) value) {
            if (!(element instanceof String)) {
                throw new DaemonException("BAD_REQUEST", "'" + key + "' must be an array of strings");
            }
            result.add((String) element);
        }
        return result;
    }

    private static void writeAtomically(final Path file, final String content) throws IOException {
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(tmp, content);
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }
}
