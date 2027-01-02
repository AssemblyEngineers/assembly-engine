# Instructions for agents

These apply to every agent working in this repository, and people working by hand follow
the same standards.

## The project

Assembly Engine compiles `.ae` design files into exact, reviewable Minecraft world edits,
applies them through a server mod, and rolls them back. A kernel owns the language's shape,
spatial forms, cells, ownership, plans and applying them; extensions give element kinds
their meaning; block packs describe mod blocks; libraries are reusable design data. This
repository holds the engine, the CLI and the sync mod, in Java 25 (the sync mod's
per-version modules build at the Java level their game version needs). Assembly Studio is
a separate repository, `AssemblyEngineers/assembly-studio`.

Before changing behavior, read the relevant contracts, implementation and conformance fixtures.
Before changing module boundaries, review `engine/module-table.txt` and the module descriptors.

## Rules that are never bent

1. Nothing writes to a world except applying a plan compiled from a design. Do not add a
   command, endpoint, test helper or debugging path that writes cells any other way.
2. The design language has no loops, conditionals, user-defined functions or world reads.
   The only exception for loops is a finite list of explicitly named `each` rows in
   a template instance. Each row makes one block. No counters, ranges or expressions.
   A template may substitute a declared input for a whole value in a block of one kind.
   When a design needs logic, it is a kernel primitive or an extension feature, in Java,
   with tests.
3. No game client is ever required. If a feature seems to need one, it needs a different
   design.
4. Determinism is a contract. The same inputs produce the same bytes. No clock, no
   unseeded randomness, no hash-order iteration into output, no locale-dependent
   formatting, no floating point across a stage boundary. The forbidden-API check fails
   the build on each, and the plan hash test compiles twice under different locales and
   seeds. Only the methods that the check names, each with its reason, may read the clock,
   because the log file says when each line was written and the notice of a newer `ae` is
   due once a day, and a test proves for each that the time never reaches a plan, receipt,
   finding or other result. Adding a method to that list needs a maintainer's approval.
5. The kernel knows no domain. Roads, buildings, districts and machines live in
   extensions; mod-specific block behavior lives in block packs.
6. Applying, checking and rolling back never load extension code.
7. Modules depend only on what `engine/module-table.txt` allows. `module-info.java` and
   `moduleTableCheck` enforce it.
8. There are no baselines of any kind: no file of accepted violations, no suppression
   list, no gate that passes by default. A gate is on or off. A broken gate is fixed.
9. No Minecraft or Fabric dependency appears anywhere except the sync mod's version
   modules. The engine and the sync mod's version-free core never see game types;
   `moduleTableCheck` fails on a Minecraft or Fabric coordinate outside those modules.

If one of these seems wrong for the task in front of you, stop and say so. Do not work
around it.

## Contracts and fixtures

| Kind | Where |
|---|---|
| Schemas, the language grammar, the sync protocol and finding codes | `contracts/` |
| Behavior a contract fixes | Golden fixtures under `engine/conformance/fixtures/` |

Contracts come first. Define behavior and verify its conformance fixtures independently of
the implementation. Flag discrepancies between a contract and its implementation before
changing either.

## How to work

Work directly on `main`, the default branch on GitHub. A short-lived branch or a separate
worktree is optional.
Keep changes focused and preserve existing edits. Follow the scope and permissions of the
task when committing or publishing changes.

Edit source with your editor tools after reading the file. Never edit source through a
script, `sed` or a heredoc.

Do not add a dependency without a maintainer's approval, and confirm any dependency you propose
exists at those coordinates and is maintained. Do not build for anticipated needs:
abstract a concept the second time it appears, and remove parameters nothing uses. Search
for existing code before writing a helper.

## Verifying work

Run Gradle from `engine/` with the daemon and omit `clean`. Run the affected tests and
gates while developing. For behavior changes, check that the tests catch the regression.
Before publishing to `main`, format the code and run the full check.

```sh
./gradlew spotlessApply
./gradlew check
```

Check the final diff, including any formatting changes. Report what changed, which checks
ran and their results, and any checks still pending. Use `:<module>:test` and
`:<module>:conformance` to target a module's available test suites.

## Writing

Commit subjects are plain and imperative and describe the change. No attribution or
sign-off trailers for a tool.

Comments and documentation explain why, never what the code used to be or who asked for
it. Use American spelling and sentence-case headings. Reserve bold for labels a reader
will look up. Use commas, periods or parentheses in place of em and en dashes.

## Printing and logging

Product code never uses `System.out`, `System.err`, `IO.println`, `printStackTrace()` or
`Thread.dumpStack()`. The `strayPrinting` check refuses them everywhere but in `ProcessStreams`, the
only class that reads `System.out` and `System.err`. A command writes its output to the stream it is
given. Log everything else through SLF4J. Logging never changes what a command prints, its status or
any file it writes.

| Level | What to log |
|---|---|
| `ERROR` | A fault in the product itself: a broken invariant, or a file that could not be written |
| `WARN` | A refusal, or a problem the product worked around |
| `INFO` | The start, the end and the result of a command, a process or a job |
| `DEBUG` | Detail that helps only while looking for a cause |

Never log a password, key or token, the name of a user, the name or address of a server, the
contents of a design file, or a conversation with an agent. Never log a server profile, a request
header or a whole settings file either. Masking is a second line of defense, not a reason to pass
such a value. Messages of exceptions can quote these, so log the type and the stack without the
message when the exception comes from a file, a request or an extension.

## Java checks

Use explicit imports, named domain types and operations with one clear responsibility. Keep parsing,
validation and state changes distinct. Document the invariant, failure mode or ordering that a reader
cannot infer from the code. Give changes a focused regression test.

Run `./gradlew spotlessApply` from the Gradle build root, inspect the diff and run the affected
tests. Run `./gradlew check` before publishing. Spotless uses Google Java Format. Checkstyle
checks imports, spacing, nesting, method length (80 nonblank lines) and cyclomatic complexity
(15) across the source tree. Split work at a boundary that has a clear name and invariant.
See `build/reports/checkstyle/javaQuality.html` for the full report.

Write comments, tests and examples that a reader can understand from this checkout alone.
Use portable paths and synthetic examples. Keep credentials and personal data out of commits.
