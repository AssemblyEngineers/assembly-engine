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
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.read.Read;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Runs the registration cases of the member shapes fixtures, those with a `kinds.txt` and no
/// design file, through the engine's registry: each kind of a case is registered in a [Recorder]
/// and the refusals are compared with the `findings.txt` of the case.
class MemberShapesRegistrationConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "member-shapes");

  @TestFactory
  Stream<DynamicTest> everyRegistrationCase() throws IOException {
    List<Path> cases = registrationCases();
    assertFalse(cases.isEmpty(), "the member shapes fixtures hold no registration case");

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

    // A kind with no refusal is registered.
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
        case "member" -> current.members.add(declared(fields.subList(1, fields.size())));
        case "field" ->
            current.fieldsOf(fields.get(1)).add(declared(fields.subList(2, fields.size())));
        case "feature" -> current.features.add(declared(fields.subList(1, fields.size())));
        case "read" -> current.reads.add(read(fields));
        default -> {}
      }
    }

    return kinds;
  }

  private static Read read(List<String> fields) {
    Name member = new Name(fields.get(1));
    return switch (fields.get(2)) {
      case "feature" -> new Read.OfFeature(member, new Name(fields.get(3)));
      case "facet" -> new Read.OfFacet(member, new RoleName(fields.get(3)));
      default -> new Read.OfComposedFacet(member, new RoleName(fields.get(3)));
    };
  }

  /// A member, a feature or a field from `name type presence [values]`. A records member has its
  /// fields added by the lines that follow, and a field may be of a type no record can hold.
  private static Member declared(List<String> fields) {
    Name name = new Name(fields.get(0));
    Member member =
        switch (fields.get(1)) {
          case "CHOICE" ->
              Member.choice(name, fields.subList(3, fields.size()).toArray(String[]::new));
          case "RECORDS" -> Member.records(name);
          case "ELEMENTS" -> Member.elements(name);
          default -> new Member(name, Member.Type.valueOf(fields.get(1)));
        };
    return fields.get(2).equals("optional") ? Member.optional(member) : member;
  }

  /// A kind of a case: its members, its features and its reads.
  private static final class Kind {
    final List<Member> members = new ArrayList<>();
    final Map<String, List<Member>> fields = new LinkedHashMap<>();
    final List<Member> features = new ArrayList<>();
    final List<Read> reads = new ArrayList<>();

    /// The fields the lines so far gave a records member.
    List<Member> fieldsOf(String member) {
      return fields.computeIfAbsent(member, _ -> new ArrayList<>());
    }

    /// The members with the fields of each records member, which the lines gave after it.
    List<Member> built() {
      return members.stream()
          .map(member ->
              member.type() == Member.Type.RECORDS
                  ? withFields(member, fields.getOrDefault(member.name().text(), List.of()))
                  : member)
          .toList();
    }

    private static Member withFields(Member member, List<Member> fields) {
      return new Member(member.name(), member.type(), member.presence(), member.choices(), fields);
    }

    ElementKind registration(String name) {
      return new ElementKind(new Name(name), built(), features, reads, _ -> List.of());
    }
  }
}
