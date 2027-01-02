package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.JsonNode;

/// A component whose authoring part throws while it loads, which only loading it can find: solving
/// a world whose lock holds it. The world's other component is sound. Each fixture's exception
/// carries the same message, which stands for whatever an extension might quote.
class ThrowingPartConformanceTest {
  private static final String THROWER = "fixture.thrower";
  private static final String PACKAGE = "fixture/thrower/authoring/";
  private static final String MESSAGE_OF_THE_EXCEPTION = "quoted-by-the-extension";

  @TempDir Path temp;

  @ParameterizedTest
  @CsvSource({
    "Constructing, java.lang.IllegalStateException",
    "Registering, java.lang.NoSuchMethodError",
    "Missing, java.lang.NoClassDefFoundError"
  })
  void solvingOneElementNamesThePartAndWhatItThrew(String entry, String thrown) throws IOException {
    assertNamesThePart(entry, thrown, "a", "--component", "fixture.fresh", "--solver", "trace");
  }

  @Test
  void solvingStaleElementsNamesThePart() throws IOException {
    assertNamesThePart("Registering", "java.lang.NoSuchMethodError", "--stale");
  }

  /// The list of a stale solve loads the part, and the job that follows it does not.
  @Test
  void aStaleJobNamesAPartThatLoadedForTheList() throws IOException {
    assertNamesThePart("Once", "java.io.UncheckedIOException", "--stale");
  }

  @Test
  void theTextOfASolveSaysWhatThePartThrew() throws IOException {
    var site = UnloadedPartSite.in(temp);
    site.lock(THROWER, thrower("Registering"));

    var run = site.solve(List.of(), "--stale");

    assertEquals(1, run.status(), run::printed);
    assertTrue(run.printed().contains("AE8022"), run::printed);
    assertTrue(run.printed().contains("java.lang.NoSuchMethodError"), run::printed);
    assertFalse(run.printed().contains(MESSAGE_OF_THE_EXCEPTION), run::printed);
  }

  @Test
  void theListOfPendingSolvesNamesThePart() throws Exception {
    var site = UnloadedPartSite.in(temp);
    String stored = site.lock(THROWER, thrower("Constructing"));

    var refused = site.pending(temp.resolve("serve.stderr"));

    assertThrownBy(refused, "java.lang.IllegalStateException", stored);
  }

  private void assertNamesThePart(String entry, String thrown, String... target)
      throws IOException {
    var site = UnloadedPartSite.in(temp);
    String stored = site.lock(THROWER, thrower(entry));

    assertThrownBy(site.refused(target), thrown, stored);
  }

  private static void assertThrownBy(JsonNode findings, String thrown, String stored) {
    UnloadedPartSite.assertNamed(
        findings, THROWER, "invalid_entry", "Loading it threw " + thrown + ".", stored);
    assertFalse(findings.toString().contains(MESSAGE_OF_THE_EXCEPTION), findings::toString);
  }

  // Missing names a class the jar leaves out, as one built against another release would.
  private static byte[] thrower(String entry) throws IOException {
    return UnloadedPartSite.component(
        THROWER, "0.2.11", "fixture.thrower.authoring." + entry, List.of(PACKAGE + entry));
  }
}
