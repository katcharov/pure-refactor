# refactor-ops

A tool for **validated refactoring commits**: a commit that claims to be a pure refactor embeds a
machine-readable list of the exact operations it performed, and this tool can check out the
commit's *parent*, mechanically replay those operations, and assert the result is
**byte-identical** to the commit's actual tree. If it matches, the commit provably contains those
operations and nothing else - no diff-reading required. The proof covers what the ops do to Java; Groovy usages an op could
not verify are recorded as info (see "Groovy usages the op cannot verify") and are checked by running the tests.

It works on any git repository with a Gradle Java build. The refactorings themselves are
IntelliJ IDEA's, run headlessly by the daemon in [`../intellij-refactor`](../intellij-refactor/README.md),
which this tool starts on demand.

**When to use this instead of editing files by hand:** any pure `rename`, `extract_method`,
`extract_variable`, `inline_variable`, `inline_method`, `inline_field`, parameter reorder
(`change_signature`), `remove_parameter`, `inline_parameter` (every call passes the same constant), `if_to_conditional`, `conditional_to_if`, `remove_self_assignment`, `remove_empty_if`,
`remove_unused_variable`, `join_declaration` (a split declaration), `remove_redundant_cast`, `safe_delete` of something that became unused, and `simplify_literal_condition` of a condition that became a literal.
A hand edit has no way to prove it didn't also change behavior. Anything else is edited by hand as
normal, in its own commit next to the tool commit. An agent driving the tool: read [`LLM-GUIDE.md`](LLM-GUIDE.md) first.

## The first 10 minutes

1. **Install.** A JDK 17+ on the `PATH`, `git`, and IntelliJ IDEA Community 2025.2 (build `IC-252.26830.84`, the 2025.2.3
   download from JetBrains). If it is in a standard location (`/Applications` or `~/Applications` on macOS, the JetBrains
   Toolbox, `/opt/idea-IC-*` on Linux) nothing more is needed; otherwise `export IDEA_HOME=<the install>`. Set `JAVA_HOME`
   to the JDK your project builds with. Your project needs a working `./gradlew`.
2. **Check.** `./refactor-ops.sh help` (builds the CLI on first use); `./refactor-ops.sh ops` lists the ops and
   `./refactor-ops.sh describe rename` shows one op's fields and an example.
3. **One commit.** On a clean checkout, write `ops.json` (find the line and column of the name you rename with the `awk`
   line in "Determining `range` correctly"):

   ```json
   [{"op": "rename", "file": "src/main/java/org/example/Greeter.java", "anchor": "Greeter#oldName()",
     "range": [5, 19, 5, 25], "newName": "newName"}]
   ```

   then `./refactor-ops.sh commit --ops ops.json -m "Rename oldName to newName" --repo /path/to/checkout`. The first run
   boots a headless IntelliJ (a few minutes the first time: it indexes the JDK and your dependencies); it applies the op,
   replays it independently, compiles the projects it touched and commits `PureRefactor: Rename oldName to newName` with
   the op recorded in the message.
4. **One validate.** `./refactor-ops.sh validate HEAD --repo /path/to/checkout` replays the recorded op on the parent
   and prints `PASS <sha> (tree <hash>)` when the result is byte-identical to the commit.
5. **Done.** `./refactor-ops.sh stop-daemon` (the daemon otherwise stops itself after 60 idle minutes).

The rest of this file is the reference; an agent driving the tool reads [`LLM-GUIDE.md`](LLM-GUIDE.md) first.

## Prerequisites

- JDK 17+ on the `PATH` (to run Gradle and the CLI); `JAVA_HOME` pointing at the JDK the target
  project's code is resolved against (it becomes the IDE's project SDK).
- `git`.
- For the `intellij` engine: everything under "Prerequisites" in `../intellij-refactor/README.md`
  (an IntelliJ IDEA Community 2025.2 install).
- The target repository must have a working Gradle wrapper (`./gradlew`): it is used once per
  build-file change to resolve the dependency jars, and by the compile gate.

`./refactor-ops.sh` builds the CLI with this directory's own Gradle wrapper on first use (and
incrementally afterwards) and runs it with all arguments forwarded.

## Worked example

Given `src/main/java/org/example/Greeter.java`:

```java
package org.example;

public class Greeter {

    public String oldName() {
        return "hi";
    }
}
```

An ops file renaming `oldName` to `newName`:

```json
[
  {
    "op": "rename",
    "file": "src/main/java/org/example/Greeter.java",
    "anchor": "Greeter#oldName()",
    "range": [5, 19, 5, 25],
    "newName": "newName"
  }
]
```

Run it:

```bash
./refactor-ops.sh apply --ops ops.json --dir /path/to/checkout --engine intellij
# or, to fold straight into a reviewable commit
# (commit adds the "PureRefactor: " subject prefix itself - don't put it in -m):
./refactor-ops.sh commit --ops ops.json -m "Rename oldName to newName" --engine intellij --repo /path/to/checkout
# and to check any recorded commit later:
./refactor-ops.sh validate <sha> --repo /path/to/checkout
```

Every op needs `op`, `file` (repo-relative), `anchor` (a cross-check, see below) and `range`; `text` (what the range
covers) is optional and recorded by `commit` (see "`text` and `--relocate`"). Anything else (`newName`, `name`, `order`) is
op-specific and passed straight to the engine.
`--engine` defaults to `intellij`. `--engine echo` is a test double that only does a literal-text `rename`; never use it
for a real edit.

## Determining `range` correctly

`range` is `[startLine, startCol, endLine, endCol]` - **1-based, inclusive**. Do not hand-count
columns; dump every column number next to its character for the line(s) your op touches:

```bash
awk 'NR==<line>{for(i=1;i<=length($0);i++) printf "%d:%s\n", i, substr($0,i,1)}' <file>
```

- `rename`, `inline_variable`, `inline_method`, `change_signature`, `inline_field`, `safe_delete`, `remove_parameter`,
  `inline_parameter`, `remove_unused_variable`, `join_declaration`: the range is exactly the declaring identifier (the method's, constructor's, variable's, field's,
  class's or parameter's name in its declaration). `inline_method` also takes the method name of one call, or the name in
  a method reference (`Type::name`), for that usage only; `inline_variable` the name of one read of the local, for that
  read only.
- `remove_redundant_cast`: the cast's type, `Foo` of `(Foo) x` (`long` of `(long) 10000`).
- `if_to_conditional`: the `if` keyword. `conditional_to_if`: the `?`.
- `remove_self_assignment`: the `=` of `x = x;`, `this.x = this.x;`, `a[i] = a[i];` as an expression statement.
  Accepted only where IntelliJ's `SillyAssignmentInspection` reports it (it fixes with `RemoveSillyAssignmentFix`);
  refused for a volatile variable and where the value is used (`y = (x = x)`).
- `remove_empty_if`: the `if` keyword of an `if` with an empty block. Accepted only where IntelliJ's "Statement with
  empty body" inspection reports it and `SideEffectChecker` finds none in the condition; refused with an `else` branch
  or a comment inside (the fix would delete them).
- `simplify_literal_condition`: the `if` / `while` keyword (the statement's whole condition is
  simplified), the `?` of a conditional expression (its condition), or exactly one character: the first
  character of a boolean expression (the outermost expression starting there that is built only from the
  allowed literals; point at the `t` of the `true` in `x && true`). Pointing at the deciding literal and at
  the keyword give the same result: `if (x() && false)` either way.
- `extract_variable`: the range must select *exactly one expression*; nothing is snapped or
  widened. A range one character too wide or too short is a hard failure.
- `extract_method`: either exactly one expression, or a run of whole statements from the first
  character of the first statement to the last character of the last one. **Extracting a whole
  `while`/`if`/`for`/`try` statement:** from the first character of the keyword to the closing brace
  of the statement's body, inclusive (e.g. `[165, 9, 176, 9]`); that resolves to the whole statement.
  A range that stops short of a whole statement is respected: ending at the closing brace of an
  `if` branch that has an `else` selects that branch.

## Ops apply strictly sequentially

If an ops file has more than one op, op N's `range` describes the file **after** ops 1..N-1 have
been applied, not the original file.
That includes the style steps that ran after them (a lambda fix, a deleted `return;`, a `)` joined to the line before
it): take op N's range from the file as ops 1..N-1 left it, not from an older record of the same ops made with other
settings.

**`text` and `--relocate` (re-recording ops whose ranges moved).** An op may state `"text"`: the exact text its range
covers in the file the op runs on (`"text": "oldName"`). `commit` records it for every op, so every new record has
it. An op whose range does not cover its `text` is refused (`RANGE_NOT_RESOLVED ... not the op's text`), in `validate` as
everywhere: the range stays the address and the check is only stricter. When ops are re-recorded after an earlier op's
output changed (a newer engine setting, a reordered list), `commit --relocate` (or `apply --relocate`) finds such an op
again: its `text` is looked for inside the element its `anchor` names, as whole tokens (an occurrence starting or ending
inside an identifier does not count), and exactly one occurrence is taken; none or several refuse, listing them. Each
re-located op is printed (`re-located op 3 (inline_parameter): range [...] -> [...]`); `commit` records the range it ran
on (and the independent replay runs that record strictly), `apply` prints the ops as applied. An op without `text` (a
record made before `commit` recorded it) is not re-located: add its `"text"` (the identifier, keyword or expression its
range should cover) to the ops file, then `--relocate`. `validate` never re-locates.

## `anchor` is a cross-check, not the lookup

The engine locates the target purely from `range`. `anchor` (e.g. `Greeter#oldName()`) is resolved
independently and must name exactly one element that contains the range; **disagreement is a hard
failure**, not a warning.

```
anchor := className ("." nestedClassName)* ["#" member]
member := methodName "(" [paramType ("," paramType)*] ")"   // method
        | fieldName                                         // field
```

Examples: `OrderService#place(Order,PaymentMethod,int)`, `OrderService.Validator#check(Order)`,
`OrderService#MAX_ITEMS` (a field), `OrderService` (the whole class).

Write each `paramType` unqualified and preferably **without type arguments**: a parameter declared
`Map<String, List<Order>>` is written `Map`. Type arguments are tolerated (`Supplier<T>`; commas
inside `<...>` do not split the list) and matched by erasure. An anchor naming a method an earlier
op of the same sequence created is fine.

## Ops by example

One op of each kind, as it goes in an ops file (a JSON array of such objects). `refactor-ops ops` lists them;
`refactor-ops describe <op>` prints the fields one takes and the same example. The ranges are illustrative: take yours
from the file (see "Determining `range` correctly").

`rename` (range: the name in the declaration):

```json
{
  "op": "rename",
  "file": "src/main/java/org/example/Greeter.java",
  "anchor": "Greeter#oldName()",
  "range": [5, 19, 5, 25],
  "newName": "newName"
}
```

`extract_method` (range: exactly one expression, or whole statements (first character of the first to the last of the last)):

```json
{
  "op": "extract_method",
  "file": "src/main/java/org/example/Orders.java",
  "anchor": "Orders#place(Order)",
  "range": [12, 9, 15, 10],
  "name": "validate"
}
```

`extract_variable` (range: exactly one expression):

```json
{
  "op": "extract_variable",
  "file": "src/main/java/org/example/Orders.java",
  "anchor": "Orders#total(Order)",
  "range": [20, 16, 20, 38],
  "name": "subtotal"
}
```

`inline_variable` (range: the local's name in its declaration (every use; the declaration goes), or the name of one read
(that read only; "This reference only", the declaration stays)):

```json
{
  "op": "inline_variable",
  "file": "src/main/java/org/example/Orders.java",
  "anchor": "Orders#total(Order)",
  "range": [21, 14, 21, 18]
}
```

`inline_method` (range: the method's name in its declaration (every call), or the name of one call or in one `Type::name` (that usage only)):

```json
{
  "op": "inline_method",
  "file": "src/main/java/org/example/Orders.java",
  "anchor": "Orders#discount(Order)",
  "range": [30, 12, 30, 19]
}
```

`inline_field` (range: the field's name in its declaration):

```json
{
  "op": "inline_field",
  "file": "src/main/java/org/example/Orders.java",
  "anchor": "Orders#LIMIT",
  "range": [8, 30, 8, 34]
}
```

`inline_parameter` (range: the parameter's name in its declaration):

```json
{
  "op": "inline_parameter",
  "file": "src/main/java/org/example/Orders.java",
  "anchor": "Orders#ship(Order,boolean)",
  "range": [40, 41, 40, 47]
}
```

`change_signature` (range: the method's name in its declaration):

```json
{
  "op": "change_signature",
  "file": "src/main/java/org/example/Orders.java",
  "anchor": "Orders#ship(Order,boolean)",
  "range": [40, 10, 40, 13],
  "order": ["express", "order"]
}
```

`remove_parameter` (range: the parameter's name in its declaration):

```json
{
  "op": "remove_parameter",
  "file": "src/main/java/org/example/Orders.java",
  "anchor": "Orders#ship(Order,boolean)",
  "range": [40, 41, 40, 47]
}
```

`safe_delete` (range: the name in the declaration):

```json
{
  "op": "safe_delete",
  "file": "src/main/java/org/example/Orders.java",
  "anchor": "Orders#unused()",
  "range": [50, 10, 50, 15]
}
```

`simplify_literal_condition` (range: the `if`/`while` keyword, the `?` of a conditional, or the first character of a boolean literal expression):

```json
{
  "op": "simplify_literal_condition",
  "file": "src/main/java/org/example/Orders.java",
  "anchor": "Orders#ship(Order,boolean)",
  "range": [42, 9, 42, 10]
}
```

`if_to_conditional` (range: the `if` keyword):

```json
{
  "op": "if_to_conditional",
  "file": "src/main/java/org/example/Orders.java",
  "anchor": "Orders#label(Order)",
  "range": [60, 9, 60, 10]
}
```

`conditional_to_if` (range: the `?` of the conditional):

```json
{
  "op": "conditional_to_if",
  "file": "src/main/java/org/example/Orders.java",
  "anchor": "Orders#label(Order)",
  "range": [60, 25, 60, 25]
}
```

`remove_self_assignment` (range: the `=` of the assignment):

```json
{
  "op": "remove_self_assignment",
  "file": "src/main/java/org/example/Orders.java",
  "anchor": "Orders#reset()",
  "range": [70, 15, 70, 15]
}
```

`remove_empty_if` (range: the `if` keyword):

```json
{
  "op": "remove_empty_if",
  "file": "src/main/java/org/example/Orders.java",
  "anchor": "Orders#reset()",
  "range": [71, 9, 71, 10]
}
```

`remove_unused_variable` (range: the local's name in its declaration):

```json
{
  "op": "remove_unused_variable",
  "file": "src/main/java/org/example/Orders.java",
  "anchor": "Orders#total(Order)",
  "range": [22, 16, 22, 22]
}
```

`join_declaration` (range: the local's name in its declaration):

```json
{
  "op": "join_declaration",
  "file": "src/main/java/org/example/Orders.java",
  "anchor": "Orders#total(Order)",
  "range": [24, 16, 24, 20]
}
```

`remove_redundant_cast` (range: the cast's type (`Foo` of `(Foo) x`)):

```json
{
  "op": "remove_redundant_cast",
  "file": "src/main/java/org/example/Orders.java",
  "anchor": "Orders#total(Order)",
  "range": [26, 22, 26, 26]
}
```

## Supported ops

| Engine | `rename` | `extract_method` | `extract_variable` | `inline_variable` | `inline_method` | `change_signature` | `safe_delete` | `simplify_literal_condition` | `inline_field` | `remove_parameter` | `inline_parameter` | `if_to_conditional` | `conditional_to_if` | `remove_self_assignment` | `remove_empty_if` | `remove_unused_variable` | `join_declaration` | `remove_redundant_cast` |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| `echo` (test double, only with `--engine echo`) | literal text substitution only | - | - | - | - | - | - | - | - | - | - | - | - | - | - | - | - | - |
| `intellij` (the default) | yes | yes, names the method directly | yes, names the variable directly | yes | yes | reorder only | yes | yes | yes | yes | yes | yes | yes | yes | yes | yes | yes | yes |

Op-specific params: `inline_method` (`keepDeclaration`, optional boolean), `rename` (`newName`), `extract_method`/`extract_variable` (`name`, the final
name), `change_signature` (`order`: every current parameter name, in the new order - a
permutation, so no add/remove/rename), `safe_delete` (`includeOverriders`, optional boolean).
`inline_variable`/`inline_method`/`inline_field`/`simplify_literal_condition`/`remove_parameter`/`inline_parameter`/
`if_to_conditional`/`conditional_to_if`/`remove_self_assignment`/`remove_empty_if`/`remove_unused_variable`/
`join_declaration`/`remove_redundant_cast` take none. The schema also
knows `extract_constant`, `replace_duplicates`, `move_method` and `format`; no engine implements
them (`UnsupportedOpException`).

What each `intellij` op does:

- `rename`: IntelliJ's Rename on the declaration; every reference in the project follows. Comments,
  string literals and non-Java files are not searched. A conflict (e.g. the new name is taken) is a
  hard failure carrying IntelliJ's own wording.
- `extract_method`: Extract Method with the dialog's defaults (every input variable becomes a
  parameter, in IntelliJ's order; `private`; not `static` unless it has to be), named directly.
  Duplicates are not searched for. No nullability annotation is generated. Parameter wrapping of
  the generated declaration follows the code style, or the `methodParametersWrap` /
  `methodParametersLparenOnNewLine` settings. Only generated code is formatted.
- `extract_variable`: Introduce Variable (Ctrl+Alt+V) for that one occurrence only: a local of the
  expression's own type, declared before the enclosing statement. `final` follows the project's
  `.editorconfig` (`ij_java_generate_final_locals`), never `var`. The rest of the statement keeps
  its line breaks.
- `inline_variable`: Inline Variable for a local with an initializer and no later writes; anything
  IntelliJ would ask about is refused with its question and options, except the alias question: for
  `Ctx a = b;` (`b` a local or parameter of the same type, `a` effectively final) IntelliJ asks "Keep 'b' name" /
  "Keep 'a' name"; the first (the one the editor preselects) is taken: every use of `a` becomes `b` and `a` goes. The
  second would rename `b` to `a`, which is not an inline, and is never chosen. If `b` is changed before the last use
  of `a`, IntelliJ asks another question ("Variables used in initializer are updated...") and the op refuses.
  With the range on one read of the local (not its declaration), only that read is inlined and the declaration stays:
  `InlineLocalHandler.doInline` asks its "This reference only" / "All N references" question and the first is taken
  (`RefactoringBundle` `inline.popup.this.only`). Refused, nothing changed: a write, a local without an initializer or
  written after it, the only read (inline the declaration instead), and an initializer IntelliJ's `SideEffectChecker`
  finds side effects in or that creates an object (`new`), since that would run it twice; any other question or
  conflict IntelliJ raises refuses with its wording.
- `remove_unused_variable`: the "Remove variable" fix (`RemoveUnusedVariableFix`) of IntelliJ's "Unused declaration"
  inspection (`UnusedSymbolLocalInspection`) on a local it reports as never used or only assigned; its assignments go
  with it. Refused, nothing changed: a local the inspection does not report (it is read), a resource variable, a
  comment the fix would delete, and an initializer or assigned value with side effects (the fix asks whether to keep
  them as statements; the op refuses with that question).
- `join_declaration`: the fix of IntelliJ's "Assignment can be joined with declaration"
  (`JoinDeclarationAndAssignmentJavaInspection`): `Foo x;` (or `Foo x = e0;`) followed by `x = e;` becomes
  `Foo x = e;`. Refused where the inspection does not report that declaration (e.g. a statement between them reads
  `x`), where the initializer it would drop has side effects (the fix asks; the op refuses with the question) or holds
  a comment.
- `remove_redundant_cast`: the "Remove redundant cast(s)" fix of IntelliJ's "Redundant type cast" inspection
  (`RedundantCastInspection`, analysis `RedundantCastUtil`) on the one cast the range names. Refused where the inspection
  does not report it: a cast that changes the type, an overload choice or a numeric result, and also casts IntelliJ does
  not analyse in their context (e.g. `!latch.await((long) 10000, MILLISECONDS)`, the call under `!`: the same cast in
  `return latch.await((long) 10000, MILLISECONDS);` is reported and removed); hand-edit those.
- `inline_method`: Inline Method for every call, deleting the method. Anything IntelliJ reports as a conflict (e.g.
  a javadoc `{@link}` to the method) is refused with its wording. A constructor whose body is only `this(...)` is
  inlined into every `new`, `this(...)` and `super(...)` call (`new Foo(1)` becomes `new Foo(1, -1)`). With the range
  on the method name of one call (`foo` of `foo(1)`) or of one method reference (`foo` of `Type::foo`), only that usage is
  inlined and the method stays (the dialog's "Inline this only"). A method reference is converted to a lambda first
  (`InlineMethodProcessor.inlineMethodReference`, as in the editor, for one reference and for every usage alike), then the
  call in its body is inlined; a conflict (the method's private members are not accessible from the usage) refuses. A method whose
  body is more than one `return` cannot be inlined where no statement can go (an argument of `this(...)`): make it one
  expression first (`if_to_conditional`).
  `"keepDeclaration": true` (range on the declaration) is the dialog's "Inline all and keep the method"
  (`InlineMethodDialog` passes `isDeleteTheDeclaration = !isKeepTheDeclaration()`): every call is inlined and the declaration
  stays, so the calls of a public method can be inlined by an op and the unused declaration deleted by hand. A javadoc
  `{@link}`/`@see` to the method does not refuse it then: `InlineMethodProcessor` reports one as "Inlined method is used in
  javadoc" whenever it inlines every usage and leaves the reference as it is, which still resolves to the kept method (the
  editor's Continue); without `keepDeclaration` the reference would dangle, and the op refuses. To delete such a method:
  `keepDeclaration`, then turn the links into `{@code}` by hand, then `safe_delete`. Groovy/Kotlin
  usages stay valid calls of the kept method, so they are no refusal; it is refused on the range of one call.
  IntelliJ's inliner writes a static member that the body used through a static import of its file qualified with its class
  where the target file lacks that import (`Outer.Nested.CONSTANT`). With
  `inline-static-imports=source` such a reference inside the inlined text gets the static import back from IntelliJ's own
  "Add static import for '...'" intention (`AddSingleMemberStaticImportAction`, as on that reference in the editor), unless
  the file also refers to that member qualified outside the op's text (the intention rebinds every such reference, so it is
  left qualified, logged); records made before the key keep it qualified.
- `inline_field`: Inline Field/Constant for a field with an initializer: every usage is inlined and the
  field deleted. Refused (IntelliJ's own checks): no initializer, an enum constant, never used, any write
  other than the initializer (e.g. a setter), "changed before last access" conflicts, a javadoc reference,
  an initializer not accessible from a usage.
- `safe_delete`: IntelliJ's Safe Delete (search in comments/strings and non-Java files off) of a class,
  method, field or parameter. Anything IntelliJ reports as a usage it would not delete (a call, a read of
  the field or of the parameter, a javadoc `{@link}`/`@see` to it) is refused with IntelliJ's own
  wording; nothing is changed. A top-level class that is the only one in its file takes the file with it (the file is
  removed from the working tree; its own private constructor is no use of it, any other use is refused). A parameter's `@param` tag is deleted with it; the matching argument is
  deleted at every call site, and only when IntelliJ's `SideEffectChecker` finds none (a call is fine only
  if IntelliJ classifies it side-effect free: a simple getter of a non-volatile field, `@Contract(pure =
  true)`, a known-pure library method, or a method whose purity IntelliJ infers from its body; any other
  call is refused as an unsafe usage). A method that overrides/implements another is refused (target the
  base). A method with overriders, and a parameter of a method in a hierarchy, are refused unless
  `"includeOverriders": true`, which also deletes the overriders / the matching parameters of the whole
  hierarchy. With `foreign-overriders=kotlin`, a Kotlin overrider IntelliJ resolves is deleted as its own declaration (the
  `KtNamedFunction`, by Kotlin's Safe Delete delegate; Java's Safe Delete would leave the light method in place), and a
  method that a Scala file may override (the method not private, static or final) is refused naming the file and line:
  IntelliJ has no Scala support to tell an override from a namesake, or to delete it. "May override" is read from the
  Scala file's tokens (comments and literals skipped): a `def <name>` whose innermost enclosing template (`class`, `trait`,
  `object`, an anonymous `new ... { }`) extends, in its `extends`/`with` clause, the method's class or one of its Java or
  Kotlin subtypes (by simple name; a renaming import `{Collection => JCollection}` read back), a Scala type of
  the same file that does, or a trait mixed into one; a `def` of that name in an unrelated Scala type is no refusal.
  Never extended beyond what was named: the chooser deletions IntelliJ offers (members only
  the deleted one used; the caller's own parameter that merely passes the deleted one on) are not
  selected, and a field's getter/setter are not offered. A **write-only field** (only ever assigned) goes with
  its assignments, by IntelliJ's own write usage (`SafeDeleteFieldWriteReference`: the assignment statement is
  deleted, a value that is read is not): accepted when its right-hand side is one Safe Delete itself calls safe
  to copy, or one IntelliJ's `SideEffectChecker` (what its "assigned but never accessed" fix asks) finds free
  of side effects (a pure call); otherwise refused with IntelliJ's "not safe to delete" wording. A constructor
  parameter that fed the field stays (then `remove_parameter` it).
- `remove_parameter`: IntelliJ's Change Signature (`ChangeSignatureProcessor`) removing exactly the parameter the
  range names and changing nothing else; the matching argument goes from every call site, the matching
  parameter from every overriding method, and the `@param` tag with it. Unlike `safe_delete`, a parameter that
  has an overriding hierarchy needs no flag: target the base method (a method that overrides/implements another
  is refused, as for `change_signature`). Refused, nothing changed: a varargs parameter; the parameter, or the
  matching parameter of any overrider, is referenced anywhere but its `@param` tag; any argument the op would
  remove for which IntelliJ's purity-aware `SideEffectChecker.mayHaveSideEffects` is true (a simple getter of a
  non-volatile field, `@Contract(pure = true)`, known-pure library methods and inferred purity pass; a call
  IntelliJ cannot show to be pure does not, e.g. a method whose body calls `TimeUnit.convert`); and anything
  the processor reports as a conflict (e.g. a method reference to the method). A pure argument is removed with
  whatever it could throw: removing `holder.getValue()` also removes the `NullPointerException` a null `holder`
  would have raised.
  Where removing the parameter would leave a method clashing with an overload (`private void commit(boolean reset)`
  next to `public void commit()`), IntelliJ reports the conflict and the op refuses; `rename` the method first
  (`doCommit`), then `remove_parameter`.
- `simplify_literal_condition`: IntelliJ's own quick fixes on a condition whose value the allowed literals decide.
  The literals: `true`/`false`, `null == null`/`null != null` (each `null` possibly under casts to reference types:
  `(Foo) null == null`; `null` under a cast is accepted as an operand of `==`/`!=` only, since no IntelliJ fix
  simplifies other uses such as `assertNull((Foo) null)`), `==`/`!=` between two constants of one enum,
  `java.util.Objects.equals(null, null)` (true by the JDK's specification of the method; what `inline_field` of an
  always-null field leaves in an `equals`) and, with `constants=jls-15.29`, any boolean expression that is a JLS 15.29
  constant expression as IntelliJ's `PsiConstantEvaluationHelper` computes it (`(long) -1 > (long) -1`, `1 > 2`, a
  constant variable such as `final int limit = 1; limit > 0`; not `Boolean.TRUE`, a boxed reference), combined with
  `!`, `&&`, `||` and parentheses. The selected condition
  must have a value those literals alone decide, whatever its other operands are (`false && x`, `x && false`,
  `x || true`); never a value IntelliJ's data flow deduces about the code (`int n = 1; n > 0` stays refused). A
  constant variable among other operands may still be refused by IntelliJ's own fix (its inspection ignores
  expressions containing constant references by default). The selection widens to the enclosing
  `!`/`&&`/`||` the literal still decides. `null == SomeEnum.CONSTANT` is not among the literals: it is not a JLS
  15.29 constant expression (`null` is not a constant, an enum constant is not a constant variable) and IntelliJ calls
  it "always false" only from data flow (enum constants are never null), so it is refused; hand-edit it. Then:
  - built only from the literals, or the only other operands never run (after the deciding literal) and IntelliJ's
    `SideEffectChecker` finds them side-effect free: `SimplifyBooleanExpressionFix` ("Unwrap 'if' statement",
    "Remove 'if' statement", "Simplify ... to true/false", which also collapses an enclosing `?:`, `&&`, `||`, `!`,
    `==`). `if (false) {A} else {B}` becomes B's statements in place, `if (true) {A}` A, `c ? a : b` the chosen
    branch, `x && true` `x`, `while (false)` is removed; `while (true)` is refused (nothing to simplify).
  - otherwise the fix of IntelliJ's "Pointless boolean expression" inspection, exactly as the editor offers it: an
    operand after the deciding literal never runs and is dropped (`if (false && hasW(w)) {...}` loses `hasW(w)`);
    an operand before it runs, and its side effects are kept as statements before the enclosing statement
    (`if (bump() && false) return 1;` becomes `bump();`; in a field initializer IntelliJ moves the initialization
    into an instance initializer block), unless IntelliJ finds it side-effect free (a getter), which is dropped.
    Where that leaves a literal `if`/loop/`?:` condition, `SimplifyBooleanExpressionFix` then takes it. Refused when
    the inspection reports nothing (e.g. a nullable `Boolean` operand), when the simplification would rest on a
    constant that is not an allowed literal (`Boolean.TRUE`, `1 > 2`), and for `null == null`, an enum comparison
    or `Objects.equals(null, null)` among other operands (simplify those on their own first).
  Each fix is taken only as IntelliJ titles it for the editor: `SimplifyBooleanExpressionFix`'s title states its own
  side-effect analysis, and one ending " (may change semantics)" (e.g. `this(tick() || true)`, where no statement
  can keep `tick()`'s effect) or a fix IntelliJ does not offer (it would break compilation) is refused with that
  wording; the inspection's fix must be "Simplify" or "Extract side effects and simplify".
- `inline_parameter`: IntelliJ's Inline Parameter (Ctrl+Alt+N on a parameter, `InlineParameterHandler`), for a method,
  a constructor or a public method alike. The handler's own scan of the calls decides what is inlined: every call
  (a call, `new`, `this(...)`, `super(...)`) must pass either the same constant (`wrap(e, false)` everywhere: a
  value `PsiConstantEvaluationHelper` computes, `null`, or the same final field), or, when no call passes a constant,
  the same non-constant expression (`PsiEquivalenceUtil`; `InlineParameterExpressionProcessor`, with the dialog's
  default "create a local" when the parameter is read more than once). Otherwise it is refused with the handler's
  wording ("Cannot find constant initializer for parameter", "no usages", "constant not accessible from the
  method"). For a constant: every read of the parameter becomes the value, then the parameter and the argument go
  (Change Signature, as `remove_parameter`); the value is inlined as written (`if (timeout)` becomes `if (false)`);
  simplify it next. For an expression, IntelliJ moves its evaluation into the method, so the op also requires
  `SideEffectChecker` to find it pure. Also refused, with IntelliJ's wording: a varargs parameter, a method in a
  hierarchy, a written parameter, and any conflict of the parameter deletion or of the Change Signature (e.g. a
  constructor of the same signature already exists: inline into it, or rename, first). Records made before
  `inline-parameter=handler` replay the older route (the "Method parameter always has the same value" inspection,
  which does not report constructors and entry points).
- `if_to_conditional`: IntelliJ's "Replace 'if else' with '?:'" (the fix of "'if' statement can be replaced with
  conditional or boolean expression", `SimplifiableIfStatementInspection`, as the editor offers it on the keyword):
  `if (c) { return a; } return b;` becomes `return c ? a : b;`, likewise for two assignments, a declaration and an
  overwriting assignment, two calls differing in one argument, and `yield`. IntelliJ keeps the semantics, e.g. it
  casts a primitive operand to its box where the conditional would otherwise unbox the other branch
  (`(Long) ms != null ? ...`). Refused when IntelliJ offers nothing there and when its fix would produce `&&`/`||`
  rather than `?:` (boolean branches).
- `conditional_to_if`: IntelliJ's "Replace with 'if' statement" (the fix of its "Conditional expression" inspection,
  `ConditionalExpressionInspection`, as the editor offers it): `return c ? a : b;` becomes `if (c) return a; else
  return b;`, an assignment or initializer likewise; elsewhere IntelliJ first makes room for the statement. With
  `conditional-to-if=braces` both branches of the if statement it created then get braces from IntelliJ's "Control flow
  statement without braces" fix (`ControlFlowStatementWithoutBracesInspection`, `BlockUtils.expandSingleStatementToBlockStatement`),
  whatever the file's `ij_java_if_brace_force` says (`never` would leave `if (c) x = a; else x = b;`, which a Checkstyle
  `NeedBraces` rejects): `if (c) {\n    return a;\n} else {\n    return b;\n}`; records made before the key keep the code
  style's braces. Refused
  where no statement can go (an argument of `this(...)`, a field initializer). The way to simplify
  `return null == null ? null : x;`: `SimplifyBooleanExpressionFix` does not offer to leave a `?:`'s `null` branch in a
  return or as an argument of a parameter not annotated `@Nullable`, but takes the `if`.
- `change_signature`: reorders parameters at the declaration, every call site, overrider and
  `@param`. A method that overrides/implements another is refused (target the base method). The
  parameter list is not re-laid out. Anything IntelliJ reports as a conflict is refused with its wording.

**Public API guard** (`api-guard=internal-packages`). A member is public API when it is `public` or `protected`
(interface members are implicitly public), its type is accessible from outside its package (a public top-level class,
every nested type on the way out public or protected), it is in a main source set (not a test one: the model's
`isTestSource`), and its package has no segment named `internal` (the default convention: Java's common marker of an
internal package, e.g. `com.example.internal.Foo` is not public API). Every op that deletes, renames or changes the signature
of such a member refuses with `public API: <element>; remove or change it by hand`: `safe_delete`, `inline_method` and
`inline_field` of the declaration, `remove_parameter`, `change_signature`, `rename` and `inline_parameter` (a parameter
stands for its method; `rename` and `change_signature` also check the methods that override it or that it overrides).
Ops that only rewrite the usages of public API (`inline_method` on a call, `inline_method` with `keepDeclaration`,
`inline_variable`, ...) stay allowed. There is no allow-list: a public change is made by hand. Records made before the key
guard nothing.

**Style of what an op produced** (`produced-style=inspection-fixes`). After an op, IntelliJ's own inspection fixes are applied
to the lambdas the op created or changed, and only to those (a lambda is the op's when a text range an edit of the op
produced intersects it and no lambda nested in it contains that whole range): "Statement lambda can be replaced with
expression lambda" (`CodeBlock2Expr`, `RedundantLambdaCodeBlockInspection`, fix `ReplaceWithExprFix`), then "Lambda can be
replaced with method reference" (`Convert2MethodRef`, `LambdaCanBeMethodReferenceInspection`, fix `ReplaceWithMethodRefFix`,
as its batch run reports it: a safe qualifier and a code style that accepts it). Both inspections are enabled by default in
IntelliJ. `x -> { return x.trim(); }` an inline left behind becomes `String::trim`. Records made before the key leave the code
as the processor produced it. With `lambda-scope=interior`, a deletion changes a lambda only when it lies strictly inside it:
removing the argument after `run(() -> get(), null)` leaves `run(() -> get())` (records made before the key counted a deletion
right at a lambda's start or end, and made it `run(this::get)`). With `unnecessary-return=inspection-fix`, IntelliJ's
"Unnecessary 'return' statement" inspection (`UnnecessaryReturnStatement`, `UnnecessaryReturnInspection`, fix
`DeleteUnnecessaryStatementFix`, enabled by default) runs on every `return;` an op edit produced, and only on those:
`if (true) { run(); return; }` at the end of a void method, unwrapped by `simplify_literal_condition`, leaves `run();` and no
`return;`. With `rparen-after-delete=join-lines`, a `)` that the op left alone on a line by deleting the last argument of a
call or the last parameter of a declaration (`remove_parameter`, `inline_parameter`, `safe_delete` of a parameter, and any
other op whose edit removes code right before a `)`) is joined to the line before it by IntelliJ's own Join Lines action
(`EditorJoinLines`, `JoinLinesHandler`, as Ctrl+Shift+J on that line): the last remaining argument followed by a line with
only `);` becomes `settings::getMaxAwaitTimeMS);`, a call whose only argument went becomes `transformer());`, and a
parameter list ends `final Foo foo) {`. Join Lines removes the line break and puts the formatter's spacing before `)` (none
under `ij_java_spaces_within_method_call_parentheses` / `..._method_parentheses` and their `empty_` forms set to `false`).
It runs only where the op made the `)` lone, in a Java file (or a Groovy one, `groovy-layout=on` below): an edit of the op removed code and the next non-whitespace
character after it is that `)` of an argument or parameter list; a `)` that was already first on its line before the op
stays (written that way by hand); so does one with a comment or a blank line before it, and one whose joined line would pass
the right margin (`max_line_length`): the daemon log names each one left. Records made before the key keep the `)` on its
own line. With `block-blank-lines=formatter-skip-empty`, a blank line in the whitespace an op's deletion left directly after the `{` or
directly before the `}` of a code block or class body (the first or last statements went, an inline emptied a statement,
the last member was deleted) is taken out by IntelliJ's formatter: `CodeStyleManager.reformatText` on exactly that
whitespace, with `KEEP_BLANK_LINES_IN_CODE`, `KEEP_BLANK_LINES_BEFORE_RBRACE` and `KEEP_BLANK_LINES_IN_DECLARATIONS` 0 for that
one call (`JavaSpacePropertyProcessor.processCodeBlock`: one line break after `{` and before `}`). A blank line that was already
right after the `{` (before the `}`) before the deletion stays (written so by hand), as does one before a comment after `{`
and every blank line between statements or members. The whitespace is found past empty PSI elements
(`PsiTreeUtil.prevLeaf(token, true)`): a local declaration without modifiers starts with an empty modifier list, so the
blank line left before `Foo<..> value = ...` goes too; older records state `block-blank-lines=formatter`
and keep that one. With `realign-after-delete=formatter`, a parameter or argument of a
hand-aligned list whose leading whitespace a deletion merged (the element before it went: `remove_parameter`, `safe_delete`
of a parameter, `inline_parameter`) is put back under the list's first element by IntelliJ's formatter
(`CodeStyleManager.reformatText` on exactly that whitespace, with `ALIGN_MULTILINE_PARAMETERS` for a declaration or
`ALIGN_MULTILINE_PARAMETERS_IN_CALLS` for a call true for that one call: the Java formatter aligns every element of a list to
its first). The list counts as hand-aligned from the file itself: the merged whitespace put the element at the first
element's column, and every other element of the list that starts a line is at that column too. Without it IntelliJ's
postponed formatter re-indents that whitespace under the file's code style (`ij_java_align_multiline_parameters = false`:
continuation indent). With `groovy-layout=on` both also work in Groovy files (Groovy specs that call a method an op changed),
through the bundled Groovy plugin's PSI (`GrArgumentList`, `GrParameterList`), Join Lines and formatter
(`GroovyBlockGenerator` aligns a call's arguments under `ALIGN_MULTILINE_PARAMETERS_IN_CALLS` of the file's Groovy settings);
Groovy's Change Signature reformats the whole argument list it changed (`GrChangeSignatureUsageProcessor`), so there an
argument of a hand-aligned call that this re-indented counts as the op's too: `foo(a,\n    b, removed)` keeps `b` under `a`.
`block-blank-lines` stays Java-only. Records made before these keys keep such blank lines and indents (the code style keeps blank lines (the file's code
style keeps up to `ij_java_keep_blank_lines_in_code` / `ij_java_keep_blank_lines_before_right_brace` blank lines). See "Known
limits" for the layout IntelliJ still leaves.

**Imports.** After every op, every unused import (IntelliJ's `JavaCodeStyleManager.findRedundantImports`, the
"Unused import" check) is deleted in every Java file the op actually changed (the documents modified while the op
ran), including imports that were unused before; nothing else about imports is touched (no reordering, no
star-import merging, no file the op did not change). IntelliJ's import optimizer, which a refactoring would run on
its own, is masked. An import an op adds is placed by the code style of the file the op names (`ij_java_imports_layout`
and the on-demand thresholds of the project's `.editorconfig`; `code-style=op-file` below), as a developer's IDE would. A record whose `Refactor-Engine-Config` has no `imports=`
field (made before this) replays the older rule: only the imports the op made unused are deleted.

**Usages outside Java (Groovy, Kotlin, Scala).** Three rules, by what the op does to the member (`non-java=ide-rewrite`):

1. `rename`, `remove_parameter`, `change_signature` and `safe_delete` of a parameter only rewrite usages, and IntelliJ
   rewrites the Groovy ones exactly as the editor does: the Groovy plugin's Change Signature usage processor
   (`GrChangeSignatureUsageProcessor`) edits `foo.work(1, 2)` to `foo.work(1)` / `foo.work(2, 1)`, its Safe Delete
   delegate removes the argument, and a rename renames the reference. The usage processors run headless; the daemon
   refuses when IntelliJ finds a usage outside Java that none of the processor's usages covers (it reports a Groovy
   usage it does not rewrite). A Groovy method pointer `foo.&work` is left as IntelliJ leaves it.
2. `inline_method` and `inline_field` refuse, naming file:line, when IntelliJ resolves any usage of the member in a
   non-Java file (Inline Method reports it cannot inline a reference from Groovy; inlining into a Spock interaction
   `mock.m() >> v` is meaningless). `inline_parameter` ends with a Change Signature that removes the parameter (as
   `remove_parameter`), so the Groovy plugin's usage processor drops the argument of a resolved Groovy call, a Spock
   interaction `1 * crypt.encrypt(a, b, c)` included; that keeps behaviour only when the dropped argument is the constant
   the Java callers pass (the same text, or the same string in either quote style) or a Spock wildcard `_`. Any other
   argument, a usage that is not a call (`crypt.&encrypt`), a call with named or closure arguments, or Java callers that
   pass a non-constant expression, refuses with file:line. Records made before `non-java=ide-rewrite` refuse every usage.
3. Every op that changes or removes a member (all of the above, and `rename` of a class, method or field) also looks
   for what is not a resolved reference to it, by the member's identifier, in the project's non-Java sources
   (`.groovy .gvy .gy .gsh`, `.kt`, `.scala .sc`, in a source root), by the language's rules:
   - **Groovy** is dynamic, so an unresolved mention refuses (nothing would rewrite it and the compile gate does not
     check it), with file:line, but only a mention that could reach the member: in code (not a comment, not a string
     such as a Spock feature name, not the name a declaration introduces), in a file that is in the declaring class's
     package, or names the declaring class or one of its subtypes (a simple name, or a wildcard import of the package;
     Groovy ignores `private`, so access level is no filter). A constructor's identifier is its class's name, counted
     only where a `(` follows. A mention that IntelliJ resolves to another method or variable (another overload, an
     unrelated member, a local, a parameter, a field or a property of that name: `filter = ...`; `GrCall.resolveMethod()`) is not counted, and nor is
     `q.name` where `q` has a type Groovy knows that is unrelated by inheritance to the declaring class (a `String`); an
     untyped (`def`) or `Object` qualifier, and an unqualified mention, still could reach it. The way out of a refusal is to type the Groovy usage by
     hand, or a `rename` first.
   - **Kotlin and Scala** are compiled statically: a mention that is not a resolved reference is never a refusal; the
     compile gate compiles the Gradle project of its file instead (all source sets, `integrationTest` included, and
     what depends on it), so a real broken usage fails the commit. They are found by their text on disk (comments
     included: a false positive costs a project to compile), and the files are not recorded: a replay finds them again.
     IntelliJ's K2 plugin resolves Kotlin usages of a Java member, and they are rewritten like Groovy's (and refused by
     the inline ops), provided the model makes the Kotlin directory a source root (`kotlin-roots=on`, below; without it
     K2 treats the file as a module of its own that sees nothing). There is no Scala plugin in the IDE: every Scala
     mention is gated.

**Groovy usages the op cannot verify** (`groovy-unverified=info`). Groovy here is test code only, and a broken call fails when the
tests run, so none of the Groovy refusals above stops an op any more: the Groovy mentions IntelliJ cannot resolve, the Groovy
usages an op does not rewrite (a "possible usage" of Change Signature, `GrMethodCallUsageInfo.isPossibleUsage`, which would
only be offered in the editor's preview, is dropped from the processor's usages and not rewritten) and, for `inline_method`,
`inline_field` and `inline_parameter`, the Groovy usages IntelliJ does not inline (Inline's "Cannot inline reference from
Groovy" conflict) go ahead and are recorded as info in the op's `unverifiedGroovy` array in the commit message:
`"unverifiedGroovy": [{"file": "src/test/groovy/.../FooSpecification.groovy", "line": 42, "kind": "spock-interaction"}]`
(`file` repo-relative, `line` as the op saw the file, 1-based). `kind` is `spock-interaction` for a Spock interaction
(`N * x.m(...)`, `_ * x.m(...)`, `x.m(...) >> v`: a cardinality and `*` before the call or `>>` after it, which can break
silently: the interaction then matches nothing), `call` for another call, `reference` for a usage without arguments (a method
pointer, a field, `Foo.LIMIT`). The info is not an op parameter, is never sent to the engine and is no part of what a replay
checks (the tree is); a replay produces it again, and `validate` prints a `note:` line when it does not. Run the tests that use
these usages. Kotlin and Scala are unchanged (resolved usages refuse the inline ops, mentions gate their projects). Records made
before the key refuse as described above.

A Groovy file edited by hand in the working tree is copied into the shadow like a Java one, so the rewrite starts from
it. Records made before `non-java=` replay `refuse`: every resolved usage outside Java refuses, for every op, and no
mentions are counted.

The `intellij` engine formats generated code with the **target project's own `.editorconfig`**. It
never runs against the directory you point it at: it keeps a **shadow git worktree** under
`~/.refactor-ops-cache/intellij-<8 hex of the tool checkout's intellij-refactor path>` (so two checkouts
of the tool do not share a daemon; override with `-Drefactorops.intellij.cacheDir=...`), applies the
ops there, and copies the touched files back. The first op against a repo pays a one-time cost to
boot the IDE and build a static project model; a running daemon stays warm until idle for 60
minutes.

## What the tool reads from the project

Nothing is configured. Everything the tool needs to know about the target project comes from the
project itself:

| what | where it comes from |
|---|---|
| source roots | the build's source sets (Gradle: every language's source directories, so Java compiled with Groovy, Kotlin or Scala is found); a `main` source set is production code, every other one test code; a directory counts when it directly holds a `.java` file, and never inside a build output (generated sources) |
| classpath | the external jars of every resolvable `compileClasspath` / `*CompileClasspath` configuration |
| language level | the lowest `sourceCompatibility` of the build's Java projects |
| nullability annotations | the project's own JSR 305 nicknames: annotation types in its sources meta-annotated `@TypeQualifierNickname` and `@javax.annotation.Nonnull` (`when = MAYBE`/`UNKNOWN`: its `@Nullable`; `ALWAYS`: its `@NotNull`); none, or several of a kind, leave IntelliJ's default |
| formatting | the project's `.editorconfig` (see "Supported ops" above), e.g. `ij_java_method_parameters_wrap` and `ij_java_method_parameters_new_line_after_left_paren` for a generated declaration's parameters |
| readiness | a class from the project's sources and one from its dependencies must resolve before an op runs (plus a few JDK classes) |
| compile gate | the build's own projects and project dependencies (see "Compile gate") |

The supported build is Gradle, through the repo's own wrapper (`./gradlew`); a repo without one is
refused. Each build tool is one implementation of the daemon's `BuildModel` and of this harness's
`CompileGate`.

**`validate`:** the generation settings a record states in its `Refactor-Engine-Config` (`lang`,
`nullable`, `notnull`, `method-parameters-wrap`, `lparen-newline`) are used for that replay instead
of the derived ones, so a record re-validates as it was made. A classpath that differs from the
recorded one fails the `classpath=` comparison.

## Commands

```
refactor-ops validate <rev> [--repo <dir>] [--engine <name>] [--no-compile] [--keep] [--cold]
refactor-ops apply --ops <ops.json> [--dir <dir>] [--engine <name>] [--no-compile] [--relocate]
refactor-ops commit --ops <ops.json> -m <subject> [--body <text>] [--repo <dir>] [--engine <name>] [--no-compile] [--relocate]
refactor-ops stop-daemon
refactor-ops ops
refactor-ops describe <op>
refactor-ops help [<command>]          (also --help / -h, and <command> --help)
```

- **`validate <rev>`**: parses `<rev>`'s commit message. A commit with neither a refactor-ops block
  nor the `PureRefactor: ` prefix passes trivially; exactly one of the two is a hard failure.
  Otherwise it checks the local engine's name and version against the record, creates a **detached
  git worktree at `<rev>^`**, replays the ops with the record's generation settings, compares the
  engine config the replay reports with the record's, runs the compile gate, and compares the
  resulting tree hash with `<rev>^{tree}`: `PASS <sha> (tree <hash>)` on a match, `FAIL` with the
  diff otherwise (exit 1). Never touches the caller's working tree. `--cold` stops a running daemon
  first, so the replay boots a fresh one. `--keep` leaves the replay worktree in place for
  inspection.
- **`apply --ops <ops.json>`**: applies ops directly to `--dir` (default: cwd). The one command
  that is expected to mutate a working tree.
- **`commit --ops <ops.json> -m <subject>`**: requires a clean working tree at `--repo` (default:
  cwd), applies the ops to it, independently re-replays them from `HEAD` in a throwaway worktree,
  and commits only if both trees match, with the ops embedded in the message and `PureRefactor: `
  prepended to the subject. On a mismatch nothing is committed and the applied edits are left
  staged for inspection.
- **`--relocate`** (`apply`, `commit`): an op whose range no longer covers its `text` is found again by that text inside its
  anchor (see "`text` and `--relocate`"); `commit` records the range it ran on.
- **`stop-daemon`**: asks a running IntelliJ daemon to halt and waits for it to exit.
- **`ops`**, **`describe <op>`**: list the ops; print the fields one op takes and an example of it (as in "Ops by example").
- **`help`**: every command, option and environment variable; `<command> --help` that command's. An option a command does
  not take is a usage error (exit 2).
- `--no-compile` skips the compile gate. It is the primary defense against a silently wrong edit;
  skip it only if you verify correctness another way. On `commit` it records a `PureRefactor:` commit without compiling
  (nothing else changes: the record is the same); `validate` still compiles unless it gets `--no-compile` itself. A fast rebuild
  of many commits without the gate is fine when compile and checkstyle run at the tip (all the projects the series touched)
  and `validate` of the commits runs later: the tip's compile is then what catches a wrong edit.

Exit status: 0 success/PASS, 1 FAIL or refused, 2 usage error (including an unknown option), 3 internal error (the tool
itself failed, e.g. a malformed daemon answer: not a verdict on the record).

Environment for `refactor-ops.sh`:

| Variable | Meaning |
|---|---|
| `REFACTOR_OPS_GRADLE_ARGS` | extra Gradle arguments for the compile gate |
| `REFACTOR_OPS_GATE_TASKS` | optional extra checks of the compile gate: Gradle task names (e.g. `checkstyleMain checkstyleTest`) run in each project that owns a changed file; a check only, never part of a record's replay |
| `REFACTOR_OPS_JAVA_OPTS` | extra JVM options, e.g. `-Drefactorops.intellij.cacheDir=<dir>`, `-Drefactorops.worktreeRoot=<dir>` (where `validate`/`commit` create their worktrees; default: the system temp dir) or `-Drefactorops.processTimeoutMs=<ms>` (the bound on every `git`/Gradle command the CLI runs, the compile gate included; default 3600000: a command still running then is killed and the run fails). The daemon's own `daemon.requestTimeoutMs`/`daemon.idleTimeoutMs` (see `../intellij-refactor/README.md`) are not reachable from here: they apply to a daemon started by hand |
| `IDEA_HOME` | the IntelliJ IDEA install the daemon runs on; unset: the one standard install location that holds build `IC-252.26830.84`, refused when there is none or more than one, naming what was found (see `../intellij-refactor/README.md`, "Prerequisites") |

## Commit message format

```
PureRefactor: <subject line>

<optional body>

Refactor-Ops-Version: 1
Refactor-Engine: <engineName>@<engineVersion>
Refactor-Engine-Config: <configDigest>

```refactor-ops
[ {...}, {...} ]
```
```

`commit` adds the prefix idempotently. The prefix (what a reader of `git log` sees) and the block
(what `validate` checks) are two halves of one claim; the check is exact, case-sensitive, and looks
only at the subject line. A malformed block (headers without a fence, a fence without headers,
invalid JSON) is an error, distinct from having no block.

`Refactor-Engine` names the engine and its version; for `intellij` the version (`0.6.1`, for IntelliJ IDEA build
`IC-252.26830.84`) changes whenever the same op may produce different bytes, e.g. with a new IntelliJ build. A running
daemon of another version or build is refused. A behaviour change that keeps older records replaying is a new
`Refactor-Engine-Config` field instead (below): a record without it replays the behaviour of before. For `intellij`,
`Refactor-Engine-Config` is the daemon's own description of the settings it applied and the model it
resolved against, for example:

```
model=static;lang=JDK_17;editorconfig-plugin=on;nullable=ide-default;notnull=ide-default;extract-annotations=off;method-parameters-wrap=code-style;lparen-newline=code-style;imports=unused-in-changed-files;code-style=op-file;constants=jls-15.29;inline-parameter=handler;non-java=ide-rewrite;kotlin-roots=on;api-guard=internal-packages;produced-style=inspection-fixes;groovy-unverified=info;unnecessary-return=inspection-fix;rparen-after-delete=join-lines;lambda-scope=interior;block-blank-lines=formatter-skip-empty;realign-after-delete=formatter;foreign-overriders=kotlin;groovy-layout=on;conditional-to-if=braces;inline-static-imports=source;jdk=JDK_17;classpath=<hash>
```

| field | meaning |
|---|---|
| `model=static` | the project-model kind (see `../intellij-refactor/README.md`, "Static project model") |
| `lang=` | the module language level |
| `editorconfig-plugin=on` | `.editorconfig` is honoured when formatting generated code |
| `nullable=`/`notnull=` | IntelliJ's default nullability annotations (the project's own, see above), or `ide-default` |
| `extract-annotations=off` | Extract Method generates no nullability annotation |
| `method-parameters-wrap=`/`lparen-newline=` | the wrapping overrides for a generated declaration, or `code-style` (the project's `.editorconfig`; a new record always says `code-style`, older records may name an override) |
| `imports=unused-in-changed-files` | every unused import of a file the op changed is deleted (absent in older records: only the imports the op made unused) |
| `code-style=op-file` | the whole op runs with the code style of the file it names (`CodeStyle.runWithLocalSettings`), so e.g. an import Inline Method adds follows that file's `.editorconfig` layout (absent in older records: each IntelliJ lookup on its own) |
| `constants=jls-15.29` | `simplify_literal_condition` also decides JLS 15.29 constant expressions and `null` under a reference cast (absent in older records: the literal grammar alone) |
| `inline-parameter=handler` | `inline_parameter` runs the Inline Parameter handler's steps (absent in older records: the same-value inspection's pieces) |
| `non-java=ide-rewrite` | usages outside Java: IntelliJ rewrites the resolved ones of rename/remove_parameter/change_signature/safe_delete, the inline ops refuse them, unresolved Groovy mentions that could reach the member refuse, unresolved Kotlin/Scala ones gate their projects (absent in older records: every resolved usage refuses) |
| `kotlin-roots=on` | a directory that directly owns a `.kt` file is a source root of the model (not only one owning `.java` files), so IntelliJ resolves and rewrites Kotlin usages (absent in older records: Kotlin directories are no source roots and no Kotlin usage resolves) |
| `api-guard=internal-packages` | public API (see "Public API guard") may not be deleted, renamed or have its signature changed by an op (absent in older records: no guard) |
| `produced-style=inspection-fixes` | IntelliJ's lambda inspection fixes are applied to the lambdas an op created or changed (see "Style of what an op produced"; absent in older records: left as produced) |
| `groovy-unverified=info` | Groovy usages an op cannot verify do not refuse; they are recorded as info (`unverifiedGroovy`, see "Groovy usages the op cannot verify"; absent in older records: they refuse) |
| `unnecessary-return=inspection-fix` | IntelliJ's "Unnecessary 'return' statement" fix deletes a `return;` an op produced where it is redundant (see "Style of what an op produced"; absent in older records: left as produced) |
| `rparen-after-delete=join-lines` | IntelliJ's Join Lines joins a `)` that an op's deletion of the last argument or parameter left alone on a line to the line before it (see "Style of what an op produced"; absent in older records: left on its own line) |
| `lambda-scope=interior` | a deletion counts as changing a lambda (for the lambda fixes above) only strictly inside it (absent in older records: also at its start or end offset) |
| `block-blank-lines=formatter-skip-empty` | IntelliJ's formatter takes the blank line out of the whitespace a deletion left right after a block's `{` or before its `}` (see "Style of what an op produced"; `formatter` in older records: not before a local declaration without modifiers; absent in older records: kept) |
| `realign-after-delete=formatter` | IntelliJ's formatter puts a parameter or argument of a hand-aligned list back under the first one after the element before it was deleted (see "Style of what an op produced"; absent in older records: the code style's indent) |
| `groovy-layout=on` | `rparen-after-delete` and `realign-after-delete` also work in Groovy files (see "Style of what an op produced"; absent in older records: Java files only) |
| `conditional-to-if=braces` | the if statement `conditional_to_if` creates gets braces on both branches (IntelliJ's "Control flow statement without braces" fix; absent in older records: the code style's braces) |
| `inline-static-imports=source` | a static member the body `inline_method` inlined used through a static import of its own file gets that static import in the target file (IntelliJ's "Add static import" intention; see `inline_method`; absent in older records: qualified) |
| `foreign-overriders=kotlin` | `safe_delete` with `includeOverriders` deletes a Kotlin overrider as its Kotlin declaration and refuses a method a Scala `def` of its name may override (absent in older records: the Kotlin overrider stays, a Scala one is only gated) |
| `jdk=JDK_17` | the project JDK the record was made with (the daemon's `JAVA_HOME` when it started, as IntelliJ's `JavaSdkVersion` names it); a replay on another JDK is refused with `PROJECT_MODEL_MISMATCH` (stop the daemon, set `JAVA_HOME`, retry) (absent in older records: not checked) |
| `classpath=<hash>` | a hash of the resolved dependency jars' file names, sorted (machine-independent) |

Before the daemon has answered a request the engine reports `classpath=unresolved`; the replay
itself fills it in, and the string is then compared strictly.

## Compile gate

After the ops are replayed (in `apply`, `validate` and `commit`), the harness builds, in that same
tree, every project that holds a file the replay changed and every project that depends on one of
those (transitively, by the build's own project dependencies): all of their source sets are
compiled. Nothing else runs by default: a lint task such as Checkstyle judges a whole source set, so a
violation already in the repo would fail every gate. **Optional checks:** `REFACTOR_OPS_GATE_TASKS` (or
`-Drefactorops.gateTasks`) names Gradle tasks, e.g. `checkstyleMain checkstyleTest`; each runs, in the same gate run,
in every project that *owns* a changed file (not in projects that only depend on one) and has a task of that name
(a project without it is skipped); the stderr line `compile gate: checks [...]` lists what ran. They are a check only,
not part of what a record replays (a record's `validate` runs the same gate, with the same variable if set), and a
violation fails the gate with Gradle's own report. For Gradle this is one `./gradlew -q` run with an init
script (`src/main/resources/refactor-gate.init.gradle`), which finds the projects from the build
itself: a file belongs to the project with the deepest project directory containing it. It is
independent of the engine's own opinion of its work. The engine can name more files (`RefactorEngine.additionalGateFiles`):
Kotlin/Scala sources that mention a member an op changed, which it could neither resolve nor rewrite ("Usages outside
Java"); their projects are compiled as a changed file's are, and own no check. Whatever the build itself needs (tools on the
`PATH`, credentials) the gate needs too.

## Known limits

- Kotlin overriders are found only where the daemon's model resolves Kotlin (a Kotlin-only source directory; not the
  a mixed `src/main` layout, where Kotlin is only gated). The Scala guard compares simple names, so it refuses for a
  `def` in a type extending an unrelated type of the same simple name (never the other way round), and it does not see a
  parent reached through a type alias (`type F = Foo`), a self-type (`this: Foo =>`), a Scala 3 template without braces, or
  a Scala type declared in another Scala file that extends the class (only the file's own templates are followed): delete
  or rename such an overrider by hand first.
- `extract_method` adds no `@Nullable`; a nullable return or parameter is a hand edit next to the
  tool commit.
- Extracted parameters follow IntelliJ's order (declaration order); reorder with
  `change_signature` in a separate tool commit.
- `change_signature` does not re-layout the parameter list; moving a parameter inside a
  one-per-line list can leave two parameters on one line.
- `extract_variable` does not re-wrap the statement it extracted from.
- A `)` that deleting the last argument or parameter left alone on a line is joined back by IntelliJ's Join Lines
  (`rparen-after-delete=join-lines`, see "Style of what an op produced") except after a comment or a blank line, where the
  joined line would pass the right margin (`max_line_length`), in a file neither Java nor Groovy (`groovy-layout=on`), and in
  records made before the key: there
  it stays on its own line (the deletion keeps the line break that preceded the argument, `CodeEditUtil.removeChildren`, and
  the formatter keeps line breaks, `ij_java_keep_line_breaks`). Join it by hand in a neighbouring commit, or accept it.
- Layout IntelliJ itself produces and its formatter keeps under the file's code style; no op setting changes it, so fix it
  by hand in a neighbouring commit, or accept it:
  - removing the first parameter or argument of a list joins the next one to the `(` (`ParameterListElement` /
    `PsiExpressionList` delete the whitespace after `(` with it): `new Foo(\n        a,\n        b)` without `a` is
    `new Foo(b,` and the rest keeps its lines; a middle one of a hand-aligned list is realigned
    (`realign-after-delete=formatter`, above);
  - inlining a call inside an expression lambda re-indents the whole lambda body: `InlineMethodProcessor` always
    surrounds the call with a code block first (`CodeBlockSurrounder.forExpression(...).surround()`, turning the lambda
    into a block lambda) and collapses it afterwards; the replaced body is re-indented by the postponed formatter's
    `ReindentTask` (`PostprocessReformattingAspectImpl`), and no code style setting restores the old indent. Avoid it by
    order where you can (inline inside the lambda before an op that re-wraps its enclosing call, or extract the lambda
    body first);
  - `inline_method` can leave two blank lines between members where the deleted method's declaration was (the deletion keeps
    the larger of the two whitespaces; the formatter keeps up to `ij_java_keep_blank_lines_in_declarations`); a blank line at the
    start or end of a block goes under `block-blank-lines=formatter-skip-empty` (above), except one that was there before the op.
- The daemon listens on a loopback port without authentication: fine on a single-user machine, not on a shared one.
- One refactor-ops run per cache directory at a time (`<cacheDir>/client.lock`); a second one is refused, as is a daemon of
  another version or IntelliJ build (`refactor-ops stop-daemon`, then retry) and one that runs but does not answer (busy or
  hung: wait, or end it).
- The daemon has no true request cancellation and holds one project/shadow slot at a time; a shadow
  worktree that belongs to another repository is refused (remove it or use another cache dir).
- The "no-op is always a failure" rule is deliberately conservative.
- `git commit` is used directly, so local commit hooks apply.
