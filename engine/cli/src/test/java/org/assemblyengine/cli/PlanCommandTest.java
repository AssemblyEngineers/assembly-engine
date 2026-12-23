package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins how `ae plan` ends when it is not the plain refusal or the plain success that the plan
/// fixtures show: an I/O failure and an engine fault, in text and as events, and the exit status of
/// each.
class PlanCommandTest {
  private static final Path ONE_BOX =
      Path.of(System.getProperty("assembly.fixtureRoot"), "plan-directory", "one-box");
  private static final String PLAN = ".ae/plans/p-fa33de085ac59a25";

  @TempDir Path site;

  /// What a run of `ae` returned and wrote.
  private record Result(int status, String out, String err) {}

  private Result run(String... arguments) {
    var out = new ByteArrayOutputStream();
    var err = new ByteArrayOutputStream();

    int status =
        Ae.run(
            List.of(arguments),
            site,
            new PrintStream(out, true, StandardCharsets.UTF_8),
            new PrintStream(err, true, StandardCharsets.UTF_8));

    return new Result(
        status, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
  }

  private void copyOneBox() throws IOException {
    try (Stream<Path> walk = Files.walk(ONE_BOX)) {
      for (Path file : walk.filter(Files::isRegularFile).toList()) {
        Path relative = ONE_BOX.relativize(file);
        if (!relative.startsWith(Path.of(".ae", "plans"))) {
          Files.createDirectories(site.resolve(relative).getParent());
          Files.copy(file, site.resolve(relative));
        }
      }
    }
  }

  @Test
  void stageOptionPublishesStagesWithoutChangingCellsOrOrder() throws IOException {
    copyOneBox();

    Result unstaged = run("--json", "plan", "--snapshot", "bda5", "--registry", "0fd2");
    Result staged =
        run("--json", "plan", "--snapshot", "bda5", "--registry", "0fd2", "--stage", "100");

    assertEquals(ExitCode.FINISHED.status(), unstaged.status());
    assertEquals(ExitCode.FINISHED.status(), staged.status());
    assertEquals(
        """
        {"command":"plan","event":"started","registry":"0fd2","snapshot":"bda5"}
        {"event":"finished","findings":[],"path":".ae/plans/p-fa33de085ac59a25","plan_id":"p-fa33de085ac59a25"}
        """,
        unstaged.out());
    assertEquals(
        """
        {"command":"plan","event":"started","registry":"0fd2","snapshot":"bda5"}
        {"event":"finished","findings":[],"path":".ae/plans/p-ccf4bbc2528be088","plan_id":"p-ccf4bbc2528be088"}
        """,
        staged.out());
    assertEquals("", unstaged.err());
    assertEquals("", staged.err());

    Path unstagedPlan = site.resolve(PLAN);
    Path stagedPlan = site.resolve(".ae/plans/p-ccf4bbc2528be088");
    assertFalse(Files.exists(unstagedPlan.resolve("stages.json")));
    assertTrue(Files.exists(stagedPlan.resolve("stages.json")));
    assertTrue(Files.readString(stagedPlan.resolve("stages.json")).contains("\"max_cells\":100"));
    assertArrayEquals(
        Files.readAllBytes(unstagedPlan.resolve("order.json")),
        Files.readAllBytes(stagedPlan.resolve("order.json")));
    try (Stream<Path> cells = Files.list(unstagedPlan.resolve("cells"))) {
      for (Path cell : cells.toList()) {
        assertArrayEquals(
            Files.readAllBytes(cell),
            Files.readAllBytes(stagedPlan.resolve("cells").resolve(cell.getFileName())));
      }
    }
  }

  @Test
  void aPlansDirectoryThatIsAFileIsAnIoFailureExitFourAtThePlanPath() throws IOException {
    copyOneBox();
    Files.writeString(site.resolve(".ae/plans"), "a file", StandardCharsets.UTF_8);

    Result result = run("plan", "--snapshot", "bda5", "--registry", "0fd2");

    assertEquals(ExitCode.IO.status(), result.status());
    assertEquals("", result.out());
    assertEquals(
        "io failure " + PLAN + ": publishing the plan failed: FileAlreadyExistsException\n",
        result.err());
  }

  @Test
  void anObstructedNewPlanLeavesTheProtectionsOfOlderPlansIntact() throws IOException {
    copyOneBox();
    assertEquals(
        ExitCode.FINISHED.status(),
        run("plan", "--snapshot", "bda5", "--registry", "0fd2").status());
    Path oldManifest = site.resolve(PLAN + "/manifest.json");
    byte[] oldPlan = Files.readAllBytes(oldManifest);
    Path guard =
        Files.writeString(
            site.resolve("guard.ae"),
            """
            protection guard {
              box = {
                min = [0, 0, 0]
                max = [15, 0, 15]
              }
            }
            """);
    assertEquals(
        ExitCode.FINISHED.status(),
        run("plan", "--snapshot", "bda5", "--registry", "0fd2").status());
    Path protections = site.resolve(".ae/protections.json");
    byte[] protectedBytes = Files.readAllBytes(protections);
    assertTrue(Files.readString(protections).contains("\"max\":[15,0,15]"));

    Files.delete(guard);
    String destination = ".ae/plans/p-ccf4bbc2528be088";
    Path obstruction = Files.writeString(site.resolve(destination), "occupied");
    Result failed = run("plan", "--snapshot", "bda5", "--registry", "0fd2", "--stage", "100");

    assertEquals(ExitCode.ENGINE_FAULT.status(), failed.status(), failed.err());
    assertTrue(failed.err().contains("p-ccf4bbc2528be088"), failed.err());
    assertEquals("occupied", Files.readString(obstruction));
    assertArrayEquals(oldPlan, Files.readAllBytes(oldManifest));
    byte[] remaining = Files.readAllBytes(protections);
    assertArrayEquals(protectedBytes, remaining, new String(remaining, StandardCharsets.UTF_8));

    Files.delete(obstruction);
    Result retry = run("plan", "--snapshot", "bda5", "--registry", "0fd2", "--stage", "100");
    assertEquals(ExitCode.FINISHED.status(), retry.status(), retry.err());
    assertEquals("planned: " + destination + "\n", retry.out());
    assertEquals("{\"protections\":[],\"site\":\"hall\"}", Files.readString(protections));
  }

  @Test
  void aPlanDirectoryHoldingOtherBytesThanItsIdNamesIsAnEngineFaultExitThree() throws IOException {
    copyOneBox();
    assertEquals(0, run("plan", "--snapshot", "bda5", "--registry", "0fd2").status());

    Files.writeString(site.resolve(PLAN + "/registry.json"), "{}", StandardCharsets.UTF_8);

    Result result = run("--json", "plan", "--snapshot", "bda5", "--registry", "0fd2");

    assertEquals(ExitCode.ENGINE_FAULT.status(), result.status());
    assertEquals(
        """
        {"command":"plan","event":"started","registry":"0fd2","snapshot":"bda5"}
        {"event":"failed","fault":{"invariant":"published-plan-is-its-id","kind":"engine","message":"p-fa33de085ac59a25 holds other bytes in registry.json"}}
        """,
        result.out());
    assertEquals("", result.err());
  }

  @Test
  void aPlanDirectoryThatCannotBeReadIsAnIoFailureExitFourAndTheJsonStreamEndsWithFailed()
      throws IOException {
    copyOneBox();
    assertEquals(0, run("plan", "--snapshot", "bda5", "--registry", "0fd2").status());

    Path cells = site.resolve(PLAN + "/cells");
    assumeTrue(Files.getFileAttributeView(cells, PosixFileAttributeView.class) != null);
    var originalPermissions = Files.getPosixFilePermissions(cells);
    Files.setPosixFilePermissions(cells, Set.of());

    try {
      // A user that can read it anyway, such as root, cannot show the failure.
      assumeFalse(Files.isReadable(cells));
      Result result = run("--json", "plan", "--snapshot", "bda5", "--registry", "0fd2");

      assertEquals(ExitCode.IO.status(), result.status());
      assertEquals(
          """
          {"command":"plan","event":"started","registry":"0fd2","snapshot":"bda5"}
          {"event":"failed","fault":{"kind":"io","message":"publishing the plan failed: AccessDeniedException","path":".ae/plans/p-fa33de085ac59a25"}}
          """,
          result.out());
    } finally {
      Files.setPosixFilePermissions(cells, originalPermissions);
    }
  }

  @Test
  void aPlanWithAnElementThatCannotBePlannedFinishesWithExitZeroAndItsFindings()
      throws IOException {
    copyOneBox();
    Files.writeString(
        site.resolve("floor.ae"),
        Files.readString(site.resolve("floor.ae"), StandardCharsets.UTF_8)
            .replace("minecraft:stone", "minecraft:glass"),
        StandardCharsets.UTF_8);

    Result result = run("--json", "plan", "--snapshot", "bda5", "--registry", "0fd2");

    assertEquals(ExitCode.FINISHED.status(), result.status());
    assertEquals(
        """
        {"command":"plan","event":"started","registry":"0fd2","snapshot":"bda5"}
        {"event":"finished","findings":[{"cause":"unlisted_block","code":"AE5001","column":7,"line":1,"message":"The cells of floor cannot be planned: unlisted_block.","name":"floor","path":"floor.ae"}],"path":".ae/plans/p-ffa6ffabcd86362c","plan_id":"p-ffa6ffabcd86362c"}
        """,
        result.out());
    assertEquals("", result.err());
  }

  @Test
  void aDesignNestedTooDeepIsRefusedAtTheBraceThatIsTooDeep() throws IOException {
    copyOneBox();
    Files.writeString(
        site.resolve("floor.ae"),
        "cells floor {\n  a = " + "{ a = ".repeat(20_000) + "{}" + " }".repeat(20_000) + "\n}\n");

    Result result = run("plan", "--snapshot", "bda5", "--registry", "0fd2");

    assertEquals(ExitCode.REFUSED.status(), result.status(), result.err());
    // The 65th brace, whatever stands after it.
    assertTrue(
        result
            .out()
            .contains(
                "AE1001 nested_too_deep at floor.ae:2:391: Lists and records nest at most 64"
                    + " deep."),
        result.out());
  }

  @Test
  void aRefusalIsTheLastEventOfAJsonStreamWithTheNameTheFindingCarries() {
    Result result = run("--json", "plan", "--snapshot", "0000", "--registry", "sha256:0fd2");

    assertEquals(ExitCode.REFUSED.status(), result.status());
    assertEquals(
        """
        {"command":"plan","event":"started","registry":"0fd2","snapshot":"0000"}
        {"event":"refused","findings":[{"cause":"unknown","code":"AE8003","message":"The stored file 0000 cannot be used: unknown.","name":"0000"},{"cause":"unknown","code":"AE8003","message":"The stored file 0fd2 cannot be used: unknown.","name":"0fd2"}]}
        """,
        result.out());
    assertEquals(
        result,
        run("--json", "plan", "--snapshot", "0000", "--registry", "sha256:0fd2", "--stage", "100"));
  }
}
