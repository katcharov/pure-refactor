# pure-refactor

Validated pure-refactoring commits for Gradle Java projects. A `PureRefactor:` commit records the
exact refactoring operations it performed; `refactor-ops validate <sha>` replays them on the
commit's parent with IntelliJ IDEA's own refactoring engine, run headlessly, and requires a
byte-identical tree. The operations: `rename`, `extract_method`, `extract_variable`, `inline_variable`,
`inline_method`, `inline_field`, `inline_parameter`, `change_signature` (parameter reorder), `remove_parameter`,
`safe_delete`, `simplify_literal_condition`, `if_to_conditional`, `conditional_to_if`, `remove_self_assignment`,
`remove_empty_if`, `remove_unused_variable`, `join_declaration` and `remove_redundant_cast` (see [`refactor-ops/README.md`](refactor-ops/README.md), "Supported ops").

- [`refactor-ops/`](refactor-ops/README.md) - the CLI: records refactoring ops in a `PureRefactor:`
  commit, applies ops, and re-checks any such commit. Start here.
- [`intellij-refactor/`](intellij-refactor/README.md) - the headless IntelliJ daemon behind the
  `intellij` engine, which `refactor-ops` starts on demand.

Two separate Gradle builds, each with its own wrapper: run `./gradlew` inside the directory. Running them needs JDK 17+
(Gradle 9.7.1); `refactor-ops` itself compiles for Java 11, the daemon for Java 17 with a JDK 21 toolchain.

Quick start:

```bash
# IntelliJ IDEA Community 2025.2 (build IC-252.26830.84): found in the standard install locations, or
export IDEA_HOME="/path/to/IntelliJ IDEA Community Edition.app"
cd refactor-ops
./refactor-ops.sh commit --ops ops.json -m "Rename oldName to newName" --repo /path/to/repo
./refactor-ops.sh validate HEAD --repo /path/to/repo
```

Licensed under the Apache License, Version 2.0 (see [LICENSE](LICENSE)).
