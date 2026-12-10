package com.mongodb.tools.refactorops.intellij;

import com.mongodb.tools.refactorops.AnchorMismatchException;
import com.mongodb.tools.refactorops.GitUtil;
import com.mongodb.tools.refactorops.NoOpFailureException;
import com.mongodb.tools.refactorops.RefactorEngine;
import com.mongodb.tools.refactorops.RefactorException;
import com.mongodb.tools.refactorops.RefactorOp;
import com.mongodb.tools.refactorops.UnsupportedOpException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Real refactorings through a headless IntelliJ daemon (the sibling intellij-refactor project), which this engine
 * starts on demand.
 */
public final class IntellijEngine implements RefactorEngine {

    public static final String NAME = "intellij";
    public static final String VERSION = "0.6.1";
    /**
     * The IntelliJ IDEA build VERSION stands for (ApplicationInfo.getBuild()); a daemon on another build is refused
     * (see DaemonClient).
     */
    public static final String IDE_BUILD = "IC-252.26830.84";
    public static final String UNRESOLVED_DIGEST = "classpath=unresolved";

    static final Map<String, String> RECORDED_SETTINGS;

    static {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("lang", "languageLevel");
        map.put("jdk", "jdk");
        map.put("nullable", "nullable");
        map.put("notnull", "notNull");
        map.put("method-parameters-wrap", "methodParametersWrap");
        map.put("lparen-newline", "methodParametersLparenOnNewLine");
        map.put("imports", "importCleanup");
        map.put("code-style", "codeStyleScope");
        map.put("constants", "constantConditions");
        map.put("inline-parameter", "inlineParameter");
        map.put("non-java", "nonJavaUsages");
        map.put("kotlin-roots", "kotlinRoots");
        map.put("api-guard", "apiGuard");
        map.put("produced-style", "producedStyle");
        map.put("groovy-unverified", "groovyUsages");
        map.put("unnecessary-return", "unnecessaryReturn");
        map.put("rparen-after-delete", "rparenAfterDelete");
        map.put("lambda-scope", "lambdaScope");
        map.put("block-blank-lines", "blockBlankLines");
        map.put("realign-after-delete", "realignAfterDelete");
        map.put("foreign-overriders", "foreignOverriders");
        map.put("groovy-layout", "groovyLayout");
        map.put("conditional-to-if", "conditionalToIf");
        map.put("inline-static-imports", "inlineStaticImports");
        RECORDED_SETTINGS = Collections.unmodifiableMap(map);
    }

    static final Set<String> SUPPORTED_OPS = Collections.unmodifiableSet(new LinkedHashSet<>(Arrays.asList(
            "rename", "extract_method", "inline_method", "extract_variable", "change_signature", "inline_variable",
            "safe_delete", "simplify_literal_condition", "inline_field", "remove_parameter", "inline_parameter",
            "if_to_conditional", "conditional_to_if", "remove_self_assignment", "remove_empty_if", "remove_unused_variable",
            "join_declaration", "remove_redundant_cast")));

    private final ShadowWorktree shadow;
    private final DaemonClient client;
    private final Map<String, Object> settings = new LinkedHashMap<>();
    private String engineConfig;
    private final java.util.Set<String> gateFiles = new java.util.LinkedHashSet<>();
    private List<List<Object>> unverifiedGroovy = new ArrayList<>();
    private boolean relocate;
    private List<Map<?, ?>> applied = new ArrayList<>();

    public IntellijEngine() throws RefactorException {
        this(Path.of(System.getProperty("refactorops.intellij.daemonDir", "../intellij-refactor")));
    }

    private IntellijEngine(final Path daemonDir) throws RefactorException {
        this(Path.of(System.getProperty("refactorops.intellij.cacheDir", defaultCacheDir(daemonDir).toString())), daemonDir);
    }

    // ~/.refactor-ops-cache/intellij-<8 hex of the daemon directory's canonical path>: two checkouts of the tool (each
    // with its own IDE sandbox) never share a cache directory, and so never a daemon, unless one is given explicitly
    // with -Drefactorops.intellij.cacheDir.
    static Path defaultCacheDir(final Path daemonDir) throws RefactorException {
        Path canonical;
        try {
            canonical = daemonDir.toAbsolutePath().normalize();
            if (Files.exists(canonical)) {
                canonical = canonical.toRealPath();
            }
        } catch (IOException e) {
            throw new RefactorException("cannot resolve " + daemonDir, e);
        }
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(canonical.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (int i = 0; i < 4; i++) {
                hex.append(String.format("%02x", digest[i]));
            }
            return Path.of(System.getProperty("user.home"), ".refactor-ops-cache", "intellij-" + hex);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public IntellijEngine(final Path cacheDir, final Path daemonDir) throws RefactorException {
        Path realCacheDir;
        try {
            Files.createDirectories(cacheDir);
            // Canonical: a symlinked spelling would make Path.relativize produce paths that escape the shadow.
            realCacheDir = cacheDir.toRealPath();
        } catch (IOException e) {
            throw new RefactorException("cannot create the cache directory " + cacheDir, e);
        }
        this.shadow = new ShadowWorktree(realCacheDir);
        this.client = new DaemonClient(realCacheDir, daemonDir.toAbsolutePath().normalize());
        // Before anything touches the shadow worktree: one refactor-ops process per cache directory.
        client.lockCacheDir();
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public String version() {
        return VERSION;
    }

    @Override
    public String configDigest() {
        return engineConfig == null ? UNRESOLVED_DIGEST : engineConfig;
    }

    @Override
    public void adoptRecordedConfig(final String recordedConfigDigest) throws RefactorException {
        Map<String, Object> recorded = recordedConfigDigest == null ? Collections.emptyMap() : recordedSettings(recordedConfigDigest);
        settings.clear();
        settings.putAll(recorded);
        gateFiles.clear();
        unverifiedGroovy = new ArrayList<>();
    }

    @Override
    public List<List<Object>> unverifiedGroovy() {
        return unverifiedGroovy;
    }

    @Override
    public List<String> additionalGateFiles() {
        return new ArrayList<>(gateFiles);
    }

    // The settings a Refactor-Engine-Config string states, by setting name.
    static Map<String, Object> recordedSettings(final String recordedConfigDigest) throws RefactorException {
        Map<String, Object> result = new LinkedHashMap<>();
        for (String entry : recordedConfigDigest.split(";")) {
            int equals = entry.indexOf('=');
            if (equals <= 0) {
                throw new RefactorException("malformed Refactor-Engine-Config entry '" + entry + "' in " + recordedConfigDigest);
            }
            String setting = RECORDED_SETTINGS.get(entry.substring(0, equals));
            if (setting != null) {
                result.put(setting, entry.substring(equals + 1));
            }
        }
        result.putIfAbsent("importCleanup", "op-made-unused");
        result.putIfAbsent("codeStyleScope", "per-lookup");
        result.putIfAbsent("constantConditions", "literals");
        result.putIfAbsent("inlineParameter", "inspection");
        result.putIfAbsent("nonJavaUsages", "refuse");
        result.putIfAbsent("kotlinRoots", "off");
        result.putIfAbsent("apiGuard", "off");
        result.putIfAbsent("producedStyle", "off");
        result.putIfAbsent("groovyUsages", "refuse");
        result.putIfAbsent("unnecessaryReturn", "off");
        result.putIfAbsent("rparenAfterDelete", "off");
        result.putIfAbsent("lambdaScope", "off");
        result.putIfAbsent("blockBlankLines", "off");
        result.putIfAbsent("realignAfterDelete", "off");
        result.putIfAbsent("foreignOverriders", "off");
        result.putIfAbsent("groovyLayout", "off");
        result.putIfAbsent("conditionalToIf", "code-style");
        result.putIfAbsent("inlineStaticImports", "qualified");
        result.putIfAbsent("jdk", "unstated");
        return result;
    }

    Map<String, Object> settings() {
        return Collections.unmodifiableMap(settings);
    }

    @Override
    public boolean checksSequencesItself() {
        return true;
    }

    @Override
    public int[] resolveAnchor(final String anchor, final Path file) throws RefactorException {
        Path realFile = toRealPath(file);
        Path repoRoot = toRealPath(GitUtil.toplevel(realFile.getParent()));
        Path shadowRoot = shadow.ensureSynced(repoRoot);
        shadow.mirrorInChangedSourceFiles(repoRoot);
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("op", "resolve_anchor");
        request.put("projectPath", shadowRoot.toString());
        request.put("file", repoRoot.relativize(realFile).toString());
        request.put("anchor", anchor);
        request.put("settings", new LinkedHashMap<>(settings));
        Map<String, Object> response = client.request(request);
        if (!"ok".equals(response.get("status"))) {
            if ("ANCHOR_MISMATCH".equals(response.get("code"))) {
                throw new AnchorMismatchException(String.valueOf(response.get("message")));
            }
            throw new RefactorException("resolve_anchor failed: " + response.get("code") + ": " + response.get("message"));
        }
        engineConfig = (String) response.get("engineConfig");
        List<?> range = (List<?>) response.get("range");
        int[] result = new int[4];
        for (int i = 0; i < 4; i++) {
            result[i] = ((Number) range.get(i)).intValue();
        }
        return result;
    }

    @Override
    public void apply(final RefactorOp op, final Path workingDir) throws RefactorException {
        applySequence(Collections.singletonList(op), workingDir);
    }

    @Override
    public void applySequence(final List<RefactorOp> ops, final Path workingDir) throws RefactorException {
        for (RefactorOp op : ops) {
            requireSupported(op);
        }
        Path repoRoot = toRealPath(GitUtil.toplevel(toRealPath(workingDir)));
        Path shadowRoot = shadow.ensureSynced(repoRoot);
        shadow.mirrorInChangedSourceFiles(repoRoot);
        List<Object> wireOps = new ArrayList<>();
        for (RefactorOp op : ops) {
            Map<String, Object> wire = new LinkedHashMap<>();
            wire.put("kind", op.getOp());
            wire.put("file", op.getFile());
            List<Object> range = new ArrayList<>();
            for (int i : op.getRange()) {
                range.add((long) i);
            }
            wire.put("range", range);
            wire.put("anchor", op.getAnchor());
            if (op.getText() != null) {
                wire.put("text", op.getText());
            }
            wire.putAll(op.getParams());
            wireOps.add(wire);
        }
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("op", "apply_sequence");
        request.put("projectPath", shadowRoot.toString());
        request.put("settings", new LinkedHashMap<>(settings));
        request.put("ops", wireOps);
        if (relocate) {
            request.put("relocate", true);
        }
        applied = new ArrayList<>();
        Map<String, Object> response = client.request(request);
        if (!"ok".equals(response.get("status"))) {
            String where = response.get("opIndex") == null ? "" : " at op " + response.get("opIndex");
            String message = "IntelliJ daemon refused the sequence" + where + ": " + response.get("code") + ": " + response.get("message");
            if ("ANCHOR_MISMATCH".equals(response.get("code"))) {
                throw new AnchorMismatchException(message);
            }
            if ("REFACTORING_NO_OP".equals(response.get("code"))) {
                throw new NoOpFailureException(message);
            }
            if ("UNSUPPORTED_OP".equals(response.get("code"))) {
                throw new UnsupportedOpException(message);
            }
            throw new RefactorException(message);
        }
        engineConfig = (String) response.get("engineConfig");
        Object gate = response.get("gateFiles");
        if (gate instanceof List) {
            for (Object file : (List<?>) gate) {
                gateFiles.add((String) file);
            }
        }
        Object appliedOps = response.get("applied");
        if (appliedOps instanceof List) {
            for (Object perOp : (List<?>) appliedOps) {
                applied.add(perOp instanceof Map ? (Map<?, ?>) perOp : Collections.emptyMap());
            }
        }
        unverifiedGroovy = new ArrayList<>();
        Object unverified = response.get("unverifiedGroovy");
        if (unverified instanceof List) {
            for (Object perOp : (List<?>) unverified) {
                unverifiedGroovy.add(perOp instanceof List ? new ArrayList<>((List<?>) perOp) : new ArrayList<>());
            }
        }
        Object touched = response.get("touchedFiles");
        if (touched instanceof List) {
            for (Object file : (List<?>) touched) {
                shadow.mirrorOut((String) file, repoRoot);
            }
        }
        Object deleted = response.get("deletedFiles");
        if (deleted instanceof List) {
            for (Object file : (List<?>) deleted) {
                shadow.mirrorOutDeletion((String) file, repoRoot);
            }
        }
    }

    @Override
    public void relocateMovedRanges(final boolean relocate) {
        this.relocate = relocate;
    }

    @Override
    public List<RefactorOp> lastAppliedOps(final List<RefactorOp> ops) {
        List<RefactorOp> result = new ArrayList<>();
        for (int i = 0; i < ops.size(); i++) {
            Map<?, ?> perOp = i < applied.size() ? applied.get(i) : Collections.emptyMap();
            Object range = perOp.get("range");
            Object text = perOp.get("text");
            if (range instanceof List && ((List<?>) range).size() == 4 && text instanceof String && !((String) text).isEmpty()) {
                int[] ran = new int[4];
                for (int j = 0; j < 4; j++) {
                    ran[j] = ((Number) ((List<?>) range).get(j)).intValue();
                }
                result.add(ops.get(i).withRange(ran, (String) text));
            } else {
                result.add(ops.get(i));
            }
        }
        return result;
    }

    /** Stops the daemon if one answers (a cold start for the next request). */
    public boolean stopDaemon() throws RefactorException {
        return client.shutdown();
    }

    static void requireSupported(final RefactorOp op) throws UnsupportedOpException {
        if (!SUPPORTED_OPS.contains(op.getOp())) {
            throw new UnsupportedOpException("IntellijEngine does not implement '" + op.getOp() + "'; supported: " + SUPPORTED_OPS);
        }
    }

    private static Path toRealPath(final Path path) throws RefactorException {
        try {
            return path.toRealPath();
        } catch (IOException e) {
            throw new RefactorException("cannot resolve " + path, e);
        }
    }
}
