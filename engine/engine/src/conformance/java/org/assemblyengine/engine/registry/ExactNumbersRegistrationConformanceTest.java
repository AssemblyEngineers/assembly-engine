package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Runs the registration cases of the exact numbers fixtures, those with a `kinds.txt` and no
/// design file, through the engine's registry: each kind of a case is registered in a [Recorder]
/// and the refusals are compared with the `findings.txt` of the case.
class ExactNumbersRegistrationConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "exact-numbers");

  @TestFactory
  Stream<DynamicTest> everyRegistrationCase() throws IOException {
    List<Path> cases = registrationCases();
    assertFalse(cases.isEmpty(), "the exact numbers fixtures hold no registration case");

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
    Map<String, Kind> kinds = parse(directory);
    kinds.forEach((name, kind) -> recorder.elementKind(kind.registration(name)));

    List<String> actual = new ArrayList<>();
    for (Recorder.Refusal refusal : recorder.refused()) {
      actual.add(refusal.code().text() + " " + refusal.cause().text() + " " + refusal.kind());
    }
    List<String> expected =
        Files.readAllLines(directory.resolve("findings.txt"), StandardCharsets.UTF_8);
    assertEquals(expected, actual);

    // A kind with no refusal is registered, and one with a refusal is not.
    kinds.forEach((name, kind) -> {
      boolean refused = actual.stream().anyMatch(line -> line.endsWith(" " + name));
      assertEquals(!refused, recorder.accepted().containsKey(name), name);
    });
  }

  /// The kinds of a case's `kinds.txt` by name, in the order they are written.
  private static Map<String, Kind> parse(Path directory) throws IOException {
    var kinds = new LinkedHashMap<String, Kind>();
    String name = "";
    for (String line : Files.readAllLines(directory.resolve("kinds.txt"), StandardCharsets.UTF_8)) {
      List<String> fields = List.of(line.split(" "));
      if (fields.getFirst().equals("kind")) {
        name = fields.get(1);
        kinds.put(name, new Kind());
        continue;
      }

      Kind current = Objects.requireNonNull(kinds.get(name), "a line comes after its kind");
      switch (fields.getFirst()) {
        case "member" -> current.members.add(declared(fields));
        case "feature" -> current.features.add(declared(fields));
        default -> throw new AssertionError(line);
      }
    }

    return kinds;
  }

  /// A member or a feature from `member name TYPE presence`.
  private static Member declared(List<String> fields) {
    Member member = new Member(new Name(fields.get(1)), Member.Type.valueOf(fields.get(2)));
    return fields.get(3).equals("optional") ? Member.optional(member) : member;
  }

  /// A kind of a case: its members and its features.
  private static final class Kind {
    final List<Member> members = new ArrayList<>();
    final List<Member> features = new ArrayList<>();

    ElementKind registration(String name) {
      return new ElementKind(new Name(name), members, features, List.of(), _ -> List.of());
    }
  }
}
