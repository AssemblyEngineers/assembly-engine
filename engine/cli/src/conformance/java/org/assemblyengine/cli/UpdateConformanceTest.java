package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// Runs `ae update` as each copy of `engine/conformance/fixtures/update` and holds the refusal, as
/// text and as an event, to the case. None of them asks for a version, so nothing is installed.
class UpdateConformanceTest {
  private static final Path CASES = Path.of(System.getProperty("assembly.fixtureRoot"), "update");
  private static final Map<String, InstalledCopy> COPIES =
      Map.of(
          "homebrew",
          new InstalledCopy.FromHomebrew(),
          "other-copy",
          new InstalledCopy.Other(),
          "no-answer",
          new InstalledCopy.FromScript(
              Path.of("versions/ae-0.6.1"), Path.of("versions"), Path.of("bin/ae")));

  @TempDir Path folder;

  @Test
  void everyCaseHasACopy() throws IOException {
    try (Stream<Path> entries = Files.list(CASES)) {
      var cases =
          entries.filter(Files::isDirectory).map(path -> path.getFileName().toString()).toList();
      assertEquals(new TreeSet<>(COPIES.keySet()), new TreeSet<>(cases));
    }
  }

  @TestFactory
  Stream<DynamicTest> everyCase() {
    return COPIES.keySet().stream()
        .sorted()
        .map(name -> DynamicTest.dynamicTest(name, () -> assertRefused(name)));
  }

  private void assertRefused(String name) throws IOException {
    Path directory = CASES.resolve(name);
    assertEquals(
        Files.readString(directory.resolve("stdout.txt")), run(name, Rendering.TEXT), "stdout");

    JsonNode finding = new ObjectMapper().readTree(run(name, Rendering.JSON)).at("/findings/0");
    assertEquals(
        Files.readAllLines(directory.resolve("findings.txt")),
        List.of(finding.at("/code").asString() + " " + finding.at("/cause").asString() + " - -"),
        "findings");
    assertFalse(finding.has("path"), "the finding has a place");
  }

  private String run(String name, Rendering rendering) {
    var command = new UpdateCommand();
    command.in(
        new UpdateCommand.Surroundings(
            () -> COPIES.get(name),
            ReleaseNumber.parse("0.6.1").orElseThrow(),
            Optional.empty(),
            true,
            Optional.empty()));
    var out = new ByteArrayOutputStream();
    var err = new ByteArrayOutputStream();

    ExitCode status =
        command.run(
            folder,
            new EventSink(
                rendering,
                InputStream.nullInputStream(),
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8)));

    assertEquals(ExitCode.REFUSED, status);
    assertEquals("", err.toString(StandardCharsets.UTF_8), "stderr");
    return out.toString(StandardCharsets.UTF_8);
  }
}
