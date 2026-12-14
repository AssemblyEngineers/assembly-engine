package org.assemblyengine.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Checks that the `conformance` and `test` tasks rerun when only a contract, a shared fixture or a
/// checked-in block pack changes, because a contract-only change must reach every module that
/// implements the contract and a test that reads any of them by path would otherwise stay up to
/// date over an edit that breaks it.
class ConformanceInputsTest {
  private static final String CONTRACT_TEST =
      """
      package org.assemblyengine.fixtured;

      import static org.junit.jupiter.api.Assertions.assertEquals;

      import java.nio.file.Files;
      import java.nio.file.Path;
      import org.junit.jupiter.api.Test;

      /// Reads a contract and a shared fixture by path, as CodeCatalogTest and a conformance test do.
      class %sTest {
        @Test
        void theFilesSayOk() throws Exception {
          assertEquals("ok", Files.readString(Path.of("..", "..", "contracts", "findings.json")));
          assertEquals("ok", Files.readString(Path.of(System.getProperty("assembly.fixtureRoot"), "case.txt")));
        }
      }
      """;

  private static final String TEST =
      """
      package org.assemblyengine.fixtured;

      import static org.junit.jupiter.api.Assertions.assertEquals;

      import java.nio.file.Files;
      import java.nio.file.Path;
      import org.junit.jupiter.api.Test;

      /// Reads the shared fixture by path, as a conformance test does.
      class FixtureTest {
        @Test
        void theFixtureSaysOk() throws Exception {
          assertEquals("ok", Files.readString(Path.of(System.getProperty("assembly.fixtureRoot"), "case.txt")));
        }
      }
      """;

  private static final String PACK_TEST =
      """
      package org.assemblyengine.fixtured;

      import static org.junit.jupiter.api.Assertions.assertEquals;

      import java.nio.file.Files;
      import java.nio.file.Path;
      import org.junit.jupiter.api.Test;

      /// Reads a checked-in pack by path, as the load test of the vanilla pack does.
      class PackTest {
        @Test
        void thePackSaysOk() throws Exception {
          assertEquals("ok", Files.readString(Path.of("..", "packs", "pack", "pack.txt")));
        }
      }
      """;

  @TempDir Path temp;

  @Test
  void aPackOnlyChangeRerunsTheTask() {
    var build = new NestedBuild(temp);
    build.module("fixtured", "");
    build.writeInEngine(
        "fixtured/src/test/java/org/assemblyengine/fixtured/PackTest.java", PACK_TEST);
    build.writeInEngine("packs/pack/pack.txt", "ok");

    assertEquals(
        TaskOutcome.SUCCESS, build.succeeds(":fixtured:test").task(":fixtured:test").getOutcome());
    assertEquals(
        TaskOutcome.UP_TO_DATE,
        build.succeeds(":fixtured:test").task(":fixtured:test").getOutcome());

    build.writeInEngine("packs/pack/pack.txt", "wrong");
    var failure = build.fails(":fixtured:test");

    assertEquals(TaskOutcome.FAILED, failure.task(":fixtured:test").getOutcome());
    assertTrue(failure.getOutput().contains("PackTest"), failure.getOutput());
  }

  @Test
  void aFixtureOnlyChangeRerunsTheTask() {
    var build = new NestedBuild(temp);
    build.module("fixtured", "");
    build.writeInEngine(
        "fixtured/src/conformance/java/org/assemblyengine/fixtured/FixtureTest.java", TEST);
    build.writeInEngine("conformance/fixtures/case.txt", "ok");

    assertEquals(
        TaskOutcome.SUCCESS,
        build.succeeds(":fixtured:conformance").task(":fixtured:conformance").getOutcome());
    assertEquals(
        TaskOutcome.UP_TO_DATE,
        build.succeeds(":fixtured:conformance").task(":fixtured:conformance").getOutcome());

    build.writeInEngine("conformance/fixtures/case.txt", "wrong");
    var failure = build.fails(":fixtured:conformance");

    assertEquals(TaskOutcome.FAILED, failure.task(":fixtured:conformance").getOutcome());
    assertTrue(failure.getOutput().contains("FixtureTest"), failure.getOutput());
  }

  @Test
  void aContractOnlyOrFixtureOnlyChangeRerunsTheUnitAndConformanceTasks() {
    var build = new NestedBuild(temp);
    Path contract = temp.resolve("contracts/findings.json");
    build.module("fixtured", "");
    build.writeInEngine(
        "fixtured/src/test/java/org/assemblyengine/fixtured/UnitTest.java",
        CONTRACT_TEST.formatted("Unit"));
    build.writeInEngine(
        "fixtured/src/conformance/java/org/assemblyengine/fixtured/SuiteTest.java",
        CONTRACT_TEST.formatted("Suite"));
    build.write(contract, "ok");
    build.writeInEngine("conformance/fixtures/case.txt", "ok");
    String[] tasks = {":fixtured:test", ":fixtured:conformance"};

    var first = build.succeeds(tasks);
    var again = build.succeeds(tasks);
    for (String task : tasks) {
      assertEquals(TaskOutcome.SUCCESS, first.task(task).getOutcome(), task + " on the first run");
      assertEquals(
          TaskOutcome.UP_TO_DATE, again.task(task).getOutcome(), task + " with nothing changed");
    }

    build.write(contract, "wrong");
    var contractFailure = build.fails("--continue", ":fixtured:test", ":fixtured:conformance");
    for (String task : tasks) {
      assertEquals(
          TaskOutcome.FAILED,
          contractFailure.task(task).getOutcome(),
          task + " after the contract changed");
    }

    // Settle the tree first: after a failed build and a revert both tasks would rerun on those
    // grounds alone, which would hide a task that does not declare the fixture tree.
    build.write(contract, "ok");
    var settled = build.succeeds(tasks);
    for (String task : tasks) {
      assertEquals(
          TaskOutcome.SUCCESS,
          settled.task(task).getOutcome(),
          task + " after the contract went back");
    }

    build.writeInEngine("conformance/fixtures/case.txt", "wrong");
    var fixtureFailure = build.fails("--continue", ":fixtured:test", ":fixtured:conformance");
    for (String task : tasks) {
      assertEquals(
          TaskOutcome.FAILED,
          fixtureFailure.task(task).getOutcome(),
          task + " after the fixture changed");
    }
  }
}
