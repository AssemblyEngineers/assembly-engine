package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Runs every case under `engine/conformance/fixtures/bands` through the extension API and the real
/// lowerer. A band case gives a path and the one call `band(from, to)` on it: the test builds the
/// `Path` with the laying the case names, or without one when it names none, and compares the cells
/// the call gives, each with its offset, with the case's, or expects the exception the case gives.
/// A sweep case is written as a varying profiles case is, and is planned and compared as the
/// conformance test of varying profiles plans and compares one.
///
/// The cases are found by listing the directory, so a new case runs without a change here and an
/// empty directory fails.
class BandsConformanceTest {
  private static final Path ROOT = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final Duration LIMIT = Duration.ofMinutes(2);

  @TestFactory
  Stream<DynamicTest> everyCase() throws IOException {
    List<Path> cases;
    try (Stream<Path> entries = Files.list(ROOT.resolve("bands"))) {
      cases = entries.filter(Files::isDirectory).sorted().toList();
    }

    assertFalse(cases.isEmpty(), "the band fixtures hold no case");
    return cases.stream()
        .map(each -> dynamicTest(each.getFileName().toString(), () -> bounded(each)));
  }

  // A case that never ends, since a defect in a walk can make it endless, is failed with its name
  // instead of being waited for.
  private static void bounded(Path directory) {
    assertTimeoutPreemptively(
        LIMIT,
        () -> run(directory),
        "case " + directory.getFileName() + " did not end within " + LIMIT.toSeconds() + "s");
  }

  private static void run(Path directory) throws IOException {
    if (Files.exists(directory.resolve("sweep.txt"))) {
      new VaryingProfilesConformanceTest().run(directory);
      return;
    }

    List<String> lines = lines(directory.resolve("path.txt"));
    if (Files.exists(directory.resolve("thrown.txt"))) {
      assertEquals(
          List.of("java.lang.IllegalArgumentException"), lines(directory.resolve("thrown.txt")));
      assertThrows(IllegalArgumentException.class, () -> band(lines));
      return;
    }

    assertEquals(lines(directory.resolve("band.txt")), band(lines), "the cells of the band");
  }

  // The lines of `band.txt` that the call a case's `path.txt` gives makes.
  private static List<String> band(List<String> lines) {
    Optional<org.assemblyengine.extension.api.space.Path.Laying> laying = Optional.empty();
    var corners = new ArrayList<Position>();
    var radii = new ArrayList<Long>();
    long from = 0;
    long to = 0;
    for (String line : lines) {
      String[] words = line.split(" ", -1);
      switch (words[0]) {
        case "walked" ->
            laying = Optional.of(org.assemblyengine.extension.api.space.Path.Laying.WALKED);
        case "segmented" ->
            laying = Optional.of(org.assemblyengine.extension.api.space.Path.Laying.SEGMENTED);
        case "corner" -> {
          corners.add(new Position(number(words, 1), number(words, 2), number(words, 3)));
          radii.add(number(words, 4));
        }
        case "band" -> {
          from = number(words, 1);
          to = number(words, 2);
        }
        default -> throw new AssertionError("a line of path.txt that means nothing: " + line);
      }
    }

    var path =
        laying
            .map(laid -> new org.assemblyengine.extension.api.space.Path(corners, radii, laid))
            .orElseGet(() -> new org.assemblyengine.extension.api.space.Path(corners, radii));
    var cells = new ArrayList<String>();
    path.band(from, to)
        .forEach(cell ->
            cells.add(
                "cell %d %d %d %d"
                    .formatted(cell.at().x(), cell.at().y(), cell.at().z(), cell.across())));
    return cells;
  }

  private static long number(String[] words, int index) {
    return Long.parseLong(words[index]);
  }

  private static List<String> lines(Path file) throws IOException {
    return Files.readAllLines(file, StandardCharsets.UTF_8).stream()
        .filter(line -> !line.isBlank())
        .toList();
  }
}
