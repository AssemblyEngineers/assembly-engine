# Java language server setup

Open the repository root in Zed to keep the workspace settings and Gradle build in one workspace.

`jdtls.gradle` bridges this build's classpath-based tests to Eclipse's one-module-per-project
model. Production Eclipse projects contain only main sources and retain their module paths.
Each test, conformance, and test-fixture source set gets a separate nonmodular IDE project.
Source files stay in their original directories, linked from generated projects under
`gradle-projects/`. The import preserves fixture dependencies and javac exports.

Zed loads this script through `java.import.gradle.arguments` in the machine-local
`settings.json`. The init script is only for IDE imports. Do not supply it to normal builds
or repository gates: its synthetic projects are not production Gradle modules. Normal
Gradle invocations and CI do not load it and remain unchanged.

VS Code loads the same bridge through an editor-only Gradle user home's init script,
which supplies `assemblyIdeEngineDirectory` before applying it. See the
[VS Code setup](../.vscode/README.md) for the automatic workspace configuration.

The bridge uses the pinned Gradle 9.8.1 wrapper's internal project-state locking API to resolve
each source set under its owner's lock. Revalidate imports after changing Gradle. Source-set
discovery uses existing `src/test`, `src/conformance`, and `src/testFixtures` directories;
generated-only source sets would need additional handling.

After changing the project topology, choose a fresh absolute `lsp.jdtls.settings.data_directory`
and reopen the Zed workspace. Restarting JDTLS alone can retain the previous import model.
The generated `gradle-projects/` directory is disposable and is recreated during import.

Validation used a separate instance of the installed JDTLS 1.63.0 with this script. It checked
actual diagnostics for classpath test helpers, engine tests, CLI conformance tests, sync-core
HTTP tests, and shared test fixtures, in addition to the imported Eclipse metadata.
