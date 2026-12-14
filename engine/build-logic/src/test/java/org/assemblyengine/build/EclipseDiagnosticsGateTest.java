package org.assemblyengine.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Runs the Eclipse compiler gate through the real convention plugin, under a copy of the
/// repository's committed editor preferences, and checks that it refuses what the editor reports
/// and only that.
class EclipseDiagnosticsGateTest {
  private static final Path PREFERENCES =
      Path.of(System.getProperty("assembly.engineDir")).getParent().resolve(".vscode/java.prefs");

  private static final String MAIN = "sample/src/main/java/sample/Sample.java";
  private static final String TEST = "sample/src/test/java/sample/SampleTest.java";
  private static final String CONFORMANCE =
      "sample/src/conformance/java/sample/SampleConformanceTest.java";
  private static final String UNUSED_IMPORT = "The import java.util.List is never used";

  @TempDir Path temp;

  @Test
  void acceptsCleanSourceAndIgnoresWhatThePreferencesIgnore() {
    var build = build();
    // The editor's server ignores an unused lambda parameter, and the preferences say so for the
    // compiler run as well.
    build.writeInEngine(
        MAIN, clean("Sample", "java.util.function.Function<String, String> f = x -> \"a\";"));

    BuildResult result = build.succeeds(":sample:ecjCheck");

    assertEquals(TaskOutcome.SUCCESS, result.task(":sample:ecjJava").getOutcome());
    assertEquals(TaskOutcome.NO_SOURCE, result.task(":sample:ecjTestJava").getOutcome());
  }

  @Test
  void refusesWhatJavacAcceptsAndTheEditorReports() {
    var build = build();
    build.writeInEngine(MAIN, unusedImport("Sample"));

    BuildResult result = build.fails(":sample:ecjJava");

    assertEquals(TaskOutcome.SUCCESS, result.task(":sample:compileJava").getOutcome());
    assertEquals(TaskOutcome.FAILED, result.task(":sample:ecjJava").getOutcome());
    assertTrue(result.getOutput().contains(UNUSED_IMPORT), result.getOutput());
  }

  @Test
  void checksEverySourceSetAndRunsAgainAfterAFailure() {
    var build = build();
    build.writeInEngine(MAIN, clean("Sample", ""));
    build.writeInEngine(TEST, unusedImport("SampleTest"));
    build.writeInEngine(CONFORMANCE, clean("SampleConformanceTest", ""));

    BuildResult tests = build.fails(":sample:ecjCheck", "--continue");
    assertEquals(TaskOutcome.SUCCESS, tests.task(":sample:ecjJava").getOutcome());
    assertEquals(TaskOutcome.FAILED, tests.task(":sample:ecjTestJava").getOutcome());
    assertEquals(TaskOutcome.SUCCESS, tests.task(":sample:ecjConformanceJava").getOutcome());

    build.writeInEngine(TEST, clean("SampleTest", ""));
    build.writeInEngine(CONFORMANCE, unusedImport("SampleConformanceTest"));
    BuildResult conformance = build.fails(":sample:ecjCheck", "--continue");
    assertEquals(TaskOutcome.UP_TO_DATE, conformance.task(":sample:ecjJava").getOutcome());
    assertEquals(TaskOutcome.SUCCESS, conformance.task(":sample:ecjTestJava").getOutcome());
    assertEquals(TaskOutcome.FAILED, conformance.task(":sample:ecjConformanceJava").getOutcome());

    BuildResult again = build.fails(":sample:ecjConformanceJava");
    assertEquals(TaskOutcome.FAILED, again.task(":sample:ecjConformanceJava").getOutcome());
  }

  @Test
  void followsTheNullAnnotationsOnTheClasspath() {
    var build = build();
    build.writeInEngine(
        MAIN,
        """
        package sample;

        import org.jspecify.annotations.NonNull;

        /// A sample.
        final class Sample {
          int length(@NonNull String value) {
            return value.length();
          }

          /// Passes a null where the contract forbids one.
          int nothing() {
            return length(null);
          }
        }
        """);

    BuildResult result = build.fails(":sample:ecjJava");

    assertEquals(TaskOutcome.SUCCESS, result.task(":sample:compileJava").getOutcome());
    assertTrue(result.getOutput().contains("Null type mismatch"), result.getOutput());
  }

  @Test
  void aPotentialNullDereferenceFailsInASourceSetThatTheNullCheckerSkips() {
    var build = build();
    build.writeInEngine(MAIN, clean("Sample", ""));
    build.writeInEngine(TEST, potentialNull());

    BuildResult result = build.fails(":sample:ecjTestJava");

    assertEquals(TaskOutcome.SUCCESS, result.task(":sample:compileTestJava").getOutcome());
    assertTrue(result.getOutput().contains("Potential null pointer access"), result.getOutput());
  }

  @Test
  void aTestOnlyLibraryDoesNotChangeTheNullAnnotationsOfTheProject() throws IOException {
    var build = new NestedBuild(temp);
    build.module("sample", "dependencies { testImplementation(\"org.sample:flags:1.0\") }");
    copyPreferences(build);
    build.publishEmptyLibrary("org.sample", "flags");
    libraryJar(
        temp.resolve("local-repo/org/sample/flags/1.0/flags-1.0.jar"),
        "javax/annotation/Nonnull.class",
        "javax/annotation/Nullable.class",
        "javax/annotation/ParametersAreNonnullByDefault.class");
    build.writeInEngine(MAIN, clean("Sample", ""));
    build.writeInEngine(
        TEST,
        """
        package sample;

        import org.jspecify.annotations.NonNull;

        /// A sample.
        final class SampleTest {
          int length(@NonNull String value) {
            return value.length();
          }

          /// Passes a null where the contract forbids one.
          int nothing() {
            return length(null);
          }
        }
        """);

    // The editor chooses the annotations from the main classpath, where only JSpecify is, so the
    // test sources' own `javax` classes, which come first in its list, are not its choice.
    BuildResult result = build.fails(":sample:ecjTestJava");

    assertTrue(result.getOutput().contains("Null type mismatch"), result.getOutput());
  }

  @Test
  void aRedundantSuperinterfaceFails() {
    var build = build();
    build.writeInEngine(
        MAIN,
        """
        package sample;

        /// A sample.
        final class Sample {
          /// A base.
          interface Base {}

          /// A derived type.
          interface Derived extends Base {}

          /// An implementation that names both.
          static final class Impl implements Base, Derived {}
        }
        """);

    BuildResult result = build.fails(":sample:ecjJava");

    assertTrue(result.getOutput().contains("Redundant superinterface"), result.getOutput());
  }

  @Test
  void compilesAModuleAgainstItsModulePath() {
    var build = build();
    // The module reads a library only when the compiler is given a module path.
    build.writeInEngine(
        "sample/src/main/java/module-info.java",
        "/// A sample.\nmodule org.assemblyengine.sample {\n  requires org.jspecify;\n\n  exports org.assemblyengine.sample;\n}\n");
    build.writeInEngine(
        "sample/src/main/java/org/assemblyengine/sample/Sample.java",
        "package org.assemblyengine.sample;\n\n/// A sample.\npublic final class Sample {\n  private Sample() {}\n}\n");

    BuildResult result = build.succeeds(":sample:ecjJava");

    assertEquals(TaskOutcome.SUCCESS, result.task(":sample:ecjJava").getOutcome());
  }

  @Test
  void aPreferencesEditRunsTheGateAgain() throws IOException {
    var build = build();
    build.writeInEngine(MAIN, unusedImport("Sample"));
    Path preferences = build.repository().resolve(".vscode/java.prefs");
    String committed = Files.readString(preferences);

    Files.writeString(
        preferences, committed + "\norg.eclipse.jdt.core.compiler.problem.unusedImport=ignore\n");
    BuildResult ignored = build.succeeds(":sample:ecjJava");
    assertEquals(TaskOutcome.SUCCESS, ignored.task(":sample:ecjJava").getOutcome());
    assertEquals(
        TaskOutcome.UP_TO_DATE,
        build.succeeds(":sample:ecjJava").task(":sample:ecjJava").getOutcome());

    Files.writeString(preferences, committed);
    BuildResult reported = build.fails(":sample:ecjJava");

    assertEquals(TaskOutcome.FAILED, reported.task(":sample:ecjJava").getOutcome());
    assertTrue(reported.getOutput().contains(UNUSED_IMPORT), reported.getOutput());
  }

  @Test
  void checkReachesEveryEclipseTask() {
    var build = build();
    // The root check lists the language fixtures task, which reads the cli and engine modules.
    build.module("cli", "");
    build.module("engine", "");
    build.writeInEngine(MAIN, clean("Sample", ""));
    build.writeInEngine(TEST, clean("SampleTest", ""));
    build.writeInEngine(CONFORMANCE, clean("SampleConformanceTest", ""));

    String output = build.succeeds("check", "--dry-run").getOutput();

    for (String task :
        List.of(
            ":sample:ecjJava",
            ":sample:ecjTestJava",
            ":sample:ecjConformanceJava",
            ":ecjGateChecks")) {
      assertTrue(
          output.lines().anyMatch(line -> line.startsWith(task + " ")), task + " in " + output);
    }
  }

  @Test
  void theGateChecksSourcesCompileWithTheJavacExportsTheyNeed() {
    var build = build();
    build.writeInEngine(
        "gate-checks/src/main/java/gate/Gate.java",
        "package gate;\n\nimport com.sun.tools.javac.tree.JCTree;\n\n/// A sample.\nfinal class Gate {\n  JCTree tree;\n}\n");

    assertEquals(
        TaskOutcome.SUCCESS, build.succeeds(":ecjGateChecks").task(":ecjGateChecks").getOutcome());

    build.writeInEngine(
        "gate-checks/src/main/java/gate/Gate.java",
        "package gate;\n\nimport java.util.List;\n\n/// A sample.\nfinal class Gate {}\n");
    BuildResult result = build.fails(":ecjGateChecks");

    assertTrue(result.getOutput().contains(UNUSED_IMPORT), result.getOutput());
  }

  private NestedBuild build() {
    var build = new NestedBuild(temp);
    build.module("sample", "");
    copyPreferences(build);
    return build;
  }

  private static void copyPreferences(NestedBuild build) {
    try {
      Path preferences = build.repository().resolve(".vscode/java.prefs");
      Files.createDirectories(preferences.getParent());
      Files.copy(PREFERENCES, preferences);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  // A library jar whose classes are empty, which a compiler only notices if it reads them.
  private static void libraryJar(Path jar, String... entries) throws IOException {
    try (var archive = new ZipOutputStream(Files.newOutputStream(jar))) {
      for (String entry : entries) {
        archive.putNextEntry(new ZipEntry(entry));
        archive.closeEntry();
      }
    }
  }

  private static String clean(String name, String member) {
    return "package sample;\n\n/// A sample.\nfinal class " + name + " {\n  " + member + "\n}\n";
  }

  private static String potentialNull() {
    return """
    package sample;

    /// A sample.
    final class SampleTest {
      int length(boolean empty) {
        String value = empty ? null : "a";
        return value.length();
      }
    }
    """;
  }

  private static String unusedImport(String name) {
    return "package sample;\n\nimport java.util.List;\n\n/// A sample.\nfinal class "
        + name
        + " {}\n";
  }
}
