#!/usr/bin/env bash
# Builds refactor-ops (quietly, incrementally) and runs it with all arguments forwarded.
# Environment:
#   REFACTOR_OPS_GRADLE_ARGS  extra Gradle arguments for the compile gate
#   REFACTOR_OPS_GATE_TASKS   optional extra checks of the gate, run in each project that owns a changed file
#                             (e.g. "checkstyleMain checkstyleTest"); a check only, not part of what a record replays
#   REFACTOR_OPS_JAVA_OPTS    extra JVM options (e.g. -Drefactorops.intellij.cacheDir=..., -Drefactorops.worktreeRoot=...)
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
(cd "$here" && ./gradlew -q installDist)
# shellcheck disable=SC2086
exec java ${REFACTOR_OPS_JAVA_OPTS:-} \
    -Drefactorops.intellij.daemonDir="$here/../intellij-refactor" \
    -Drefactorops.gradleArgs="${REFACTOR_OPS_GRADLE_ARGS:-}" \
    -Drefactorops.gateTasks="${REFACTOR_OPS_GATE_TASKS:-}" \
    -cp "$here/build/install/refactor-ops/lib/*" com.mongodb.tools.refactorops.cli.RefactorOpsCli "$@"
