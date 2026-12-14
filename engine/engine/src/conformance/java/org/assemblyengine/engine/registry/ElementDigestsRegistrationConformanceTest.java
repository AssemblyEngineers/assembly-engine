package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Runs the registration cases of the element digests fixtures, those with a `kinds.txt` and no
/// design file, through the engine's registry: each kind of a case is registered in a [Recorder]
/// and the refusals are compared with the `findings.txt` of the case, or with none.
class ElementDigestsRegistrationConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "element-digests");

  @TestFactory
  Stream<DynamicTest> everyCase() throws IOException {
    List<Path> cases = registrationCases();
    assertFalse(cases.isEmpty(), "the element digests fixtures hold no registration case");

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
    var recorder = new Recorder("fixture");
    List<DigestCaseKinds.Kind> kinds = DigestCaseKinds.parse(directory.resolve("kinds.txt"));
    for (DigestCaseKinds.Kind kind : kinds) {
      var members = kind.members().stream().map(declared -> declared.member(List.of())).toList();
      recorder.elementKind(
          new ElementKind(new Name(kind.name()), members, List.of(), kind.reads(), _ -> List.of()));
    }

    List<String> actual = new ArrayList<>();
    for (Recorder.Refusal refusal : recorder.refused()) {
      actual.add(refusal.code().text() + " " + refusal.cause().text() + " " + refusal.kind());
    }
    Path findings = directory.resolve("findings.txt");
    List<String> expected =
        Files.exists(findings) ? Files.readAllLines(findings, StandardCharsets.UTF_8) : List.of();
    assertEquals(expected, actual);

    // A kind with no refusal is registered, and a kind with one is not.
    for (DigestCaseKinds.Kind kind : kinds) {
      boolean refused = actual.stream().anyMatch(line -> line.endsWith(" " + kind.name()));
      assertEquals(!refused, recorder.accepted().containsKey(kind.name()), kind.name());
    }
  }
}
