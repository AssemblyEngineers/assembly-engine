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
  private static final String PLAN = ".ae-world/plans/" + PlanHashTest.PLAN_ID;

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
    PlanHashTest.oneBoxWorld(site);
  }

  @Test
  void stageOptionPublishesStagesWithoutChangingCellsOrOrder() throws IOException {
    copyOneBox();

    Result unstaged =
        run("--json", "plan", "--assembly", "bay", "--snapshot", "bda5", "--registry", "0fd2");
    Result staged =
        run(
            "--json",
            "plan",
            "--assembly",
            "bay",
            "--snapshot",
            "bda5",
            "--registry",
            "0fd2",
            "--stage",
            "100");

    assertEquals(ExitCode.FINISHED.status(), unstaged.status());
    assertEquals(ExitCode.FINISHED.status(), staged.status());
    assertEquals(
        """
        {"command":"plan","event":"started","registry":"0fd2","snapshot":"bda5"}
        {"event":"finished","findings":[],"path":".ae-world/plans/p-b034edb70c1a734f","plan_id":"p-b034edb70c1a734f"}
        """,
        unstaged.out());
    assertEquals(
        """
        {"command":"plan","event":"started","registry":"0fd2","snapshot":"bda5"}
        {"event":"finished","findings":[],"path":".ae-world/plans/p-406adab4223f5a92","plan_id":"p-406adab4223f5a92"}
        """,
        staged.out());
    assertEquals("", unstaged.err());
    assertEquals("", staged.err());

    Path unstagedPlan = site.resolve(PLAN);
    Path stagedPlan = site.resolve(".ae-world/plans/p-406adab4223f5a92");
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
    Files.writeString(site.resolve(".ae-world/plans"), "a file", StandardCharsets.UTF_8);

    Result result = run("plan", "--assembly", "bay", "--snapshot", "bda5", "--registry", "0fd2");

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
        run("plan", "--assembly", "bay", "--snapshot", "bda5", "--registry", "0fd2").status());
    Path oldManifest = site.resolve(PLAN + "/manifest.json");
    byte[] oldPlan = Files.readAllBytes(oldManifest);
    Path guard =
        Files.writeString(
            site.resolve("bay/guard.ae"),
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
        run("plan", "--assembly", "bay", "--snapshot", "bda5", "--registry", "0fd2").status());
    Path protections = site.resolve(".ae-world/protections.json");
    byte[] protectedBytes = Files.readAllBytes(protections);
    assertTrue(Files.readString(protections).contains("\"max\":[15,0,15]"));

    Files.delete(guard);
    String destination = ".ae-world/plans/p-406adab4223f5a92";
    Path obstruction = Files.writeString(site.resolve(destination), "occupied");
    Result failed =
        run(
            "plan",
            "--assembly",
            "bay",
            "--snapshot",
            "bda5",
            "--registry",
            "0fd2",
            "--stage",
            "100");

    assertEquals(ExitCode.ENGINE_FAULT.status(), failed.status(), failed.err());
    assertTrue(failed.err().contains("p-406adab4223f5a92"), failed.err());
    assertEquals("occupied", Files.readString(obstruction));
    assertArrayEquals(oldPlan, Files.readAllBytes(oldManifest));
    byte[] remaining = Files.readAllBytes(protections);
    assertArrayEquals(protectedBytes, remaining, new String(remaining, StandardCharsets.UTF_8));

    Files.delete(obstruction);
    Result retry =
        run(
            "plan",
            "--assembly",
            "bay",
            "--snapshot",
            "bda5",
            "--registry",
            "0fd2",
            "--stage",
            "100");
    assertEquals(ExitCode.FINISHED.status(), retry.status(), retry.err());
    assertEquals("planned: " + destination + "\n", retry.out());
    assertEquals("{\"protections\":[],\"site\":\"hall\"}", Files.readString(protections));
  }

  @Test
  void aPlanDirectoryHoldingOtherBytesThanItsIdNamesIsAnEngineFaultExitThree() throws IOException {
    copyOneBox();
    assertEquals(
        0, run("plan", "--assembly", "bay", "--snapshot", "bda5", "--registry", "0fd2").status());

    Files.writeString(site.resolve(PLAN + "/registry.json"), "{}", StandardCharsets.UTF_8);

    Result result =
        run("--json", "plan", "--assembly", "bay", "--snapshot", "bda5", "--registry", "0fd2");

    assertEquals(ExitCode.ENGINE_FAULT.status(), result.status());
    assertEquals(
        """
        {"command":"plan","event":"started","registry":"0fd2","snapshot":"bda5"}
        {"event":"failed","fault":{"invariant":"published-plan-is-its-id","kind":"engine","message":"p-b034edb70c1a734f holds other bytes in registry.json"}}
        """,
        result.out());
    assertEquals("", result.err());
  }

  @Test
  void aPlanDirectoryThatCannotBeReadIsAnIoFailureExitFourAndTheJsonStreamEndsWithFailed()
      throws IOException {
    copyOneBox();
    assertEquals(
        0, run("plan", "--assembly", "bay", "--snapshot", "bda5", "--registry", "0fd2").status());

    Path cells = site.resolve(PLAN + "/cells");
    assumeTrue(Files.getFileAttributeView(cells, PosixFileAttributeView.class) != null);
    var originalPermissions = Files.getPosixFilePermissions(cells);
    Files.setPosixFilePermissions(cells, Set.of());

    try {
      // A user that can read it anyway, such as root, cannot show the failure.
      assumeFalse(Files.isReadable(cells));
      Result result =
          run("--json", "plan", "--assembly", "bay", "--snapshot", "bda5", "--registry", "0fd2");

      assertEquals(ExitCode.IO.status(), result.status());
      assertEquals(
          """
          {"command":"plan","event":"started","registry":"0fd2","snapshot":"bda5"}
          {"event":"failed","fault":{"kind":"io","message":"publishing the plan failed: AccessDeniedException","path":".ae-world/plans/p-b034edb70c1a734f"}}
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
        site.resolve("bay/floor.ae"),
        Files.readString(site.resolve("bay/floor.ae"), StandardCharsets.UTF_8)
            .replace("minecraft:stone", "minecraft:glass"),
        StandardCharsets.UTF_8);

    Result result =
        run("--json", "plan", "--assembly", "bay", "--snapshot", "bda5", "--registry", "0fd2");

    assertEquals(ExitCode.FINISHED.status(), result.status());
    assertEquals(
        """
        {"command":"plan","event":"started","registry":"0fd2","snapshot":"bda5"}
        {"event":"finished","findings":[{"cause":"unlisted_block","code":"AE5001","column":7,"line":1,"message":"The cells of bay.floor cannot be planned: unlisted_block.","name":"bay.floor","path":"bay/floor.ae"}],"path":".ae-world/plans/p-ee68a6a369e56da5","plan_id":"p-ee68a6a369e56da5"}
        """,
        TerminalAssertions.legacy(result.out()));
    assertEquals("", result.err());
  }

  @Test
  void aDesignNestedTooDeepIsRefusedAtTheBraceThatIsTooDeep() throws IOException {
    copyOneBox();
    Files.writeString(
        site.resolve("bay/floor.ae"),
        "cells floor {\n  a = " + "{ a = ".repeat(20_000) + "{}" + " }".repeat(20_000) + "\n}\n");

    Result result = run("plan", "--assembly", "bay", "--snapshot", "bda5", "--registry", "0fd2");

    assertEquals(ExitCode.REFUSED.status(), result.status(), result.err());
    // The 65th brace, whatever stands after it.
    assertTrue(
        result
            .out()
            .contains(
                "error[AE1001]: Lists and records nest at most 64 deep.\n --> bay/floor.ae:2:391"),
        result.out());
  }

  @Test
  void aRefusalIsTheLastEventOfAJsonStreamWithTheNameTheFindingCarries() throws IOException {
    copyOneBox();
    Files.delete(
        site.resolve(".ae-world/registry")
            .resolve("0fd2c7aea8b8fe911e218e2fc73dfbda98a8421aa3bb9d315ae9e4d4804c40e0.json"));
    Result result =
        run(
            "--json",
            "plan",
            "--assembly",
            "bay",
            "--snapshot",
            "0000",
            "--registry",
            "sha256:0fd2");

    assertEquals(ExitCode.REFUSED.status(), result.status());
    assertEquals(
        """
        {"command":"plan","event":"started","registry":"0fd2","snapshot":"0000"}
        {"event":"refused","findings":[{"cause":"unknown","code":"AE8003","message":"The stored file 0000 cannot be used: unknown.","name":"0000"},{"cause":"unknown","code":"AE8003","message":"The stored file 0fd2 cannot be used: unknown.","name":"0fd2"}]}
        """,
        TerminalAssertions.legacy(result.out()));
    assertEquals(
        result,
        run(
            "--json",
            "plan",
            "--assembly",
            "bay",
            "--snapshot",
            "0000",
            "--registry",
            "sha256:0fd2",
            "--stage",
            "100"));
  }
}
