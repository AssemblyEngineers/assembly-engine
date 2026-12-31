# Assembly Engine

Compiles `.ae` design files into exact, reviewable Minecraft world edits, applies them to a
server through the sync mod, and rolls them back.

Run the CLI from this checkout with Java 25 or newer:

```sh
./bin/ae --help
```

The launcher builds the CLI with Gradle's up-to-date checks before each run. Build
output goes to standard error. Commands use the current directory as the site, so
from a site directory run `/path/to/assembly-engine/bin/ae fmt --check`, or add the
checkout's `bin/` directory to your `PATH` and run `ae fmt --check`. `JAVA_HOME`,
when set, selects the Java runtime.

`ae plan` (including `ae --json plan`) defaults to a 6 GiB maximum Java heap. For a
larger workload, run `AE_PLAN_MAX_HEAP=8g ae plan ...`, using Java's heap size syntax.
The override also applies to `ae batch`. The process also uses memory outside the Java heap.

Tools that run several commands can keep `ae batch` open with two pipes. Send a UTF-8
JSON line on standard input and read its reply on standard output. For example, send
this line for a site at `/work/site` and keep the input open until the reply arrives.

```json
{"id":"first","site":"/work/site","args":["--json","solve","--stale"]}
```

Each reply has the request's `id`, its exit `status` and the complete `stdout` and
`stderr` strings. Give each command a distinct string ID. Use an absolute site path
and the arguments after `ae` for `solve`, `plan` without a time limit or `check`.
Commands run in order. For concurrency start several processes. To interrupt an
active solve send `{"cancel":"first"}`. The solve itself gives the reply. An invalid
line gives an `error` without an ID. An unsupported command gives the ID and an
`error`. Close either pipe to end the session and its worker. See the
[batch protocol](engine/conformance/fixtures/cli-batch/README.md) for details.

| Path | Contents |
|---|---|
| `engine/` | The Gradle build: engine, CLI, sync mod and the build gates |
| `contracts/` | Schemas, the language grammar, the sync protocol and the finding catalog |
| `engine/conformance/fixtures/` | Conformance inputs and expected outputs |

See the [contributor instructions](AGENTS.md) for repository rules and verification.
Use the [conformance fixture guide](engine/conformance/fixtures/README.md) to look up a
case or requirement ID, read its expected result, and run its suite locally.

Format and verify the build from `engine/`. The check needs a C compiler on the path as `cc`,
for the client of the test host.

```sh
./gradlew spotlessApply
./gradlew check
```

## Releases

A release holds `ae` for macOS and Linux, on arm64 and x64, the sync mod for Minecraft 1.20.1,
the script that installs `ae`, and their checksums. Each package of `ae` has its own Java
runtime and the vanilla block pack. `releaseVersion` in `engine/gradle.properties` is the
version of all of them.

To package `ae` for the system you are on, run this from `engine/`. The archive is written to
`engine/cli/build/release`. `packageCheck` also installs it in a temporary folder and plans a
site with it, and is part of `check`.

```sh
./gradlew :cli:packageAe
./gradlew :cli:packageCheck
```

To release, set `releaseVersion`, then start the Release workflow by hand on `main`. It packages
every system and drafts a release tagged `ae-<version>`, which a maintainer reads and publishes.
Before the draft it starts a new Minecraft server with the sync mod, on the oldest Fabric Loader the
mod names, and plans, applies and rolls back on it. The same check runs by hand with Java 17 or 21
as `java`, since that loader does not start on the Java 25 that the build needs. It downloads the
server and accepts the Minecraft EULA for it. Give it one package and one mod.

```sh
./gradlew :cli:packageAe :sync-mod-1.20.1:remapJar
sh sync-mod-1.20.1/src/package/check.sh cli/build/release/ae-*.tar.gz \
  sync-mod-1.20.1/build/libs/assembly-sync-mc1.20.1-*.jar
```

### Release note for inherited settings

After upgrading the Engine, old solved files with omitted members that inherit settings
may need one more solve, even on an unchanged built site. Upgrade the Engine first,
run `ae solve --stale` and accept the results before replacing components that change
inherited bindings. If you already changed both, explicitly solve the affected elements
and their readers before planning.

To return to an older Engine, keep a backup, restore compatible components and remove
the affected newer solved files before solving again. An older Engine reports `AE3005 invalid`
for the new evidence. Removing a file loses its reviewed answer. Follow these steps for
served jobs too, since an older client can offer to replace a newer file.

### Release note for written ends

Authoring API 0.2.15 adds `peersAtEnds`. Upgrade the Engine before installing solvers
that use it. Solved files under `data/solved` can contain `peerEnds` in the context or
its `proposed` part. Older Engines report `AE3005 invalid` for these files. Back them
up before downgrading, restore compatible components and files, or remove the affected
files and solve again. Refuse older served replacements over unreadable evidence.

Proposed views require guarded acceptance of the entire review, including empty answers.
The client must hold the checked inputs through commit and run `ae check-solve` again
at acceptance. Studio needs guarded acceptance support (ASS-598) before an extension
producing such offers ships. Studio at `7300f797` cannot read `solveGuard` and leaves
the job at “Solving”. Other older clients may report a generic invalid result.

### Release note for new element protections

Authoring API 0.2.16 adds `Problem.protectionsForNewElement()`. Upgrade the Engine before
installing solvers that use it. The question requires guarded acceptance, including when
the list is empty. Older Engines report `AE3005 invalid` for solved files that record the
answer. Back up these files before downgrading and restore compatible components and files
before solving again.

### Release note for kit references

Authoring API 0.2.17 adds `Problem.kitReference(member)` so a solver can reuse the
target's kit reference in a proposed edit. A change to the reference makes the solution
stale even when the files have identical bytes.

Upgrade the Engine before installing solvers that ask for kit references. Solved files
record these answers in `kitReferences` even when the kit is absent. Older Engines reject
these files. Back them up before downgrading and restore compatible components and solved
files before solving again.

### Release note for kit surface heights

Version 2 kits add partial heights to existing roles through `surfaces`. Each role
still supplies the full block for ordinary lookup and painting. A move to version 2
requires an `ae` that reads version 2 for the entire kit, including every ordinary
use. Keep version 1 for kits without partial heights.

Extension API 0.5.29 adds `Kit.surfaces()`, `Kit.surface(name)` and
`Kit.wholeSurface(name)`. A solve that asks for a surface records its kit reference,
file digest and the registry evidence of every candidate. Older engines reject
solved files with this evidence. Existing version 1 kits need no new solve.

Run `ae kit heights data/kits/sample.aekit --registry <digest> --role top --height 4/3`
to inspect the declared variants and nearest stack. Without a registry the command
shows unverified values. The [surface heights contract](contracts/surface-heights.md)
describes the workspace request and exact rounding.

### Release note for tool peers

Authoring API 0.2.18 adds overloads of `Tool.begin` and `Tool.scratch` that take a
`ToolView`. If the capture cannot supply a complete peer view, `ToolView.peers()`
returns an empty optional. A present view can answer a query with no matches.
Use `ToolView.setting(group, setting)` to read a site setting from the same capture
as the picks. An empty optional means the capture cannot answer. A present setting
can be unwritten, in which case a scalar `OrDefault` read uses its registered default.
Setting availability is independent of peer availability.

The draft with only peers used a single-component `ToolView` record. The record now
also carries a settings reader. Update single-component record patterns when compiling
against this draft. The original constructor and `peers()` accessor remain available.

### Release note for sequence previews

Authoring API 0.2.19 adds [sequence previews and explicit heights](contracts/sequence-preview.md).
Declare a sequence with a `SequencePreviewTool` and return a `SequencePreviewSession`.
The worker uses the opening capture for each draft. Studio support precedes this Engine release.

## Building an extension

Use `org.assemblyengine:extension-api:0.5.30` to register kinds and lower elements,
and `org.assemblyengine:authoring-api:0.2.19` for tools and solvers. Published versions
are available from GitHub Packages. Keep the API dependencies on the compile classpath.
The Engine supplies their classes at runtime.
Set `api` in `component.json` to the extension API level the component requires. An engine
that carries extension API 0.5.30 accepts components declaring 0.5.30 and earlier 0.5
patches. The version of `ae` shares the first two numbers of that level and counts its own
patches.

Declare extension API `0.5.30` to call `Kit.hasSurface(name)`. It returns true
for a role with declared partial heights and false for a plain or missing role.

To let water run through a cell an element sets to air, declare extension API `0.5.27`
and pass `true` as the fourth argument of `RoleDeclaration`. The role's air then counts
as in place when it holds `minecraft:water` with a nonzero `level`, including falling
water. Source water still differs. The three-argument constructor keeps ordinary air.

To validate a solution without setting cells, register
`ElementKind.noCells(name, members, reads, lowerer)` and require extension API `0.5.28`.
The lowerer still runs and may refuse the element. Return an empty list on success.
The Engine accepts it without `AE5007 sets_no_cells` and refuses any forms it returns.
Use `ElementKind.dataOnly` for a kind that only holds design data and needs no lowerer.

Finished-plan rules require extension API `0.5.28` for `Registry.finishedRule`.
Declare that level in the component descriptor. For example, a rule can test the
cell immediately above a member's position using the composed block.

```java
registry.finishedRule(new FinishedRuleDeclaration(
    new Name("shelf"), new Name("clear"), 1, new Clear()));
```

The `Clear` rule reads the cell above a position the shelf sets. A problem
blocks planning and still lets the solver of another element clear it. See the
[finished-plan examples](engine/conformance/fixtures/finished-rules/README.md).

To present a ground outline, attach `MemberPresentation.builder().footprint().build()`
to a `POSITIONS` member on an element or part kind and declare that the component
requires `0.5.23`. An editor uses the X/Z coordinates as the horizontal footprint
and preserves each written Y. `closedWhen` still controls when the outline closes.
On a `BOX` member or record field, the same flag preserves both written Y bounds.
The [members response schema](contracts/schemas/serve-members.schema.json) defines
the wire flag.

For local integration, run `./gradlew publishAllPublicationsToStagingRepository` from
`engine/`. This writes the modules, POMs, source and Javadoc jars to
`engine/build/api-repository`. [Assembly Studio](https://github.com/AssemblyEngineers/assembly-studio)
publishes the separate desktop API and test kit.
