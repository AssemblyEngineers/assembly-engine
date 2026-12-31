package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins how `ae index verify`, `ae index diff`, `ae index accept-drift` and `ae render` end when a
/// file of the site cannot be read or written: the exit status is the I/O status and the event
/// stream ends with a failed event that names the path, not an exception out of the command.
class InspectionFaultTest {
  private static final String PLAN = ".ae-world/plans/p-fa33de085ac59a25";

  @TempDir Path site;

  @org.junit.jupiter.api.BeforeEach
  void world() throws IOException {
    PlanHashTest.emptyWorld(site);
  }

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

  /// Writes a file at the path in the site, where the command expects a directory.
  private void makeAFileOf(String path) throws IOException {
    Path file = site.resolve(path);
    Files.createDirectories(file.getParent());
    Files.writeString(file, "a file", StandardCharsets.UTF_8);
  }

  @Test
  void verifyingWithAnIndexDirectoryThatIsAFileIsAnIoFailureAtTheLock() throws IOException {
    makeAFileOf(".ae-world/ownership");

    Result result = run("--json", "index", "verify");

    assertEquals(ExitCode.IO.status(), result.status());
    assertEquals(
        """
        {"command":"index verify","event":"started"}
        {"event":"failed","fault":{"kind":"io","message":"taking the index lock failed: FileAlreadyExistsException","path":".ae-world/ownership/lock"}}
        """,
        result.out());
    assertEquals("", result.err());
  }

  @Test
  void diffingWithAReceiptsDirectoryThatIsAFileIsAnIoFailureAtTheReceipts() throws IOException {
    makeAFileOf(".ae-world/history/entries");

    Result result = run("--json", "index", "diff", "--snapshot", "bda5");

    assertEquals(ExitCode.IO.status(), result.status());
    assertEquals(
        """
        {"command":"index diff","event":"started","snapshot":"bda5"}
        {"event":"failed","fault":{"kind":"io","message":"listing the receipts failed: NotDirectoryException","path":".ae-world/history/entries"}}
        """,
        result.out());
    assertEquals("", result.err());
  }

  @Test
  void acceptingDriftWithAnIndexDirectoryThatIsAFileIsAnIoFailureAtTheLock() throws IOException {
    makeAFileOf(".ae-world/ownership");

    Result result = run("--json", "index", "accept-drift", "--snapshot", "bda5");

    assertEquals(ExitCode.IO.status(), result.status());
    assertEquals(
        """
        {"command":"index accept-drift","event":"started","snapshot":"bda5"}
        {"event":"failed","fault":{"kind":"io","message":"taking the index lock failed: FileAlreadyExistsException","path":".ae-world/ownership/lock"}}
        """,
        result.out());
    assertEquals("", result.err());
  }

  @Test
  void renderingAPlanDirectoryThatCannotBeReadIsAnIoFailureAtThePlan() throws IOException {
    Path plan = site.resolve(PLAN);
    Files.createDirectories(plan);
    assumeTrue(Files.getFileAttributeView(plan, PosixFileAttributeView.class) != null);
    var originalPermissions = Files.getPosixFilePermissions(plan);
    Files.setPosixFilePermissions(plan, Set.of());

    try {
      // A user that can read it anyway, such as root, cannot show the failure.
      assumeFalse(Files.isReadable(plan));
      Result result =
          run(
              "--json",
              "render",
              "p-fa33de085ac59a25",
              "--assets",
              "assets.jar",
              "--view",
              "top",
              "--image",
              "change");

      assertEquals(ExitCode.IO.status(), result.status());
      assertEquals(
          """
          {"command":"render","event":"started","image":"change","plan_id":"p-fa33de085ac59a25","view":"top"}
          {"event":"failed","fault":{"kind":"io","message":"listing the plan failed: AccessDeniedException","path":".ae-world/plans/p-fa33de085ac59a25"}}
          """,
          result.out());
      assertEquals("", result.err());
    } finally {
      Files.setPosixFilePermissions(plan, originalPermissions);
    }
  }
}
