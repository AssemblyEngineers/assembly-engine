package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.serve.ToolBinding;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Resolves the stop rows of the integer lists fixtures against the binding a solve is pinned to:
/// the elements of the case's design with the values `ae serve` gives their members, which for a
/// list of integers are the list's text read as JSON, and the kinds of its `kinds.txt`. A row the
/// stop subject cannot hold, a negative one, is refused when the subject is made.
class IntegerListsStopsConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "integer-lists");
  private static final Pattern BLOCK = Pattern.compile("(\\w+) (\\w+) \\{");
  private static final Pattern MEMBER = Pattern.compile(" {2}(\\w+) = (.*)");
  private static final Place.Position AT = new Place.Position("design.ae", 1, 1);

  @TestFactory
  Stream<DynamicTest> everyCaseWithStopRows() throws IOException {
    List<Path> cases;
    try (Stream<Path> entries = Files.list(FIXTURES)) {
      cases =
          entries
              .filter(directory -> Files.exists(directory.resolve("stops.txt")))
              .sorted()
              .toList();
    }
    assertFalse(cases.isEmpty(), "the integer lists fixtures hold no stop rows");

    return cases.stream()
        .map(directory -> dynamicTest(directory.getFileName().toString(), () -> run(directory)));
  }

  private static void run(Path directory) throws IOException {
    ToolBinding binding = binding(directory);
    for (String line : Files.readAllLines(directory.resolve("stops.txt"), StandardCharsets.UTF_8)) {
      String[] parts = line.split(" \\| ", -1);
      assertEquals(parts[3], resolution(binding, parts), line);
    }
  }

  private static String resolution(ToolBinding binding, String[] parts) {
    StopSubject subject;
    try {
      subject =
          new StopSubject(
              new Name(parts[0]),
              new Name(parts[1]),
              OptionalInt.of(Integer.parseInt(parts[2])),
              Optional.empty());
    } catch (IllegalArgumentException refused) {
      return "refused";
    }

    return StopSubjects.resolve(subject, binding) == StopSubjects.Resolution.ACCEPTED
        ? "valid"
        : "refused";
  }

  /// The binding of the case's design: each element block with the members it writes, and each
  /// element kind of `kinds.txt` with the type and the presence of each member.
  private static ToolBinding binding(Path directory) throws IOException {
    var elements = new ArrayList<EditorResult.Element>();
    String name = null;
    String kind = null;
    var members = new LinkedHashMap<String, EditorResult.Value>();
    for (String line : Files.readAllLines(directory.resolve("design.ae"), StandardCharsets.UTF_8)) {
      Matcher block = BLOCK.matcher(line);
      Matcher member = MEMBER.matcher(line);
      if (block.matches()) {
        kind = block.group(1);
        name = block.group(2);
        members = new LinkedHashMap<>();
      } else if (member.matches()) {
        ReadResult value =
            CanonicalJson.readValue(member.group(2).getBytes(StandardCharsets.UTF_8));
        members.put(
            member.group(1),
            new EditorResult.Value(
                assertInstanceOf(ReadResult.Accepted.class, value).value(), AT, AT));
      } else if (line.equals("}")) {
        elements.add(
            new EditorResult.Element(
                name,
                kind,
                "fixture",
                AT,
                AT,
                AT,
                AT,
                Optional.empty(),
                Optional.empty(),
                members));
      }
    }

    return new ToolBinding(
        "binding",
        Optional.empty(),
        Map.of(),
        Map.of(),
        Optional.of(new EditorResult.Metadata(kinds(directory), Map.of(), List.of(), List.of())),
        new ToolBinding.Facts(
            elements, List.of(), Optional.empty(), Optional.empty(), Optional.empty()));
  }

  /// The element kinds of `kinds.txt` with their members' types and presences.
  private static List<EditorResult.Kind> kinds(Path directory) throws IOException {
    var kinds = new ArrayList<EditorResult.Kind>();
    String kind = null;
    var types = new LinkedHashMap<String, String>();
    Set<String> optional = new TreeSet<>();
    for (String line : Files.readAllLines(directory.resolve("kinds.txt"), StandardCharsets.UTF_8)) {
      String[] words = line.split(" ", -1);
      if (words[0].equals("member") && kind != null) {
        types.put(words[1], words[2]);
        if (words[3].equals("optional")) optional.add(words[1]);
        continue;
      }
      if (kind != null) kinds.add(kind(kind, types, optional));
      kind = words[0].equals("kind") ? words[1] : null;
      types = new LinkedHashMap<>();
      optional = new TreeSet<>();
    }
    if (kind != null) kinds.add(kind(kind, types, optional));
    return kinds;
  }

  private static EditorResult.Kind kind(
      String name, Map<String, String> types, Set<String> optional) {
    return new EditorResult.Kind(
        "fixture",
        name,
        types,
        List.of(),
        List.of(),
        Optional.empty(),
        optional,
        Map.of(),
        Map.of(),
        Optional.empty(),
        Map.of());
  }
}
