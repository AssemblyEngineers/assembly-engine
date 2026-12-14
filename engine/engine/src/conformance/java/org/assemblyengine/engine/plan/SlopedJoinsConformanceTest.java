package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Runs every case under `engine/conformance/fixtures/sloped-joins` through the extension API and
/// the real lowerer. A case is a keyed sweep on a segmented path that climbs, whose section moves
/// between two stations whose cells lie at different heights, written as a varying profiles case
/// is, and is planned and compared as the conformance test of varying profiles plans and compares
/// one: each join must set every y from the lowest cell either of its ends sets to the highest.
///
/// The cases are found by listing the directory, so a new case runs without a change here and an
/// empty directory fails.
class SlopedJoinsConformanceTest {
  private static final Path ROOT = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final Duration LIMIT = Duration.ofMinutes(2);

  @TestFactory
  Stream<DynamicTest> everyCase() throws IOException {
    List<Path> cases;
    try (Stream<Path> entries = Files.list(ROOT.resolve("sloped-joins"))) {
      cases = entries.filter(Files::isDirectory).sorted().toList();
    }

    assertFalse(cases.isEmpty(), "the sloped joins fixtures hold no case");
    return cases.stream()
        .map(each -> dynamicTest(each.getFileName().toString(), () -> bounded(each)));
  }

  // A case that never ends, since a defect in a walk can make it endless, is failed with its name
  // instead of being waited for.
  private static void bounded(Path directory) {
    assertTimeoutPreemptively(
        LIMIT,
        () -> new VaryingProfilesConformanceTest().run(directory),
        "case " + directory.getFileName() + " did not end within " + LIMIT.toSeconds() + "s");
  }
}
