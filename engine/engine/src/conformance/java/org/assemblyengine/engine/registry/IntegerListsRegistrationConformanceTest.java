package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Runs the registration cases of the integer lists fixtures, those with a `kinds.txt` and no
/// design file, through the engine's registry: each element kind, part kind and group of settings
/// is registered in a [Recorder] in the order written, the registration ends, and the refusals are
/// compared with the case's `findings.txt`, none when the case has no such file.
class IntegerListsRegistrationConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "integer-lists");

  @TestFactory
  Stream<DynamicTest> everyRegistrationCase() throws IOException {
    List<Path> cases = registrationCases();
    assertFalse(cases.isEmpty(), "the integer lists fixtures hold no registration case");

    return cases.stream()
        .map(directory -> dynamicTest(directory.getFileName().toString(), () -> run(directory)));
  }

  private static List<Path> registrationCases() throws IOException {
    try (Stream<Path> entries = Files.list(FIXTURES)) {
      return entries
          .filter(Files::isDirectory)
          .filter(directory -> !Files.exists(directory.resolve("design.ae")))
          .sorted()
          .toList();
    }
  }

  private static void run(Path directory) throws IOException {
    List<IntegerListsKinds.Declaration> declarations = IntegerListsKinds.read(directory);
    Recorder recorder = IntegerListsKinds.register(declarations);

    List<String> actual =
        recorder.refused().stream()
            .map(refusal ->
                refusal.code().text() + " " + refusal.cause().text() + " " + refusal.kind())
            .toList();
    Path findings = directory.resolve("findings.txt");
    List<String> expected =
        Files.exists(findings) ? Files.readAllLines(findings, StandardCharsets.UTF_8) : List.of();
    assertEquals(expected, actual);

    // A kind with no refusal is registered, and one with a refusal is not.
    for (IntegerListsKinds.Declaration declaration : declarations) {
      String name = declaration.name();
      boolean refused =
          actual.stream()
              .anyMatch(line -> line.endsWith(" " + name) || line.contains(" " + name + "."));
      boolean registered =
          declaration.role() == IntegerListsKinds.Role.GROUP
              ? recorder.group().isPresent()
              : recorder.accepted().containsKey(name);
      assertEquals(!refused, registered, name);
    }
  }
}
