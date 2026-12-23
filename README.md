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
The override affects planning only. The process also uses memory outside the Java heap.

| Path | Contents |
|---|---|
| `engine/` | The Gradle build: engine, CLI, sync mod and the build gates |
| `contracts/` | Schemas, the language grammar, the sync protocol and the finding catalog |
| `engine/conformance/fixtures/` | Conformance inputs and expected outputs |

See the [contributor instructions](AGENTS.md) for repository rules and verification.
Use the [conformance fixture guide](engine/conformance/fixtures/README.md) to look up a
case or requirement ID, read its expected result, and run its suite locally.

Format and verify the build from `engine/`.

```sh
./gradlew spotlessApply
./gradlew check
```

## Building an extension

Use `org.assemblyengine:extension-api:0.5.24` to register kinds and lower elements,
and `org.assemblyengine:authoring-api:0.2.5` for tools and solvers. Both are
available from GitHub Packages. Keep the API dependencies on the compile classpath.
The Engine supplies their classes at runtime.
Set `api` in `component.json` to the extension API level the component requires. Engine
0.5.24 accepts components declaring 0.5.24 and earlier 0.5 patches.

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
