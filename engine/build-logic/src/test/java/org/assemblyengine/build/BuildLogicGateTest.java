package org.assemblyengine.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Runs the Eclipse compiler gate of the `build-logic` build, which cannot apply the convention
/// plugins and so wires the compiler through its own build script. The build under test is a copy
/// of the real script laid out like the repository, with the real gate classes as its only main
/// sources and the repository's editor preferences, so removing a declaration from the real script
/// fails these cases.
class BuildLogicGateTest {
  private static final Path ENGINE = Path.of(System.getProperty("assembly.engineDir"));
  private static final String GRADLE_HOME = System.getProperty("assembly.gradleUserHome");
  private static final String GATE_SOURCES = "src/main/java/org/assemblyengine/build/";
  private static final String TEST_SOURCE = "src/test/java/sample/SampleTest.java";
  private static final String UNUSED_IMPORT = "The import java.util.List is never used";

  @TempDir Path repository;

  @Test
  void checkRunsTheGateOnBothSourceSetsAndAPassingRunWritesItsStamps() throws IOException {
    Path buildLogic = layout();
    write(buildLogic.resolve(TEST_SOURCE), sample(""));

    String dryRun = run(buildLogic, "check", "--dry-run").getOutput();
    BuildResult result = run(buildLogic, ":ecjJava", ":ecjTestJava");

    for (String task : List.of(":ecjJava", ":ecjTestJava")) {
      assertTrue(
          dryRun.lines().anyMatch(line -> line.startsWith(task + " ")), task + " in " + dryRun);
    }
    assertEquals(TaskOutcome.SUCCESS, result.task(":ecjJava").getOutcome());
    assertEquals(TaskOutcome.SUCCESS, result.task(":ecjTestJava").getOutcome());
    assertTrue(Files.exists(buildLogic.resolve("build/gates/ecjTestJava.passed")));
  }

  @Test
  void aProblemFailsTheTaskAndLeavesNoStamp() throws IOException {
    Path buildLogic = layout();
    Path stamp = buildLogic.resolve("build/gates/ecjTestJava.passed");
    write(buildLogic.resolve(TEST_SOURCE), sample(""));
    run(buildLogic, ":ecjTestJava");
    assertTrue(Files.exists(stamp));

    write(
        buildLogic.resolve(TEST_SOURCE),
        "package sample;\n\nimport java.util.List;\n\n/// A sample.\nfinal class SampleTest {}\n");
    BuildResult result = fails(buildLogic, ":ecjTestJava");

    assertEquals(TaskOutcome.FAILED, result.task(":ecjTestJava").getOutcome());
    assertTrue(result.getOutput().contains(UNUSED_IMPORT), result.getOutput());
    assertFalse(Files.exists(stamp));
  }

  @Test
  void aPreferencesEditRunsTheGateAgain() throws IOException {
    Path buildLogic = layout();
    Path preferences = repository.resolve(".vscode/java.prefs");
    String committed = Files.readString(preferences);
    write(
        buildLogic.resolve(TEST_SOURCE),
        "package sample;\n\nimport java.util.List;\n\n/// A sample.\nfinal class SampleTest {}\n");

    write(preferences, committed + "\norg.eclipse.jdt.core.compiler.problem.unusedImport=ignore\n");
    assertEquals(
        TaskOutcome.SUCCESS, run(buildLogic, ":ecjTestJava").task(":ecjTestJava").getOutcome());
    assertEquals(
        TaskOutcome.UP_TO_DATE, run(buildLogic, ":ecjTestJava").task(":ecjTestJava").getOutcome());

    write(preferences, committed);
    BuildResult result = fails(buildLogic, ":ecjTestJava");

    assertEquals(TaskOutcome.FAILED, result.task(":ecjTestJava").getOutcome());
  }

  @Test
  void theNullAnnotationsAreTheOnesTheMainClasspathHolds() throws IOException {
    Path buildLogic = layout();
    // Gradle's API carries the javax annotations, which come first in the editor's list, so the
    // editor analyzes this build for nulls with them and reports a potential null dereference.
    write(
        buildLogic.resolve(TEST_SOURCE),
        sample(
            "int length(boolean empty) {\n    String value = empty ? null : \"a\";\n    return value.length();\n  }"));

    BuildResult result = fails(buildLogic, ":ecjTestJava");

    assertTrue(result.getOutput().contains("Potential null pointer access"), result.getOutput());
  }

  // A copy of the real build script, the gate classes, the catalog and the editor preferences.
  private Path layout() throws IOException {
    Path buildLogic = repository.resolve("engine/build-logic");
    copy(ENGINE.resolve("build-logic/build.gradle.kts"), buildLogic.resolve("build.gradle.kts"));
    copy(
        ENGINE.resolve("build-logic/settings.gradle.kts"),
        buildLogic.resolve("settings.gradle.kts"));
    copy(
        ENGINE.resolve("gradle/libs.versions.toml"),
        repository.resolve("engine/gradle/libs.versions.toml"));
    copy(
        ENGINE.getParent().resolve(".vscode/java.prefs"), repository.resolve(".vscode/java.prefs"));

    for (String gateClass : List.of("EclipseDiagnostics.java", "NullAnnotations.java")) {
      copy(
          ENGINE.resolve("build-logic/" + GATE_SOURCES + gateClass),
          buildLogic.resolve(GATE_SOURCES + gateClass));
    }

    write(repository.resolve("contracts/language.ebnf"), "file ::= 'x'\n");
    return buildLogic;
  }

  private static String sample(String member) {
    return "package sample;\n\n/// A sample.\nfinal class SampleTest {\n  " + member + "\n}\n";
  }

  private BuildResult run(Path buildLogic, String... arguments) {
    return runner(buildLogic, arguments).build();
  }

  private BuildResult fails(Path buildLogic, String... arguments) {
    return runner(buildLogic, arguments).buildAndFail();
  }

  private static GradleRunner runner(Path buildLogic, String... arguments) {
    var all = new ArrayList<>(List.of(arguments));
    all.add("--stacktrace");
    // A case edits files between two builds on one daemon, and the file watcher can learn of an
    // edit after the next build has started.
    all.add("--no-watch-fs");
    return GradleRunner.create()
        .withProjectDir(buildLogic.toFile())
        .withTestKitDir(Path.of(GRADLE_HOME).toFile())
        .withArguments(all)
        .forwardOutput();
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
