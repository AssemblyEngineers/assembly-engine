package org.assemblyengine.build;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.Map;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Compiles one violating source file per compile-time gate through the real convention plugin and
/// checks that each file is refused by the gate named for it, and that compliant code and version
/// module code are not.
class JavacGatesTest {
  private static final String PACKAGE = "org.assemblyengine.types";
  private static final String MAIN_SOURCES = "types/src/main/java/";

  /// File name to the check that must refuse it.
  private static final Map<String, String> VIOLATIONS =
      Map.ofEntries(
          Map.entry("ClockUse", "ForbiddenApi"),
          Map.entry("RandomUse", "ForbiddenApi"),
          Map.entry("HashOrderUse", "ForbiddenApi"),
          Map.entry("LocaleUse", "ForbiddenApi"),
          Map.entry("CharsetUse", "ForbiddenApi"),
          Map.entry("StringOrderUse", "ForbiddenApi"),
          Map.entry("BroadCatchUse", "BroadCatch"),
          Map.entry("SwallowedUse", "SwallowedException"),
          Map.entry("OrElseUse", "OrElseOnExceptionPath"),
          Map.entry("PatternMatchingInstanceofUse", "PatternMatchingInstanceof"),
          Map.entry("ReturnSwitchUse", "StatementSwitchToExpressionSwitch"),
          Map.entry("DefaultSwitchUse", "DefaultOnClosedSwitch"),
          Map.entry("OptionalPositionUse", "OptionalPosition"),
          Map.entry("BooleanParameterDeclarationUse", "BooleanParameterDeclaration"),
          Map.entry("RecordCollectionCopyUse", "RecordCollectionCopy"),
          Map.entry("BlockDocUse", "BlockDocComment"),
          Map.entry("MissingTypeDocUse", "MissingTypeDoc"),
          Map.entry("MissingMethodDocUse", "MissingMethodDoc"),
          Map.entry("NullUse", "NullAway"));

  @TempDir Path temp;

  @Test
  void everyCompileTimeGateRefusesItsFixture() {
    var build = new NestedBuild(temp);
    build.module("types", "");
    build.module("sync-mod-9.9.9", "assembly { versionModule = true }");
    writeFixtures(build);

    BuildResult result =
        build.fails(":types:compileJava", ":sync-mod-9.9.9:compileJava", "--continue");

    for (var violation : VIOLATIONS.entrySet()) {
      String expected = violation.getKey() + ".java";
      boolean refused =
          result
              .getOutput()
              .lines()
              .anyMatch(
                  l -> l.contains(expected) && l.contains("error: [" + violation.getValue() + "]"));
      assertTrue(
          refused,
          expected + " should be refused by " + violation.getValue() + "\n" + result.getOutput());
    }

    assertFalse(
        result.getOutput().lines().anyMatch(line -> line.contains("/Compliant.java:")),
        "compliant code must pass");
    assertFalse(
        result.getOutput().contains("PatternMatchingInstanceofCompliant.java"),
        "binding patterns and type-only predicates must pass");
    assertFalse(
        result.getOutput().contains("FallThroughSwitchCompliant.java"),
        "switches with fall-through semantics must not be flagged\n" + result.getOutput());
    assertTrue(
        result.task(":sync-mod-9.9.9:compileJava").getOutcome() == TaskOutcome.SUCCESS,
        "the determinism list does not apply to a version module");
  }

  @Test
  void testSourceCompileRefusesInstanceofCast() {
    var build = new NestedBuild(temp.resolve("test-source"));
    build.module("types", "");
    build.writeInEngine(
        "types/src/main/java/module-info.java",
        "/// Fixture.\nmodule org.assemblyengine.types { exports " + PACKAGE + "; }\n");
    build.writeInEngine(
        "types/src/main/java/org/assemblyengine/types/Fixture.java",
        "package "
            + PACKAGE
            + ";\n\n/// Fixture.\npublic final class Fixture {\n  private Fixture() {}\n}\n");
    build.writeInEngine(
        "types/src/test/java/org/assemblyengine/types/PatternMatchingInstanceofTestUse.java",
        "package " + PACKAGE + ";\n\n" + patternViolation("PatternMatchingInstanceofTestUse"));

    BuildResult result = build.fails(":types:compileTestJava");

    assertPatternViolation(result, "PatternMatchingInstanceofTestUse.java");
    assertTrue(
        result.task(":types:compileTestJava").getOutcome() == TaskOutcome.FAILED,
        "the test source compile must enforce instanceof patterns");
  }

  @Test
  void versionModuleCompileRefusesInstanceofCast() {
    var build = new NestedBuild(temp.resolve("version-module"));
    build.module("sync-mod-9.9.9", "assembly { versionModule = true }");
    build.writeInEngine(
        "sync-mod-9.9.9/src/main/java/org/assemblyengine/sync/PatternMatchingInstanceofVersionUse.java",
        "package org.assemblyengine.sync;\n\n"
            + patternViolation("PatternMatchingInstanceofVersionUse"));

    BuildResult result = build.fails(":sync-mod-9.9.9:compileJava");

    assertPatternViolation(result, "PatternMatchingInstanceofVersionUse.java");
    assertTrue(
        result.task(":sync-mod-9.9.9:compileJava").getOutcome() == TaskOutcome.FAILED,
        "the version module compile must enforce instanceof patterns");
  }

  @Test
  void booleanParametersApplyToVersionMainButNotTestSources() {
    var build = new NestedBuild(temp.resolve("boolean-parameters"));
    build.module("sync-mod-9.9.9", "assembly { versionModule = true }");
    String main = "sync-mod-9.9.9/src/main/java/org/assemblyengine/sync/Fixture.java";
    build.writeInEngine(
        main,
        "package org.assemblyengine.sync;\n/// Fixture.\n"
            + "public final class Fixture {\n  /// Accepts a flag.\n"
            + "  public void run(boolean value) {}\n}\n");

    BuildResult refused = build.fails(":sync-mod-9.9.9:compileJava");
    assertTrue(
        refused.getOutput().contains("error: [BooleanParameterDeclaration]"), refused.getOutput());

    build.writeInEngine(
        main,
        "package org.assemblyengine.sync;\n/// Fixture.\n" + "public final class Fixture {}\n");
    build.writeInEngine(
        "sync-mod-9.9.9/src/test/java/org/assemblyengine/sync/TestFixture.java",
        "package org.assemblyengine.sync;\n/// Fixture.\n"
            + "final class TestFixture { void run(boolean value) {} }\n");

    BuildResult accepted = build.succeeds(":sync-mod-9.9.9:compileTestJava");
    assertTrue(
        accepted.task(":sync-mod-9.9.9:compileTestJava").getOutcome() == TaskOutcome.SUCCESS,
        accepted.getOutput());
  }

  @Test
  void recordCopiesApplyToVersionMainButNotTestSources() {
    var build = new NestedBuild(temp.resolve("record-copies"));
    build.module("sync-mod-9.9.9", "assembly { versionModule = true }");
    build.writeInEngine(
        "sync-mod-9.9.9/src/main/java/org/assemblyengine/sync/MutableRecord.java",
        "package org.assemblyengine.sync;\n/// Fixture.\n"
            + "public record MutableRecord(java.util.List<String> values) {}\n");

    BuildResult refused = build.fails(":sync-mod-9.9.9:compileJava");
    assertTrue(refused.getOutput().contains("error: [RecordCollectionCopy]"), refused.getOutput());

    build.writeInEngine(
        "sync-mod-9.9.9/src/main/java/org/assemblyengine/sync/MutableRecord.java",
        "package org.assemblyengine.sync;\n/// Fixture.\n"
            + "public record MutableRecord(java.util.List<String> values) {\n"
            + "  /// Copies the values.\n"
            + "  public MutableRecord { values = java.util.List.copyOf(values); }\n}\n");
    build.writeInEngine(
        "sync-mod-9.9.9/src/test/java/org/assemblyengine/sync/MutableTestRecord.java",
        "package org.assemblyengine.sync;\n/// Fixture.\n"
            + "public record MutableTestRecord(java.util.List<String> values) {}\n");

    BuildResult accepted = build.succeeds(":sync-mod-9.9.9:compileTestJava");
    assertTrue(
        accepted.task(":sync-mod-9.9.9:compileTestJava").getOutcome() == TaskOutcome.SUCCESS,
        accepted.getOutput());
  }

  @Test
  void mainCompilationRecompilesOnlyTheChangedSource() {
    var build = new NestedBuild(temp.resolve("incremental"));
    build.module(
        "sync-mod-9.9.9",
        """
        assembly { versionModule = true }
        tasks.withType<JavaCompile>().configureEach { options.compilerArgs.add("-verbose") }
        """);
    String base = "sync-mod-9.9.9/src/main/java/org/assemblyengine/sync/";
    String record =
        """
        package org.assemblyengine.sync;
        /// Owns values.
        public record Values(java.util.List<String> values) {
          public Values { values = java.util.List.copyOf(values); }
        }
        """;
    String unrelated =
        """
        package org.assemblyengine.sync;
        /// Has no tie to the record.
        public final class Unrelated {
          private Unrelated() {}
        }
        """;
    build.writeInEngine(base + "Values.java", record);
    build.writeInEngine(base + "Unrelated.java", unrelated);

    build.succeeds(":sync-mod-9.9.9:compileJava");

    build.writeInEngine(base + "Values.java", record + "\n");
    BuildResult changed = build.succeeds(":sync-mod-9.9.9:compileJava");
    assertTrue(
        changed.task(":sync-mod-9.9.9:compileJava").getOutcome() == TaskOutcome.SUCCESS,
        changed.getOutput());
    assertTrue(
        changed
            .getOutput()
            .lines()
            .anyMatch(line -> line.contains("parsing started") && line.contains("Values.java")),
        changed.getOutput());
    assertFalse(
        changed
            .getOutput()
            .lines()
            .anyMatch(line -> line.contains("parsing started") && line.contains("Unrelated.java")),
        changed.getOutput());
  }

  private static void writeFixtures(NestedBuild build) {
    build.writeInEngine(
        MAIN_SOURCES + "module-info.java",
        "/// Fixture.\nmodule org.assemblyengine.types { exports " + PACKAGE + "; }\n");
    writeCompliantFixtures(build);
    writeDeterminismFixtures(build);
    writeSourceShapeFixtures(build);
    writeDocumentationFixtures(build);
    build.writeInEngine(
        "sync-mod-9.9.9/src/main/java/org/assemblyengine/sync/VersionClock.java",
        "package org.assemblyengine.sync;\n\n/// Version code reads the clock.\npublic final class VersionClock {\n  /// Now.\n  public static java.time.Instant now() {\n    return java.time.Instant.now();\n  }\n}\n");
  }

  private static void writeCompliantFixtures(NestedBuild build) {
    fixture(
        build,
        "Compliant",
        """
        /// Compliant.
        public final class Compliant {
          private Compliant() {}

          /// Compliant.
          public static String lower(String s) {
            return s.toLowerCase(java.util.Locale.ROOT);
          }
        }
        """);
    fixture(
        build,
        "PatternMatchingInstanceofCompliant",
        """
        /// Uses binding patterns and type-only predicates.
        public final class PatternMatchingInstanceofCompliant {
          private PatternMatchingInstanceofCompliant() {}

          /// Returns the string value when the input is a string.
          public static String binding(Object value) {
            if (value instanceof String text) {
              return text;
            }
            return "";
          }

          /// Reports whether the input is a string.
          public static boolean predicate(Object value) {
            return value instanceof String;
          }
        }
        """);
    fixture(
        build,
        "FallThroughSwitchCompliant",
        """
        /// Keeps the value accumulated through fall-through.
        public final class FallThroughSwitchCompliant {
          private FallThroughSwitchCompliant() {}

          /// A mode for the switch.
          public enum Mode { A, B }

          /// Accumulates a value through fall-through.
          @SuppressWarnings("fallthrough")
          public static int run(Mode mode) {
            int value = 0;
            switch (mode) {
              case A:
                value = 1;
              case B:
                value += 1;
              }
            return value;
          }
        }
        """);
  }

  private static void writeDeterminismFixtures(NestedBuild build) {
    fixture(
        build,
        "ClockUse",
        "  /// Reads the clock.\n  public static java.time.Instant now() {\n    return java.time.Instant.now();\n  }\n");
    fixture(
        build,
        "RandomUse",
        "  /// Unseeded.\n  public static java.util.Random random() {\n    return new java.util.Random();\n  }\n");
    fixture(
        build,
        "HashOrderUse",
        "  /// Hash order.\n  public static java.util.Map<String, String> map() {\n    return new java.util.HashMap<>();\n  }\n");
    fixture(
        build,
        "LocaleUse",
        "  /// Locale.\n  public static String lower(String s) {\n    return s.toLowerCase();\n  }\n");
    fixture(
        build,
        "CharsetUse",
        "  /// Charset.\n  public static byte[] bytes(String s) {\n    return s.getBytes();\n  }\n");
    fixture(
        build,
        "StringOrderUse",
        "  /// Order.\n  public static int order(String a, String b) {\n    return a.compareTo(b);\n  }\n");
  }

  private static void writeSourceShapeFixtures(NestedBuild build) {
    fixture(
        build,
        "BroadCatchUse",
        "  /// Broad.\n  public static void run(Runnable r) {\n    try {\n      r.run();\n    } catch (Exception e) {\n      throw new IllegalStateException(e);\n    }\n  }\n");
    fixture(
        build,
        "SwallowedUse",
        "  /// Swallowed.\n  public static void run(java.nio.file.Path p) {\n    try {\n      java.nio.file.Files.size(p);\n    } catch (java.io.IOException e) {\n    }\n  }\n");
    fixture(
        build,
        "OrElseUse",
        "  /// Default.\n  public static String run(java.util.Optional<String> o, java.nio.file.Path p) {\n    try {\n      java.nio.file.Files.size(p);\n    } catch (java.io.IOException e) {\n      return o.orElse(\"x\");\n    }\n    return \"\";\n  }\n");
    fixture(
        build, "PatternMatchingInstanceofUse", patternViolation("PatternMatchingInstanceofUse"));
    fixture(
        build,
        "ReturnSwitchUse",
        """
        /// Converts a return from each enum case into a switch expression.
        public final class ReturnSwitchUse {
          private ReturnSwitchUse() {}

          public enum Mode { A, B }

          /// Returns the value for the selected mode.
          public static int run(Mode mode) {
            switch (mode) {
              case A:
                return 1;
              case B:
                return 2;
            }
            throw new AssertionError(mode);
          }
        }
        """);
    fixture(
        build,
        "DefaultSwitchUse",
        "  /// Mode.\n  public enum Mode { A, B }\n\n  /// Default.\n  public static int run(Mode m) {\n    return switch (m) {\n      case A -> 1;\n      default -> 2;\n    };\n  }\n");
    fixture(
        build,
        "NullUse",
        "  /// Null.\n  public static String nothing() {\n    return null;\n  }\n");
    fixture(
        build,
        "OptionalPositionUse",
        "  /// Refuses an Optional parameter.\n  public static void run(java.util.Optional<String> value) {}\n");
    fixture(
        build,
        "BooleanParameterDeclarationUse",
        "  /// Refuses a boolean parameter.\n  public static void run(boolean value) {}\n");
    fixture(
        build,
        "RecordCollectionCopyUse",
        """
        /// A record that borrows mutable storage.
        public record RecordCollectionCopyUse(java.util.List<String> values) {}
        """);
  }

  private static void writeDocumentationFixtures(NestedBuild build) {
    build.writeInEngine(
        "types/src/main/java/org/assemblyengine/types/BlockDocUse.java",
        "package "
            + PACKAGE
            + ";\n\n/** A block comment. */\npublic final class BlockDocUse {\n  private BlockDocUse() {}\n}\n");
    build.writeInEngine(
        "types/src/main/java/org/assemblyengine/types/MissingTypeDocUse.java",
        "package "
            + PACKAGE
            + ";\n\npublic final class MissingTypeDocUse {\n  private MissingTypeDocUse() {}\n}\n");
    fixture(build, "MissingMethodDocUse", "  public static void undocumented() {}\n");
  }

  private static void assertPatternViolation(BuildResult result, String fileName) {
    assertTrue(
        result
            .getOutput()
            .lines()
            .anyMatch(line ->
                line.contains(fileName) && line.contains("error: [PatternMatchingInstanceof]")),
        fileName + " should be refused by PatternMatchingInstanceof\n" + result.getOutput());
  }

  private static String patternViolation(String name) {
    return "/// Casts after testing the type.\n"
        + "public final class "
        + name
        + " {\n"
        + "  private "
        + name
        + "() {}\n\n"
        + "  /// Casts after testing.\n"
        + "  public static String cast(Object value) {\n"
        + "    if (value instanceof String) {\n"
        + "      return (String) value;\n"
        + "    }\n"
        + "    return \"\";\n"
        + "  }\n"
        + "}\n";
  }

  private static void fixture(NestedBuild build, String name, String body) {
    String source = body;
    if (!body.startsWith("///")) {
      source =
          "/// Fixture "
              + name
              + ".\npublic final class "
              + name
              + " {\n  private "
              + name
              + "() {}\n\n"
              + body
              + "}\n";
    }
    build.writeInEngine(
        MAIN_SOURCES + PACKAGE.replace('.', '/') + "/" + name + ".java",
        "package " + PACKAGE + ";\n\n" + source);
  }
}
