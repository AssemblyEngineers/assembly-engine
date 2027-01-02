package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.assemblyengine.authoring.AuthoringParts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// A component whose authoring part needs a newer authoring API than this `ae` loads: adding it,
/// and solving a world whose lock holds it already. The world's other component is sound.
class AuthoringLevelConformanceTest {
  private static final String NEWER = "fixture.newer";
  private static final String REASON = AuthoringParts.levelRefusal("0.3.0").orElseThrow();
  private static final String MESSAGE =
      "The authoring part of fixture.newer cannot be loaded: unsupported_api: " + REASON;

  @TempDir Path temp;

  @Test
  void addRefusesTheComponent() throws IOException {
    Path site = UnloadedPartSite.in(temp).root();
    Path jar = Files.write(temp.resolve("newer.jar"), newer());
    String lock = Files.readString(site.resolve("world.lock"));

    var run = CaseFiles.run(List.of("component", "add", "--file", jar.toString()), site);

    assertEquals(1, run.status(), run::printed);
    assertTrue(run.printed().contains("AE8022"), run::printed);
    assertTrue(run.printed().contains(MESSAGE), run::printed);
    assertEquals(lock, Files.readString(site.resolve("world.lock")));
  }

  // The registry does not judge a component whose id it refuses, here for a segment the sound one
  // shares, so a locked one can say anything about its level.
  @Test
  void addDoesNotEndOnALevelThatIsNone() throws IOException {
    var site = UnloadedPartSite.in(temp);
    byte[] jar =
        UnloadedPartSite.component("other.fresh", "abc", "other.authoring.Entry", List.of());
    Files.delete(site.root().resolve(site.lock("other.fresh", jar)));
    Path file = Files.write(temp.resolve("other.jar"), jar);

    var run = CaseFiles.run(List.of("component", "add", "--file", file.toString()), site.root());

    assertEquals(0, run.status(), run::printed);
  }

  @Test
  void solvingOneElementNamesThePart() throws IOException {
    assertNamesThePart("a", "--component", "fixture.fresh", "--solver", "trace");
  }

  @Test
  void solvingStaleElementsNamesThePart() throws IOException {
    assertNamesThePart("--stale");
  }

  @Test
  void theTextOfASolveSaysWhichLevelThePartNeeds() throws IOException {
    var site = UnloadedPartSite.in(temp);
    site.lock(NEWER, newer());

    var run = site.solve(List.of(), "--stale");

    assertEquals(1, run.status(), run::printed);
    assertTrue(run.printed().contains(REASON), run::printed);
  }

  @Test
  void theListOfPendingSolvesNamesThePart() throws Exception {
    var site = UnloadedPartSite.in(temp);
    String stored = site.lock(NEWER, newer());

    UnloadedPartSite.assertNamed(
        site.pending(temp.resolve("serve.stderr")), NEWER, "unsupported_api", REASON, stored);
  }

  private void assertNamesThePart(String... target) throws IOException {
    var site = UnloadedPartSite.in(temp);
    String stored = site.lock(NEWER, newer());

    UnloadedPartSite.assertNamed(site.refused(target), NEWER, "unsupported_api", REASON, stored);
  }

  private static byte[] newer() throws IOException {
    return UnloadedPartSite.component(NEWER, "0.3.0", "fixture.newer.authoring.Entry", List.of());
  }
}
