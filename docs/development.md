# Working on Assembly Engine

## Run it from a checkout

Run the CLI from this checkout with Java 25 or newer:

```sh
./bin/ae --help
```

The launcher builds the CLI with Gradle's up-to-date checks before each run. Build
output goes to standard error. Commands use the current directory as the world, so
from a world's directory run `/path/to/assembly-engine/bin/ae fmt --check`, or add the
checkout's `bin/` directory to your `PATH` and run `ae fmt --check`. `JAVA_HOME`,
when set, selects the Java runtime.

`ae plan` (also as `ae --json plan` or `ae --short plan`) defaults to a 6 GiB maximum Java heap. For a
larger workload, run `AE_PLAN_MAX_HEAP=8g ae plan ...`, using Java's heap size syntax.
The override also applies to `ae batch`. The process also uses memory outside the Java heap.
A command that fills its heap says how much it had, and `ae plan` and `ae batch` name this
setting with twice that limit.

Each run writes a log file that says which command ran, how it ended and why it failed.
The files are in `~/Library/Logs/Assembly Engine` on macOS, in
`%LOCALAPPDATA%\Assembly Engine\Logs` on Windows and in
`~/.local/state/assembly-engine/logs` on Linux. Days and times in them are in UTC,
whatever the computer's time zone. They are kept for 14 days and take at most 50 MB. Set
`AE_LOG=off` to write none. The tests of this repository run with it off.

Tools that run several commands can keep `ae batch` open with two pipes. Send a UTF-8
JSON line on standard input and read its reply on standard output. For example, send
this line for the assembly `bay` in `/work/world` and keep the input open until the reply
arrives. The member for the world's path is still called `site`.

```json
{"id":"first","site":"/work/world","args":["--json","solve","--assembly","bay","--stale"]}
```

Each reply has the request's `id`, its exit `status` and the complete `stdout` and
`stderr` strings. Give each command a distinct string ID. Use an absolute path
and the arguments after `ae` for `solve`, `plan` without a time limit or `check`.
Commands run in order. For concurrency start several processes. To interrupt an
active solve send `{"cancel":"first"}`. The solve itself gives the reply. An invalid
line gives an `error` without an ID. An unsupported command gives the ID and an
`error`. Close either pipe to end the session and its worker. See the
[batch protocol](../engine/conformance/fixtures/cli-batch/README.md) for details.

## Where things are

| Path | Contents |
|---|---|
| `engine/` | The Gradle build: engine, CLI, sync mod and the build gates |
| `contracts/` | Schemas, the language grammar, the sync protocol and the finding catalog |
| `engine/conformance/fixtures/` | Conformance inputs and expected outputs |

## Build and check

See the [contributor instructions](../AGENTS.md) for repository rules and verification.
Use the [conformance fixture guide](../engine/conformance/fixtures/README.md) to look up a
case or requirement ID, read its expected result, and run its suite locally.

Format and verify the build from `engine/`. The check needs a C compiler on the path as `cc`,
for the client of the test host.

```sh
./gradlew spotlessApply
./gradlew check
```

## Published APIs

`extension-api` and `authoring-api` are published as libraries, each with its own version in its
`build.gradle.kts`. A published version never changes, so a change to what the library offers needs
a new number, also when it only adds something.

`published-api.txt` in each of these modules holds the last published version and what that version
offers: the modules it requires, the exported packages and, in them, the public and protected types
and members with their generic types, annotations and the values of constants. Record components,
enum constants, permitted subtypes and whether an interface method has a default body count too. A
module required only with `static` does not count, since callers do not need it. A hidden type counts
with its members when a public type extends it, and with its declaration alone when a public
declaration only names it. A public type inside a hidden one counts with its members as soon as a
public declaration names it, since callers can use them. Method bodies and comments do not count,
and neither do packages exported only to named modules.

`publishedApiCheck`, which is part of `check`, compares the record with the compiled classes. While
the module has the recorded version, any difference fails the build and is listed. Raise the version
in `build.gradle.kts` to go on.

To publish a version, record it first and merge the record. Then start the Publish API workflow by
hand on `main`. It publishes only a version whose record matches the classes.

```sh
./gradlew :extension-api:recordPublishedApi
```

The task does not rewrite a version that is already recorded. If the API has to change between the
record and its publication, raise the version again.

## Releases

A release holds `ae` for macOS and Linux, on arm64 and x64, the sync mod for Minecraft 1.20.1,
the script that installs `ae`, and their checksums. Each package of `ae` has its own Java
runtime and the vanilla block pack. `releaseVersion` in `engine/gradle.properties` is the
version of all of them.

To package `ae` for the system you are on, run this from `engine/`. The archive is written to
`engine/cli/build/release`. `packageCheck` also installs it in a temporary folder and plans a
world with it, and is part of `check`.

```sh
./gradlew :cli:packageAe
./gradlew :cli:packageCheck
```

To release, set `releaseVersion` and write the same number wherever a page in `docs` has that name in
braces as a placeholder. Remove any instruction on the page about filling it in. Then start the
Release workflow by hand on `main`. It stops if a placeholder is left. It packages every system and
drafts a release tagged `ae-<version>`, which a maintainer reads and publishes.

Before the draft it starts a new Minecraft server with the sync mod, on the oldest Fabric Loader the
mod names, and plans, applies and rolls back on it. The same check runs by hand with Java 17 or 21
as `java`, since that loader does not start on the Java 25 that the build needs. It downloads the
server and accepts the Minecraft EULA for it. Give it one package and one mod.

```sh
./gradlew :cli:packageAe :sync-mod-1.20.1:remapJar
sh sync-mod-1.20.1/src/package/check.sh cli/build/release/ae-*.tar.gz \
  sync-mod-1.20.1/build/libs/assembly-sync-mc1.20.1-*.jar
```

When the release is public, name its version in `releases.json` on the website. This comes last,
because `ae update` offers a version as soon as the file names it. Then look at the public file, which
must name the released version for `ae`. An old answer can last five minutes. Install the released
version with its install script and let it read the file too. It must say that it is the newest
version, but it also says so while the file names an older one, so this does not replace the look at
the file. The rules for the file are in [New versions of `ae`](../contracts/new-versions.md).

```sh
curl -fsS https://assemblyengine.org/releases.json
ae update
```
