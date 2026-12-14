# VS Code setup

Open the repository root in VS Code to load the workspace settings and discover `engine/`.
Install the workspace's recommended extensions with **Extensions: Show
Recommended Extensions**. The Java extension pack provides navigation, debugging and the
test explorer; YAML and TOML support covers contracts and the Gradle version catalog.

Install JDK 25 and JDK 17. Gradle runs and compiles with 25; Java 17 targets also run tests
on 17. Keep local JDK paths in VS Code User Settings, not this directory. Use **Java:
Configure Java Runtime** to inspect the detected runtimes. The Gradle wrapper and build
toolchains determine each module's language level.

## Java import

VS Code uses the same JDTLS import model as Zed. The repository's
[`jdtls.gradle`](../.zed/jdtls.gradle) bridge separates modular production sources from
classpath-based test, conformance and test-fixture sources. Its constraints and validation
are described in the [import notes](../.zed/README.md).

Workspace settings select `.vscode/gradle-user-home` for Java's Gradle imports. Gradle
automatically loads its `init.d/assembly.init.gradle`, which applies the bridge using a
relative path. No User Settings or absolute paths are needed, including in remote
workspaces. The Java extension supplies `${workspaceFolder}` to JDTLS, which expands it
when resolving the Gradle user home.

The Gradle Build Server is disabled so JDTLS uses Buildship, whose Eclipse model the bridge
configures. Gradle task auto-detection is also disabled: that extension does not expand
`${workspaceFolder}` in the Java import home setting. Use the provided Assembly tasks.

Buildship's annotation processor model import is disabled because its init script resolves
configurations without the project locks required by Gradle 9. This affects only editor
annotation processing. Gradle compilation still runs the configured processors and gates.

This home has a separate dependency, toolchain and daemon cache, so the first import can
download dependencies again. Generated contents are ignored by Git; the init script is
tracked. Ordinary Gradle tasks and CI use their usual user home and do not load the bridge.
Do not set `GRADLE_USER_HOME` globally to this editor-only directory.

Use **Java: Clean Java Language Server Workspace** after adopting this setup or changing
the project topology. Remove any old `java.import.gradle.arguments` User Setting for this
bridge so it does not load twice. Accept the wrapper trust prompt after checking that it
refers to the repository's wrapper. Import discovers the nested `engine/` build and its
included builds.

## Formatting and checks

Java uses two-space indentation. Spotless owns formatting and import cleanup, so Java's
Eclipse formatter and automatic save actions are disabled. **Tasks: Run Build Task** opens
**AE: Gradle task**, defaulting to `spotlessCheck`. Enter `spotlessApply` to format, a
targeted compile task such as `:cli:classes`, or the name of the gate you need. The input
accepts one task name, not a command line.

**Tasks: Run Test Task** opens **AE: Test class**. Supply the module's `test` or `conformance`
task and the class name or filter. Both tasks run the Gradle wrapper from `engine/` with
the normal Gradle user home and daemon. Run `spotlessApply` followed by `check` for full
repository validation. Editor diagnostics run separately from Error Prone, NullAway and the
repository gates.

Null analysis stays enabled. Workspace compiler preferences in `java.prefs` filter unchecked
nullness conversions, loss of generic nullness annotations, and assumptions about generic
returns from unannotated libraries. Eclipse does not share NullAway's package defaults or
library models, so these categories produce editor noise. This deliberately leaves unproven
conversions to the build checker; it does not make the two checkers equivalent. Definite and
potential null dereferences and violations of explicit non-null contracts remain enabled.
Unused declarations, resource lifetime and module API diagnostics are unchanged.

The build runs the Eclipse compiler over every source set with `java.prefs` through `ecjCheck`.
The file therefore also states the settings the Java language server starts a workspace with, such
as ignoring an unused lambda parameter, because the compiler run does not have them. Change a
setting in this file, never in the gate, when the two disagree.

Generated build outputs are excluded from search and file watching with path-specific
patterns so the Java package named `build` and conformance fixtures remain visible.

## Setup decisions

2026-10-30: Reuse the existing JDTLS bridge because the modular-main/classpath-test split
is shared by both editors. Select an editor-only Gradle user home through the
workspace-overridable setting and load the bridge through `init.d`, avoiding the
machine-scoped import argument. Accept a separate editor cache to keep normal builds
independent. Select Buildship explicitly and disable extension task auto-detection because
the alternative importer bypasses the bridge and does not expand the workspace variable.
Disable the incompatible editor annotation processor model import for Gradle 9.
Keep Spotless as the sole Java formatter and run validation with the repository's Gradle wrapper.
