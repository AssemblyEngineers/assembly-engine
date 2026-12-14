package org.assemblyengine.build;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Checks that `:build-logic:test` reruns when only a contract, the language grammar, a shared
/// fixture, a checked-in block pack or the editor's compiler preferences change, because the gate
/// tests read those files by path and would otherwise stay up to date over an edit that breaks
/// them. The build under test is a copy of the real `build-logic` build script laid out like the
/// repository, so removing a declaration from the real script fails this test.
class BuildLogicInputsTest {
  private static final Path ENGINE = Path.of(System.getProperty("assembly.engineDir"));
  private static final String GRADLE_HOME = System.getProperty("assembly.gradleUserHome");

  private static final String TEST =
      """
      package org.assemblyengine.inputs;

      import org.junit.jupiter.api.Test;

      /// Passes, so that the task's outcome says only whether it ran.
      class InputsTest {
        @Test
        void passes() {}
      }
      """;

  @TempDir Path repository;

  @Test
  void anEditToAnyTreeTheTestsReadRerunsTheTask() throws IOException {
    Path buildLogic = repository.resolve("engine/build-logic");
    copy(ENGINE.resolve("build-logic/build.gradle.kts"), buildLogic.resolve("build.gradle.kts"));
    copy(
        ENGINE.resolve("build-logic/settings.gradle.kts"),
        buildLogic.resolve("settings.gradle.kts"));
    copy(
        ENGINE.resolve("gradle/libs.versions.toml"),
        repository.resolve("engine/gradle/libs.versions.toml"));
    write(buildLogic.resolve("src/test/java/org/assemblyengine/inputs/InputsTest.java"), TEST);
    write(repository.resolve("contracts/language.ebnf"), "file ::= 'x'\n");
    write(repository.resolve("contracts/schemas/plan.schema.json"), "{}\n");
    write(repository.resolve("engine/conformance/fixtures/language/case/case.txt"), "valid\n");
    write(repository.resolve("engine/packs/vanilla/source.txt"), "block minecraft:dirt\n");
    write(
        repository.resolve(".vscode/java.prefs"),
        "org.eclipse.jdt.core.compiler.problem.unusedImport=warning\n");

    assertEquals(TaskOutcome.SUCCESS, test(buildLogic), "the first run");
    assertEquals(TaskOutcome.UP_TO_DATE, test(buildLogic), "a run with nothing changed");

    write(repository.resolve("contracts/language.ebnf"), "file ::= 'y'\n");
    assertEquals(TaskOutcome.SUCCESS, test(buildLogic), "a run after the grammar changed");
    assertEquals(TaskOutcome.UP_TO_DATE, test(buildLogic), "a run after the grammar run");

    write(repository.resolve("contracts/schemas/plan.schema.json"), "{\"minItems\": 1}\n");
    assertEquals(TaskOutcome.SUCCESS, test(buildLogic), "a run after a schema changed");
    assertEquals(TaskOutcome.UP_TO_DATE, test(buildLogic), "a run after the schema run");

    write(repository.resolve("engine/conformance/fixtures/language/case/case.txt"), "invalid\n");
    assertEquals(TaskOutcome.SUCCESS, test(buildLogic), "a run after a fixture changed");
    assertEquals(TaskOutcome.UP_TO_DATE, test(buildLogic), "a run after the fixture run");

    write(repository.resolve("engine/packs/vanilla/source.txt"), "block minecraft:stone\n");
    assertEquals(TaskOutcome.SUCCESS, test(buildLogic), "a run after a pack changed");
    assertEquals(TaskOutcome.UP_TO_DATE, test(buildLogic), "a run after the pack run");

    write(
        repository.resolve(".vscode/java.prefs"),
        "org.eclipse.jdt.core.compiler.problem.unusedImport=ignore\n");
    assertEquals(
        TaskOutcome.SUCCESS, test(buildLogic), "a run after the editor preferences changed");
    assertEquals(TaskOutcome.UP_TO_DATE, test(buildLogic), "a run after the preferences run");
  }

  private static TaskOutcome test(Path buildLogic) {
    return GradleRunner.create()
        .withProjectDir(buildLogic.toFile())
        .withTestKitDir(Path.of(GRADLE_HOME).toFile())
        .withArguments(
            ":test",
            "--stacktrace",
            "-Passembly.fixtureRoot="
                + buildLogic.getParent().resolve("conformance/fixtures").toAbsolutePath())
        .forwardOutput()
        .build()
        .task(":test")
        .getOutcome();
  }

  private static void copy(Path from, Path to) throws IOException {
    write(to, Files.readString(from, StandardCharsets.UTF_8));
  }

  private static void write(Path path, String content) {
    try {
      Files.createDirectories(path.getParent());
      Files.writeString(path, content, StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
