package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// The log file as the real entry points start it, with the system's clock: it is on by default,
/// one variable turns it off, and the run leaves the same result either way.
@Timeout(180)
class StartedLogProcessTest {
  private static final String PLAN =
      "plan --assembly bay --snapshot "
          + PlanHashTest.SNAPSHOT
          + " --registry "
          + PlanHashTest.REGISTRY;

  @TempDir Path temp;

  @ParameterizedTest
  @ValueSource(strings = {PLAN, "--json " + PLAN, "plan --no-such-option", "--version"})
  void theLogIsOnAndChangesNothingElse(String line) throws IOException, InterruptedException {
    List<String> arguments = List.of(line.split(" ", -1));
    Path with = world("with");
    Path without = world("without");
    StartedRun logged = StartedRun.of(with, temp.resolve("home"), "", arguments);
    StartedRun off = StartedRun.of(without, temp.resolve("other-home"), "off", arguments);

    assertEquals("", off.log());
    assertEquals(off, new StartedRun(logged.status(), logged.out(), logged.err(), ""));
    assertEquals(CommandLogProcessTest.files(without), CommandLogProcessTest.files(with));
    String log = logged.log();
    assertTrue(log.contains(" started (Java " + Runtime.version() + ", "), log);
    assertTrue(log.contains("ended with status " + logged.status() + " ("), log);
  }

  @Test
  void theFindingsOfARefusedDesignAreTheSameWithTheLog() throws IOException, InterruptedException {
    Path site = world("refused");
    Files.writeString(site.resolve("bay/floor.ae"), "fill {\n");
    List<String> arguments = List.of(("--json " + PLAN).split(" ", -1));
    StartedRun off = StartedRun.of(site, temp.resolve("other-home"), "off", arguments);
    StartedRun logged = StartedRun.of(site, temp.resolve("home"), "", arguments);

    assertEquals(1, off.status(), off.toString());
    assertTrue(off.out().contains("\"AE1"), off.out());
    assertEquals(off, new StartedRun(logged.status(), logged.out(), logged.err(), ""));
    assertTrue(logged.log().contains("refused: "), logged.log());
  }

  @Test
  void theChildProcessOfASolveWritesIntoTheSameFolder() throws IOException, InterruptedException {
    Path site = Files.createDirectories(temp.resolve("solve"));
    TransportJobSite.installWorld(site, WorkerListFixtures.Variant.SOLVE, "transport track {}\n");
    Files.writeString(site.resolve("solve-fail"), "");
    String line = "--json solve bay.track --component fixture.transport --solver route";
    Path home = temp.resolve("home folder");
    StartedRun run = StartedRun.of(site, home, "", List.of(line.split(" ", -1)));

    assertEquals(1, run.status(), run.toString());
    assertTrue(run.log().contains("command: ae solve\n"), run.log());
    assertTrue(run.log().contains("running as the standalone child process\n"), run.log());
    assertTrue(run.log().contains("the solver or the survey failed: "), run.log());
  }

  private Path world(String name) throws IOException {
    Path site = temp.resolve(name).resolve("site");
    PlanHashTest.oneBoxWorld(site);
    return site;
  }
}
