# intellij-refactor

A headless IntelliJ IDEA daemon that performs real Java refactorings (`rename`,
`extract_method`, `extract_variable`, `inline_variable`, `inline_method`, `inline_field`, `change_signature`,
`safe_delete`, `remove_parameter`, `inline_parameter`, `if_to_conditional`, `conditional_to_if`, `remove_self_assignment`,
`remove_empty_if`, `simplify_literal_condition`, `remove_unused_variable`, `join_declaration`, `remove_redundant_cast`) with
IntelliJ's own refactoring engine, over a small JSON-line TCP protocol. It backs `refactor-ops`'
`intellij` engine, which is what a user drives - see [`../refactor-ops/README.md`](../refactor-ops/README.md)
to *perform* a refactoring. This document covers building, running and talking to the daemon.

You never start the daemon by hand in normal use: `refactor-ops` reads `<cacheDir>/daemon.port`
and, if no daemon answers, launches one detached with the command below and waits until it answers
`ping`.

## Prerequisites

- IntelliJ IDEA Community 2025.2, build `IC-252.26830.84` (2025.2.3), installed. The build finds it through, in order, the
  Gradle property `-PideaHome=<path>` (or `ideaHome=` in a `gradle.properties`), the `IDEA_HOME`
  environment variable, or else the standard install locations, used only when exactly one of them holds that build
  (its `product-info.json`): macOS `/Applications` and `~/Applications` (`IntelliJ IDEA Community Edition.app`,
  `IntelliJ IDEA CE.app`), the JetBrains Toolbox app directories (`~/Library/Application Support/JetBrains/Toolbox/apps`,
  `~/.local/share/JetBrains/Toolbox/apps`), Linux `/opt/idea-IC-*` / `/opt/idea-community*` and the snap
  (`/snap/intellij-idea-community/current`). None, or several, stops the build with an error naming every install found
  and its build. `refactor-ops` applies the same rule when `IDEA_HOME` is unset and passes the install it found as
  `-PideaHome`. The daemon runs the install in its own sandbox; a running GUI
  instance of the same install is not touched.
- This directory's own Gradle wrapper (Gradle 9.7.1, as required by the IntelliJ Platform Gradle
  Plugin 2.x). A JDK 21 toolchain to build against IC 2025.2; the Foojay resolver provisions one if
  none is installed.
- `JAVA_HOME` pointing at the JDK the target project's code is resolved against (it becomes the
  project SDK).
- The **target repo** must have a working Gradle wrapper: the daemon runs it once per build-file
  change, outside the IDE, to resolve the dependency jars (see "Dependency classpath").

## Building

```bash
./gradlew compileJava
```

## Running the daemon

```bash
./gradlew runIde --console=plain -Ddaemon.cacheDir=/path/to/cache
```

`runIde` launches a sandboxed IDE (config/system/plugins/log under `.intellijPlatform/sandbox/`,
never the user's own IDE configuration) with `-Djava.awt.headless=true` and the IDE's Gradle
plugins suppressed. Optional: `-Ddaemon.requestTimeoutMs` (default 600000),
`-Ddaemon.idleTimeoutMs` (default 3600000).

The first request on a fresh sandbox pays for indexing the JDK, the dependency jars and the repo;
later daemons reuse the sandbox's persistent index.

### Cache directory

`-Ddaemon.cacheDir` (`refactor-ops` always passes it: by default
`~/.refactor-ops-cache/intellij-<8 hex of this directory's canonical path>`, so two checkouts of the tool never
share one) holds `daemon.port`, `daemon.pid`,
`daemon.lock` (one daemon per cache directory), the cached build model `gradle-model-<hash>.txt`
(with `gradle-model.out`, the last Gradle run's output, and the copied `refactor-model.init.gradle`),
`gradle-project-cache/`, the shadow worktree `shadow/` (maintained by `refactor-ops`) and the IDE
project `shadow-ide-project-<8 hex of the model digest>/` (the digest is in the name so IntelliJ's per-project
caches, keyed by path, are never shared between models). `refactor-ops` appends the daemon's output to `daemon.log` across
restarts.

There is one IDE sandbox, so only one daemon can run on a machine at a time, whatever its cache
directory.

### Wire protocol

One JSON object per line, both directions, over TCP on `127.0.0.1`.

| Request | Response |
|---|---|
| `{"op":"ping"}` | `{"status":"ok","name":"intellij-daemon","version":"0.6.1","ideBuild":"IC-252.26830.84","hasOpenProject":...}` |
| `{"op":"shutdown"}` | `{"status":"ok"}`, then the daemon halts |
| `{"op":"resolve_anchor","projectPath":...,"settings":{...},"file":...,"anchor":...}` | `{"status":"ok","range":[sl,sc,el,ec],"engineConfig":...}` |
| `{"op":"apply","kind":...,"projectPath":...,"settings":{...},"file":...,"range":[...],...params}` | `{"status":"ok","touchedFiles":[...],"engineConfig":...}` |
| `{"op":"apply_sequence","projectPath":...,"settings":{...},"ops":[{"kind":...,"file":...,"range":[...],"anchor":...,...params},...]}` | `{"status":"ok","touchedFiles":[...],"engineConfig":...}` |

`kind` is one of `rename` (`newName`), `extract_method` (`name`), `extract_variable` (`name`),
`inline_variable`, `inline_method` (`keepDeclaration`, optional boolean), `inline_field`, `change_signature` (`order`),
`safe_delete` (`includeOverriders`, optional boolean), `remove_parameter`, `inline_parameter`, `if_to_conditional`,
`conditional_to_if`, `remove_self_assignment`, `remove_empty_if`, `simplify_literal_condition`, `remove_unused_variable`,
`join_declaration`, `remove_redundant_cast`. An `apply_sequence` answer
also carries `deletedFiles` (files an op deleted), `gateFiles` (Kotlin/Scala files the compile gate must cover) and
`unverifiedGroovy` (per op, the Groovy usages it went ahead with). `file` is relative to
`projectPath`; `touchedFiles` likewise.

`settings` is optional and carries the settings a record states, so it replays as it was made:
`languageLevel` (an IntelliJ `LanguageLevel` name), `nullable`, `notNull` (a fully qualified name, or
`ide-default`), `methodParametersWrap` (`code-style`, `do-not-wrap`, `wrap-if-long`,
`chop-down-if-long`, `wrap-always`), `methodParametersLparenOnNewLine` (`code-style`, `on`, `off`), `jdk` (a
`JavaSdkVersion` name such as `JDK_17`: a different project JDK is `PROJECT_MODEL_MISMATCH`; `unstated` for a record that
names none), and one key per behaviour setting below (`importCleanup`, `codeStyleScope`, `constantConditions`,
`inlineParameter`, `nonJavaUsages`, `kotlinRoots`, `apiGuard`, `producedStyle`, `groovyUsages`, `unnecessaryReturn`,
`rparenAfterDelete`, `lambdaScope`, `blockBlankLines`, `realignAfterDelete`, `foreignOverriders`, `groovyLayout`, `conditionalToIf`, `inlineStaticImports`; each defaults to the current behaviour, and a record made before the setting states its older value).
Whatever it leaves out the daemon derives from the target project (see "Static project model" and
"Code style and generation settings"). An unknown key or value is `BAD_REQUEST`.
`engineConfig` is the resulting `Refactor-Engine-Config` string (see "Engine config" below).

Any failure is `{"status":"error","code":"...","message":"..."}`, never a dropped connection or a
silent success. Codes include `BAD_REQUEST`, `FILE_NOT_FOUND`, `RANGE_NOT_RESOLVED`,
`ANCHOR_MISMATCH`, `REFACTORING_FAILED`, `REFACTORING_CONFLICT`, `REFACTORING_NO_OP`,
`UNSUPPORTED_OP`, `PROJECT_NOT_READY`, `PROJECT_MODEL_MISMATCH`, `PROJECT_MODEL_CHANGED`,
`MODEL_FAILED`, `TIMEOUT`. An `apply_sequence` failure also carries `"opIndex":N`; the rest of
the sequence is aborted, the sequence's in-memory edits are discarded and nothing is saved (a
sequence saves once, at the end, on success only).

The daemon **always locates the target from `range`, never from `anchor`**. In `apply_sequence` each
op's anchor is resolved independently (in the op's own file, against the live PSI, so it can name a
method an earlier op of the sequence created) and must contain the range. Every op is backstopped
by a before/after comparison of the file's text: success without a change is `REFACTORING_NO_OP`.

How each kind finds its target:

- `rename`, `inline_variable`, `inline_method`, `inline_field`, `change_signature`, `safe_delete`, `remove_parameter`,
  `inline_parameter`: the range must be exactly the name identifier of a declaration (`InlineParameterOps`);
  `inline_method` also takes the method name of a call, for that call only (`InlineMethodProcessor`'s inlineThisOnly).
- `if_to_conditional`: the `if` keyword; `conditional_to_if`: the `?` (both `IfToConditionalOps`).
- `remove_self_assignment`: the `=` token; `remove_empty_if`: the `if` keyword (both `RedundantStatementOps`).
- `remove_unused_variable`, `join_declaration`: the local's name in its declaration; `remove_redundant_cast`: the cast's
  type; `inline_variable` on the name of one read inlines that read only (all `LocalCleanupOps`).
- `simplify_literal_condition`: the `if`/`while` keyword, the `?` of a conditional expression, or exactly one
  character (the first of a boolean expression); see `ConditionOps` for the literals, the precondition and which of
  IntelliJ's fixes (`SimplifyBooleanExpressionFix`, the "Pointless boolean expression" inspection's) applies.
- `extract_variable`: the range must span exactly one expression (the platform's
  `findExpressionInRange`, accepted only on an exact match, so the slop it tolerates for an editor
  selection cannot silently shrink a recorded op).
- `extract_method`: exactly one expression if the range spans one; else the statements the
  platform's `findStatementsInRange` returns; if that finds none because the range ends inside a
  nested statement, both ends are widened to the outermost statement the range still covers in
  full (a range from a `while`'s keyword to its body's closing brace selects the whole `while`).

### Lifecycle

- One daemon per cache directory (`FileLock` on `daemon.lock`), one IDE sandbox per machine.
- Requests run one at a time on a worker thread, bounded by `daemon.requestTimeoutMs`. A request
  that exceeds it gets `TIMEOUT` and the daemon halts (there is no mid-refactoring cancellation);
  the next client call starts a fresh one.
- Idle for `daemon.idleTimeoutMs` with no requests: the daemon halts.
- The process always ends with `Runtime.getRuntime().halt(...)`, never `System.exit()`.

## Code style and generation settings

Generated code is formatted with the **target project's own** code style: the bundled EditorConfig
plugin (a checked `<depends>` in `plugin.xml`) reads the repo's `.editorconfig` (e.g.
`ij_java_generate_final_parameters = true` makes extracted parameters `final`).

On top of that, `GenerationSettings` applies these ordinary IntelliJ settings:

- nullability: IntelliJ's default Nullable/NotNull annotations, as requested or else the project's
  own: `NullabilityConvention` searches the project's sources for annotation types meta-annotated
  `@javax.annotation.meta.TypeQualifierNickname` and `@javax.annotation.Nonnull` (`when = MAYBE` or
  `UNKNOWN`: `@Nullable`; `ALWAYS`, the default: `@NotNull`); exactly one of a kind is used, none or
  several leave IntelliJ's default;
  Extract Method's "generate annotations" toggle is always **off** (it would emit a redundant
  not-null annotation under a package-level non-null default), so extraction adds no annotation;
- when `methodParametersWrap`/`methodParametersLparenOnNewLine` are set, Java's
  `METHOD_PARAMETERS_WRAP` (`do-not-wrap`, `wrap-if-long`, `chop-down-if-long`, `wrap-always`) and
  `METHOD_PARAMETERS_LPAREN_ON_NEXT_LINE`: e.g. `chop-down-if-long` + `on` chops a generated
  declaration longer than `max_line_length` down one parameter per line after `(`, and leaves one
  that fits on one line. Applied to `extract_method`/`extract_variable` only; processors reformat
  only what they generate.
- `constantConditions` (`jls-15.29`, the default; `literals` replays records made before it): whether
  `simplify_literal_condition` also decides JLS 15.29 constant expressions (`PsiConstantEvaluationHelper`) and `null`
  under a reference-type cast; see `ConditionOps`. `Refactor-Engine-Config` states `constants=jls-15.29`.
- `inlineParameter` (`handler`, the default; `inspection` replays records made before it): whether `inline_parameter`
  runs the steps of IntelliJ's Inline Parameter handler or the "same value" inspection's; see `InlineParameterOps`.
  `Refactor-Engine-Config` states `inline-parameter=handler`.
- `nonJavaUsages` (`ide-rewrite`, the default; `refuse` replays records made before it): how usages in Groovy/Kotlin/Scala
  files are treated; see `ForeignUsages` and "Usages outside Java" in `refactor-ops/README.md`. `Refactor-Engine-Config`
  states `non-java=ide-rewrite`.
- `importCleanup` (`unused-in-changed-files`, the default; `op-made-unused` replays records made before it): after
  the op, `ImportCleanup` deletes every import `JavaCodeStyleManager.findRedundantImports` reports in each Java
  file whose document changed during the op (a per-op `DocumentListener`), in one write command; the refactorings'
  own import optimizer (`OptimizeImportsRefactoringHelper`) is masked for the op, so nothing is reordered.
- `codeStyleScope` (`op-file`, the default; `per-lookup`): the op runs under `CodeStyle.runWithLocalSettings` with its
  file's code style. `kotlinRoots` (`on`; `off`): directories owning Kotlin files are source roots (`StaticProjectModel`).
  `apiGuard` (`internal-packages`; `off`): `ApiGuard` refuses ops that delete, rename or change public API. `producedStyle`
  (`inspection-fixes`; `off`) and `unnecessaryReturn` (`inspection-fix`; `off`): `ProducedStyle` applies IntelliJ's lambda
  and unnecessary-return fixes to what the op produced. `rparenAfterDelete` (`join-lines`; `off`): `RparenJoin` runs
  IntelliJ's Join Lines (`EditorJoinLines`) on the line before a `)` the op's deletion of a last argument or parameter left
  alone on a line. `groovyUsages` (`info`; `refuse`): Groovy usages an op cannot verify
  are recorded, not refused (`ForeignUsages`). `blockBlankLines` (`formatter-skip-empty`; `formatter`, `off`) and
  `realignAfterDelete` (`formatter`; `off`): `MergedWhitespace` reformats the whitespace an op's deletion merged.
  `groovyLayout` (`on`; `off`): `RparenJoin` and the realignment also in Groovy files (`GroovyLayout`, the bundled Groovy
  plugin's PSI). `conditionalToIf` (`braces`; `code-style`): `IfToConditionalOps` applies IntelliJ's "Control flow
  statement without braces" fix to both branches of the if statement `conditional_to_if` created. The first value is the
  default; the others replay records made before it. `inlineStaticImports` (`source`; `qualified`):
  `InlinedStaticImports` runs IntelliJ's "Add static import" intention on a member the inlined body used through its file's
  static import.

Persisted "what I chose last time" refactoring settings that outrank the code style are reset
before each op: `JavaRefactoringSettings.INTRODUCE_LOCAL_CREATE_FINALS`/`INTRODUCE_LOCAL_CREATE_VAR_TYPE`
(so a generated local is `final` exactly when `ij_java_generate_final_locals` says so, and never `var`).

## Static project model

The daemon does **not** import the target repo as a Gradle project. `StaticProjectModel` writes
IntelliJ's own JPS files next to the repo (`<repo>-ide-project`, so a `git clean -fdx` of the repo
cannot delete them) and opens them:

| File | Contents |
|---|---|
| `.idea/misc.xml` | project SDK `intellij-refactor-jdk` (registered from `JAVA_HOME` and persisted before any project opens), the language level |
| `.idea/modules.xml` | the single module `refactor-target` |
| `refactor-target.iml` | content root = the repo; source roots = every source directory of a build source set (`BuildModel`) that directly owns a `.java` file and is not inside a build output (`main` source sets production, the rest test); excludes = `.git` and `.gradle`/`.kotlin`/`build`/`out` under every project directory; inherited SDK; the `gradle-classpath` library |
| `.idea/libraries/gradle_classpath.xml` | the resolved dependency jars |

The files are rewritten from the spec on every open, so the model is a function of the tree, its
build model and the requested language level only (else the lowest `sourceCompatibility` of the
build's Java projects). After opening, the loaded model is read back and compared with the
spec; a difference is a hard refusal (`PROJECT_MODEL_MISMATCH`). A warm request refreshes the source
roots from disk and re-derives the spec; if the tree or the settings now imply a different model, or
the nullability settings differ, the project is closed and reopened.

### Readiness gate

Before every op (and every request), `ProjectReadiness.assertReady` refuses - never repairs -
unless the project is in smart mode, the project SDK is present and in the JDK table, the loaded
model still equals the one verified at open time, and the probe types resolve project-wide and in
the target file's scope: `java.lang.RuntimeException`, `java.util.function.Supplier`,
`java.sql.SQLException`, plus the first class of the model's first source root and the first class of
its first jar that has one (so the project's sources and its dependencies are indexed). Without a JDK, generated `throws`
clauses come out wrong in both directions; with a half-indexed JDK (`java.lang` resolving,
`java.util` not), Extract Method infers `void` where a lambda says `Void`. If the probes never
resolve, the request fails at once with `PROJECT_NOT_READY` (once IntelliJ has nothing left to scan or index)
naming the probes that do not resolve; nothing is waited out or repaired. Nothing needs deleting by hand:
the index of the run sandbox is kept trustworthy by the sandbox state record, below.

### Sandbox state

The daemon always ends with `Runtime.halt`. IntelliJ keeps its per-file "indexed" flags in the memory-mapped
VFS (they survive a halt) but writes the index data from a flusher that skips rounds while indexing or edits
are running, so a short-lived daemon used to leave a sandbox whose flags said "indexed" while the JDK's stubs
were missing (no JDK type resolved, ever). So `SandboxState`: on an orderly end (shutdown request or idle
timeout) the daemon flushes IntelliJ's index storages, bounded by `-Ddaemon.flushTimeoutMs` (default 30 s), and
records `clean` in `system_runIde/refactor-daemon.state`; at start it reads the record, and if it is not `clean`
(killed, crashed, request timeout, a flush that timed out or failed, or a sandbox from before the record
existed) it logs `sandbox state: UNCLEAN` and asks IntelliJ to rebuild all its indexes once
(`FileBasedIndexImpl.requestRebuild`, before the first project opens): one full re-index (a few seconds for the
JDK, more for a large project). This is decided from the record at start, never as a reaction to a failed probe.

A post-readiness watchdog records the first `ModuleRootListener`/`ProjectJdkTable` event; the next
request compares the model description with the verified one and refuses on any difference.

### Build model

`BuildModel` is what the target repo's own build says about it; `BuildModel.load` picks the
implementation for the build the repo uses (today only Gradle, through the repo's `./gradlew`; a
repo without one is refused with `MODEL_FAILED`). Another build tool is another implementation.

`GradleBuildModel` runs the repo's own `./gradlew` once, outside the IDE, with
`src/main/resources/refactor-model.init.gradle`:

```bash
<repo>/gradlew -q --init-script refactor-model.init.gradle \
  --project-cache-dir <cacheDir>/gradle-project-cache printRefactorModel
```

It prints every project and its directory, each Java project's `sourceCompatibility`, every source
set's source directories (every language's, so Java compiled with Groovy, Kotlin or Scala is found),
and every external jar of every resolvable `compileClasspath`/`*CompileClasspath`, with project
dependencies filtered out, so nothing is built. The result is cached in
`<cacheDir>/gradle-model-<hash>.txt` (paths inside the repo relative to it), keyed by a hash of
every build file that could change it; delete the file to force a re-read. A cached entry naming a
missing jar is re-read.

### Engine config

Every project request answers with the `Refactor-Engine-Config` string for the open project and
the request's settings:
`model=static;lang=<level>;editorconfig-plugin=on|off;nullable=<fqcn>|ide-default;notnull=<fqcn>|ide-default;extract-annotations=off;method-parameters-wrap=<value>;lparen-newline=<value>`,
then the behaviour settings a record states (`imports=`, `code-style=`, `constants=`, `inline-parameter=`, `non-java=`,
`kotlin-roots=`, `api-guard=`, `produced-style=`, `groovy-unverified=`, `unnecessary-return=`, `rparen-after-delete=`, `lambda-scope=`, `block-blank-lines=`,
`realign-after-delete=`, `foreign-overriders=`, `groovy-layout=`, `conditional-to-if=`, `inline-static-imports=`; each only when not at its
pre-setting value, see `refactor-ops/README.md`), `jdk=<JavaSdkVersion>` (unless the record names none), and
`classpath=<hash>`, where the hash is the first 16 hex characters of SHA-256 over the sorted jar file names, each
followed by a newline.

## Known limits

- Layout IntelliJ produces and its formatter keeps (a `)` alone after the last argument is removed, a parameter re-indented
  after a hand-aligned one is removed, a lambda body re-indented by Inline Method, blank lines left where something was
  deleted): see "Known limits" in `refactor-ops/README.md`.
- No authentication on the loopback port: for a single-user machine.
- One open project at a time; a request for another path closes the current one.
- `change_signature` moves parameter elements and does not re-layout the list.
- `extract_variable` does not re-wrap the statement it extracted from.
- Extract Method's duplicate search is not used; duplicates are left alone.
