package org.assemblyengine.engine.language.syntax;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.language.CanonicalText;
import org.assemblyengine.engine.language.Formatter;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/// Runs every case of the list wrapping fixtures through `Formatter`, the entry `ae fmt` uses: the
/// design file, the other layout of its tokens when the case has one, and the case's own canonical
/// form, each of which must come out as the case's canonical form.
class ListWrappingConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "list-wrapping");

  /// Cases that add a second layout of the same tokens.
  private static final Set<String> WITH_VARIANT =
      Set.of("fits-at-limit", "hand-wrapped-fits", "hand-wrapped-long", "past-limit-by-one");

  @TestFactory
  Stream<DynamicTest> everyLayoutOfEveryCaseIsWrittenAsTheCaseHasIt() throws IOException {
    List<Path> cases = cases();
    assertFalse(cases.isEmpty(), "the list wrapping fixtures hold no case");

    return cases.stream()
        .flatMap(directory -> {
          String canonical = text(directory, "canonical.ae");
          return Stream.of("design.ae", "variant.ae", "canonical.ae")
              .filter(file -> Files.exists(directory.resolve(file)))
              .map(file ->
                  dynamicTest(
                      name(directory) + "/" + file,
                      () -> assertWritten(canonical, text(directory, file))));
        });
  }

  @Test
  void theCasesWithAnotherLayoutAreTheOnesTheFixturesGive() throws IOException {
    var found = new TreeSet<String>();
    for (Path directory : cases()) {
      if (Files.exists(directory.resolve("variant.ae"))) {
        found.add(name(directory));
      }
    }

    assertEquals(WITH_VARIANT, found);
  }

  private static void assertWritten(String canonical, String layout) {
    Outcome<CanonicalText> formatted =
        Formatter.format("design.ae", layout.getBytes(StandardCharsets.UTF_8));
    var done = assertInstanceOf(Outcome.Done.class, formatted, formatted.toString());
    assertEquals(canonical, ((CanonicalText) done.value()).text());
  }

  private static List<Path> cases() throws IOException {
    try (Stream<Path> entries = Files.list(FIXTURES)) {
      return entries.filter(Files::isDirectory).sorted().toList();
    }
  }

  private static String name(Path directory) {
    return directory.getFileName().toString();
  }

  private static String text(Path directory, String file) {
    try {
      return Files.readString(directory.resolve(file), StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
