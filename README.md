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

The [Earthworks extension](https://github.com/AssemblyEngineers/assembly-earthworks) shows
how to depend on `org.assemblyengine:extension-api:0.5.22` and
`org.assemblyengine:authoring-api:0.2.3` from GitHub Packages. Keep both dependencies
on the compile classpath. The Engine supplies their classes at runtime.

For local integration, run `./gradlew publishAllPublicationsToStagingRepository` from
`engine/`. This writes the modules, POMs, source and Javadoc jars to
`engine/build/api-repository`. [Assembly Studio](https://github.com/AssemblyEngineers/assembly-studio)
publishes the separate desktop API and test kit.
