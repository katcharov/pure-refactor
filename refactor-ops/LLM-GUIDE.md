# Using refactor-ops as an LLM

A terse playbook for an agent rewriting a branch as provably pure refactoring commits. The README is the reference;
this is how to use it well.

## The method: seed, then cascade

1. **Seed.** State one decision by hand, as the smallest edit that expresses it, in its own commit: usually making a
   value a constant in one line (`return null;`, `boolean enabled = false;`). Do it for test
   doubles and mocks the same way.
2. **Cascade.** Let ops carry the consequence: `inline_field` / `inline_variable` / `inline_method` the constant into
   its users, `simplify_literal_condition` the branches it decides, `safe_delete` / `remove_parameter` /
   `inline_parameter` what became unused or constant.

**Prefer an op over a hand edit, always.** Before hand-editing, check the op list (README, "Supported ops") and ask
whether one of IntelliJ's refactorings or quick fixes does it; if it does and the tool lacks it, say so rather than
hand-edit. Hand commits are only for what no refactoring can state: the seed itself, and argument-only cases (a
fact about the program that IntelliJ cannot prove, e.g. "this call returns null for a null argument"); put the
argument in the commit body.

## Chains in one commit

**If a step's intermediate state doesn't compile, put the chain that resolves it in the same commit; that is never a
reason for a hand edit.** The compile gate runs once, after all ops of a commit; the ops themselves work on code that
does not compile. Examples:
- a getter seeded to `return null` with `Long timeout = holder.getTimeout()` in the caller:
  `inline_method` (getter, or that call), `inline_variable` (`timeout`), then for the
  `return null == null ? null : unit.convert(null, MILLISECONDS);` it leaves `conditional_to_if` on the `?` and
  `simplify_literal_condition` on the `if` (IntelliJ does not collapse a `?:` to a `null` branch in a return); the
  middle state passes `null` to a `long`;
- `startTimeout(null)` inside `this(...)`: `if_to_conditional` on `startTimeout`'s `if` (a method with an
  if/return body cannot be inlined where no statement can go), `inline_method` at each `startTimeout(null)` call
  (range on the call's name: that call only), `simplify_literal_condition` on each `null != null ?` it leaves.
  Inlining the declaration instead would inline every call in the codebase.

Op N's range is against the file after ops 1..N-1. Work it out by applying op by op in a scratch worktree
(`apply --ops one.json --dir <scratch> --no-compile`), reading the file, then writing the next op;
finally `commit` the whole list on the real checkout (it replays and gates everything).

**Re-recording ops whose ranges moved** (an earlier op's output changed under a newer engine setting, or you reordered
the list): give each op its `"text"` (the identifier, keyword or `?` its range should cover; records made by `commit`
already have it) and `commit --relocate`. An op whose range no longer covers its text is found again by that text inside
its anchor, once (else refused, listing the occurrences: point that one by hand); the record gets the range it ran on.
Never shift ranges by trial; `validate` stays strict.

## Pointing ranges

Ranges are 1-based and inclusive; columns count characters. Never guess: dump the line.

```bash
awk 'NR==<line>{for(i=1;i<=length($0);i++) printf "%d:%s\n", i, substr($0,i,1)}' <file>
```

- Declaration ops (`rename`, `inline_*`, `safe_delete`, `remove_parameter`, `inline_parameter`, `change_signature`):
  exactly the name in the declaration. A constructor's name for a constructor. `inline_method` on a call's name or
  on the name in a method reference (`Type::name`) inlines that usage only (a method reference becomes a lambda first);
  `inline_variable` on the name of one read inlines that read only (refused for the only read, or an initializer with
  side effects or a `new`, which would run twice). `remove_unused_variable` and `join_declaration`: the local's name in
  its declaration.
- `remove_redundant_cast`: the cast's type (`long` of `(long) 10000`); refused wherever IntelliJ's
  inspection does not report the cast, even if it looks redundant (e.g. inside `!call(...)`): hand-edit those.
- `simplify_literal_condition`: the `if`/`while` keyword or the `?` (the whole condition) - or one character, the
  first of the literal (`n` of `null != null`, `f` of `false`). Use the literal for a neutral one (`x && true`).
  Pointing at the deciding literal and at the keyword give the same result.
- `if_to_conditional`: the `if` keyword; `conditional_to_if`: the `?` (the if/else it makes has braces on both branches).
- `remove_self_assignment`: the `=` of a self-assignment statement (`x = x;`); `remove_empty_if`: the `if` keyword of an
  empty-bodied `if` with no else, no comment and a side-effect-free condition. Both refuse otherwise, naming why.
- `extract_*`: exactly the expression or whole statements; one character off is a hard failure.

## What a refusal means, and the usual next op

| refusal | meaning | next |
|---|---|---|
| `RANGE_NOT_RESOLVED` | the range is not what the op needs | re-dump the line, re-point |
| `ANCHOR_MISMATCH` | anchor and range disagree | fix whichever is stale (ranges after earlier ops) |
| `REFACTORING_NO_OP` | nothing changed | wrong target, or already done |
| `REFACTORING_CONFLICT` | IntelliJ found conflicts (its wording) | resolve the cause first (often a javadoc `{@link}`: edit it by hand or `safe_delete` its target later; "used in javadoc" for `inline_method`: `"keepDeclaration": true` inlines every call and keeps the link) |
| "is used outside Java" (file:line) (`inline_*`) | a Kotlin use of a member an inline would delete | change that usage by hand first (in or before this commit), or inline nothing there |
| `public API: <element>` | the op would delete, rename or re-sign public API | see "Public API is changed by hand" |
| "another refactor-ops run is using" / "runs but does not answer" | one run per cache directory; the daemon is busy or hung | wait for the other run; never delete the cache's files |
| "the running IntelliJ daemon is version ..." | a daemon of an older build of the tool is still warm | `./refactor-ops.sh stop-daemon`, retry |
| `PROJECT_MODEL_MISMATCH` "made with project JDK" | the record names another JDK (`jdk=`) | stop the daemon, set `JAVA_HOME` to that JDK, retry |
| "would need a decision" (`inline_variable`) | IntelliJ asks a question the op cannot answer | read its options in the message; usually restructure so the variable is not modified before its last use |
| "has no value that the allowed literals alone decide" | the condition depends on code, not only literals | seed more, or inline what feeds it first |
| "simplify it on its own first" | `null == null`/enum/`Objects.equals` among other operands | point at that literal first, then the condition |
| "(may change semantics)" / "not available" | IntelliJ itself will not offer it here | restructure with other ops (a `?:` with a `null` branch in a return or argument: `conditional_to_if` first); never by hand |
| "may have side effects" (`remove_parameter`, `safe_delete`) | IntelliJ cannot show the argument is pure | inline or simplify the argument first (e.g. `inline_method` of the call, then simplify) |
| "does not report '<p>'" (`inline_parameter`) | calls pass different values | seed/inline the differing calls first |
| compile gate FAILED | the end state does not compile | add the missing chain steps to the same commit |

## Commits

- Small: one decision or one cascade per commit; a reviewer reads the ops, not the diff.
- Subjects are plain sentences ("Inline getTimeout into its callers"). Never a `Word:` prefix: that form is
  reserved for tools (`PureRefactor:` is added by `commit`); no second prefix after `PureRefactor:`.
- **Per-commit checks are the compile gate plus checkstyle**: `commit` runs the gate on every commit, and
  `REFACTOR_OPS_GATE_TASKS="checkstyleMain checkstyleTest"` adds those tasks in the projects the commit touches (for a
  project that has Checkstyle). **Unit tests run once, at the tip**, not per commit; a test edit still goes in, or before, the commit
  that would break it, so that each commit is sound on its own.
- A rebuild of many commits can skip the per-commit gate (`commit --no-compile`): allowed when compile and checkstyle run at the
  tip and `validate` of the commits runs later (it compiles by default). A skipped gate is verified at the tip, not never.
- Groovy/Spock specs are not covered by the compile gate (Groovy calls compile dynamically); run the tests at the tip.
- `validate <sha>` any record; after changing the tool, validate old records cold and warm.

## Groovy and other non-Java files

- `rename`, `remove_parameter`, `change_signature`, `safe_delete` of a parameter, `inline_parameter`: IntelliJ rewrites the
  Groovy calls itself (`foo.work(1, 2)` becomes `foo.work(1)`), as the editor does. Do not edit them by hand.
- Groovy usages an op cannot verify (unresolved, not rewritten, or not inlined) do not stop it: they go into the commit's
  `unverifiedGroovy` info (`file`, `line`, `kind`: `spock-interaction`, `call`, `reference`) and the Groovy file is left as it
  is. Read the `spock-interaction` ones first (a Spock interaction on a removed or changed method silently matches nothing),
  and run the tests at the tip.
- Kotlin and Scala are compiled: a mention there is never a refusal, the gate compiles their projects (all source sets); fix a
  broken usage in or before the commit. Resolved Kotlin usages are rewritten like Groovy's; the inline ops refuse them.
- `safe_delete` of a top-level class deletes its file when it is the only class in it; of a write-only field, also its
  assignments when IntelliJ finds their right-hand sides free of side effects.

## Public API is changed by hand

An op that deletes, renames or changes the signature of a public API member (public or protected, in a type visible outside
its package, in main code, in a package without an `internal` segment) refuses: `public API: <element>; remove or change it
by hand`. To remove a public method: `inline_method` with `"keepDeclaration": true` on its declaration inlines every call and
keeps the method; then delete the now-unused declaration by hand. Usages of public API are still rewritten by ops
(`inline_method` on one call, `inline_variable`, ...).

## Style the op leaves

After an op, the lambdas it created or changed get IntelliJ's own fixes (statement lambda to expression lambda, lambda to method
reference), a redundant `return;` it produced goes, and a `)` it left alone on a line by removing the last argument or
parameter is joined to the line before (IntelliJ's Join Lines); do not do that by hand. A `)` that was alone on its line
before the op stays, as does one after a comment or whose joined line would pass the right margin. A middle parameter or
argument of a hand-aligned list that a deletion moved is put back under the first (`realign-after-delete=formatter`), and a
blank line a deletion left right after a block's `{` or before its `}` goes (`block-blank-lines=formatter-skip-empty`). The
lone `)` and the realignment also apply to Groovy calls the op rewrote (`groovy-layout=on`), and a static member an inlined
body used through its file's static import keeps that static import (`inline-static-imports=source`) unless the file also
refers to it qualified elsewhere. Other layout
IntelliJ leaves and its formatter keeps is not changed by any op (README, "Known limits"): the first argument removed
(the next one joins the `(`), a lambda body re-indented by an inline inside it, two blank lines between members where a
method was deleted. Fix it by hand in a neighbouring commit, or accept it.

## Orderings that are the right way

- **`remove_parameter` that would collide with an existing overload** (removing the parameter makes two methods share a
  signature: IntelliJ refuses): `inline_method` the delegating overload first (it forwards to this one), then remove the
  parameter. Where the overload must stay (it is public API, `commit()` delegating to a private `commit(boolean)`):
  `rename` the private one (`doCommit`), then `remove_parameter`.
- **`safe_delete` refused for "a Scala file declares 'def <name>' ... in a type that extends"**: IntelliJ cannot see Scala;
  the guard found a Scala type that extends the method's class (or a subtype, or mixes a trait into one) with a `def` of
  that name; delete that Scala overrider by hand in an earlier commit, then `safe_delete` with `includeOverriders`.
- **A setter that is `return this`** (after the field it assigned was inlined away): `inline_method` the setter, then
  `inline_variable` on the variable it was called on, which the inline left as a plain alias.
- **A test of a helper that you are about to inline or delete**: delete that test (by hand, in or before the commit) first;
  an inline or a `safe_delete` of the helper otherwise refuses or leaves the test uncompilable.

## Constants and aliases

- `simplify_literal_condition` also accepts what is a Java constant expression (JLS 15.29: `(long) -1 > (long) -1`,
  `final int n = 1; n > 0`) and `null` under a reference cast (`(Timeout) null == null`); it still refuses what only
  data flow knows (`int n = 1; n > 0`), `Boolean.TRUE` and `null == SomeEnum.CONSTANT` (not a JLS constant; IntelliJ calls it always false only from data flow): hand-edit those.
- `inline_variable` of an alias (`Ctx a = b;`) takes IntelliJ's preselected "Keep 'b' name": every `a` becomes `b`.
  It never renames `b`. If `b` changes before the last use of `a`, it refuses with IntelliJ's question.
- When an inline puts a parameter name into a lambda that already declares one (`context1 -> context1`
  or a lambda parameter shadowing a local), follow it with a `rename` op in the same commit to restore the name.

## When a command is denied

If a command is denied (a permission, a sandbox), **stop and report it**. Never rerun it in another form, with another
tool or through a script, and never work around it (a denied `rm` is not a reason to hand-delete a cache: use a fresh
name).

## Housekeeping

One daemon per checkout's cache, and one refactor-ops run at a time on it (a second is refused: run them one after
another); `./refactor-ops.sh stop-daemon` when done, and after rebuilding the tool. `--engine` defaults to `intellij`. Pass
`REFACTOR_OPS_GRADLE_ARGS` for build flags the gate needs (e.g. a `-P` property that skips a slow verification task).
