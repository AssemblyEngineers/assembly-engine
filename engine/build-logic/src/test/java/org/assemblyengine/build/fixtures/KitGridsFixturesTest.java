package org.assemblyengine.build.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.assemblyengine.build.reference.Language;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/// Holds the kit grid fixtures to the rules their README gives, with a reader and a painter that
/// are not the engine's.
class KitGridsFixturesTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Path REPOSITORY =
      Path.of(System.getProperty("assembly.engineDir")).getParent();
  private static final Path CASES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "kit-grids");
  private static final Pattern ROW =
      Pattern.compile("(?m)^\\| `([a-z0-9-]+)`[^|]*\\| (`R-GRID-.*?) \\|");
  private static final Pattern REQUIREMENT = Pattern.compile("R-GRID-\\d+");
  // A finding's range ends where its token does: a string, a word, or else one character.
  private static final Pattern TOKEN = Pattern.compile("\"[^\"\\r\\n]*\"?|[a-z0-9_]+\"?|.|");

  @Test
  void theSharedHeightQueryAndResultMeetTheirContracts() throws IOException {
    var directory = CASES.resolveSibling("surface-heights");
    var request = JSON.readTree(Files.readString(directory.resolve("request.json")));
    var result = JSON.readTree(Files.readString(directory.resolve("result.json")));
    assertValid("serve-kit-heights-params.schema.json", request);
    assertValid("serve-kit-heights.schema.json", result);
    assertValid("kit.schema.json", result.path("kit"));
    var preview = (ObjectNode) result.deepCopy();
    preview.putNull("answer");
    preview.putNull("registry");
    preview.putArray("surfaces");
    assertValid("serve-kit-heights.schema.json", preview);
  }

  @ParameterizedTest
  @MethodSource("cases")
  void aReadCaseHoldsWhatItsTextReadsAs(String name) throws IOException {
    Path directory = CASES.resolve(name);
    Path read = directory.resolve("read.json");
    assertTrue(
        Files.exists(read)
            || Files.exists(directory.resolve("paint.json"))
            || Files.exists(directory.resolve("section.json")),
        "a request to answer");
    if (!Files.exists(read)) return;

    JsonNode result = JSON.readTree(Files.readString(read));
    assertValid("serve-kit.schema.json", result);
    Language.Reading reading = reading(directory);
    List<String> expected = KitSyntax.findings(reading);
    if (expected.isEmpty()) {
      expected = KitReference.findings(reading.source(), Optional.empty(), Optional.empty());
    }

    var listed = new ArrayList<String>();
    for (JsonNode finding : result.path("findings")) {
      listed.add(line(reading.source().text(), finding, utf16(directory)));
    }
    assertEquals(expected, listed, "findings");
    if (expected.isEmpty()) {
      // Canonical text, since the model holds its integers in another node type than a file read.
      assertEquals(
          ServeValues.canonical(KitModel.of(reading.source())),
          ServeValues.canonical(result.path("kit")),
          "kit");
      assertValid("kit.schema.json", result.path("kit"));
    } else {
      assertTrue(result.path("kit").isNull(), "no kit for a text with a finding");
    }
  }

  @ParameterizedTest
  @MethodSource("cases")
  void aPaintCaseHoldsWhatItsPaintAnswers(String name) throws IOException {
    Path directory = CASES.resolve(name);
    Path request = directory.resolve("paint.json");
    Path edits = directory.resolve("edits.json");
    Path error = directory.resolve("error.json");
    Path painted = directory.resolve("painted.aekit");
    assertEquals(Files.exists(edits), Files.exists(painted), "a painted text goes with edits");
    if (!Files.exists(request)) {
      assertFalse(Files.exists(edits), "an answer with no request");
      assertTrue(
          !Files.exists(error) || Files.exists(directory.resolve("section.json")),
          "an answer with no request");
      return;
    }
    assertTrue(Files.exists(edits) != Files.exists(error), "one of the two answers");

    Language.Reading reading = reading(directory);
    JsonNode sections = JSON.readTree(Files.readString(request));
    KitPaintReference.Answer answer = KitPaintReference.paint(reading, sections);
    if (answer instanceof KitPaintReference.Refused refused) {
      assertEquals(JSON.readTree(Files.readString(error)), refused.error());
      return;
    }

    var expected = (KitPaintReference.Painted) answer;
    int[] text = reading.source().text();
    ObjectNode params = JSON.createObjectNode().put("text", new String(text, 0, text.length));
    params.set("sections", sections);
    assertValid("serve-paint-params.schema.json", params);

    JsonNode written = JSON.readTree(Files.readString(edits));
    assertValid("serve-paint.schema.json", JSON.createObjectNode().set("edits", written));
    ArrayNode changes = JSON.createArrayNode();
    for (KitPaintReference.Change change : expected.edits()) {
      ObjectNode edit = changes.addObject();
      ObjectNode range = edit.putObject("range");
      range.set("start", position(text, change.start(), utf16(directory)));
      range.set("end", position(text, change.end(), utf16(directory)));
      edit.put("newText", change.newText());
    }
    assertEquals(changes, written, "edits");

    String result = KitPaintReference.apply(text, expected.edits());
    assertEquals(Files.readString(painted), result, "painted text");
    Language.Reading again = language().read("kit.aekit", result.getBytes(StandardCharsets.UTF_8));
    assertTrue(KitPaintReference.readable(again), "the painted text has no finding");
    assertEquals(expected.kit(), KitModel.of(again.source()), "the painted kit");
  }

  @ParameterizedTest
  @MethodSource("cases")
  void aSectionCaseHoldsWhatItsSectionAnswers(String name) throws IOException {
    Path directory = CASES.resolve(name);
    Path request = directory.resolve("section.json");
    Path rows = directory.resolve("rows.json");
    Path registry = directory.resolve("registry.json");
    Path families = directory.resolve("families.json");
    assertEquals(Files.exists(registry), Files.exists(families), "families go with a dump");
    if (!Files.exists(request)) {
      assertFalse(Files.exists(rows) || Files.exists(registry), "an answer with no request");
      return;
    }
    Path error = directory.resolve("error.json");
    assertTrue(Files.exists(rows) != Files.exists(error), "one of the two answers");

    Optional<List<JsonNode>> dump =
        Files.exists(registry)
            ? Optional.of(
                List.of(
                    JSON.readTree(Files.readString(registry)),
                    JSON.readTree(Files.readString(families))))
            : Optional.empty();
    Language.Reading reading = reading(directory);
    JsonNode params = JSON.readTree(Files.readString(request));
    KitSectionReference.Answer answer = KitSectionReference.answer(reading, params, dump);
    int[] text = reading.source().text();
    var sent = (ObjectNode) params.deepCopy();
    sent.put("text", new String(text, 0, text.length));
    if (answer instanceof KitSectionReference.Refused refused) {
      assertEquals(JSON.readTree(Files.readString(error)), refused.error());
      return;
    }

    assertValid("serve-section-params.schema.json", sent);
    JsonNode written = JSON.readTree(Files.readString(rows));
    ObjectNode result = JSON.createObjectNode().put("snapshot", dump.isPresent() ? "a" : null);
    result.set("rows", written);
    assertValid("serve-section.schema.json", result);
    // Canonical text, since the model's numbers and a file's are held in other node types.
    assertEquals(
        ServeValues.canonical(((KitSectionReference.Shown) answer).rows()),
        ServeValues.canonical(written));
  }

  @Test
  void theReadmeListsEachCaseWithTheRequirementsItCites() throws IOException {
    var listed = new TreeMap<String, TreeSet<String>>();
    ROW.matcher(Files.readString(CASES.resolve("README.md"), StandardCharsets.UTF_8))
        .results()
        .forEach(row -> listed.put(row.group(1), requirements(row.group(2))));

    var covered = new TreeSet<String>();
    for (String name : cases().toList()) {
      // A row names its case and those that start with its name, the longest name winning.
      String row =
          listed.descendingKeySet().stream()
              .filter(key -> matches(key, name))
              .max((a, b) -> Integer.compare(a.length(), b.length()))
              .orElseThrow(() -> new AssertionError("no row for " + name));
      String cited = Files.readString(CASES.resolve(name).resolve("case.txt"));
      assertEquals(listed.get(row), requirements(cited), name);
      covered.add(row);
    }
    assertEquals(listed.keySet(), covered, "every row has a case");
  }

  static Stream<String> cases() throws IOException {
    try (Stream<Path> entries = Files.list(CASES)) {
      return entries
          .filter(Files::isDirectory)
          .map(directory -> directory.getFileName().toString())
          .sorted()
          .toList()
          .stream();
    }
  }

  private static boolean matches(String row, String name) {
    return row.endsWith("-")
        ? name.startsWith(row)
        : name.equals(row) || name.startsWith(row + "-");
  }

  private static TreeSet<String> requirements(String text) {
    var found = new TreeSet<String>();
    REQUIREMENT.matcher(text).results().forEach(match -> found.add(match.group()));
    return found;
  }

  private static boolean utf16(Path directory) throws IOException {
    return Files.readString(directory.resolve("case.txt")).contains("UTF-16");
  }

  private static Language language() throws IOException {
    return LspFixtures.language(REPOSITORY);
  }

  private static Language.Reading reading(Path directory) throws IOException {
    return language().read("kit.aekit", Files.readAllBytes(directory.resolve("kit.aekit")));
  }

  // A finding of a result as a line of `findings.txt`, once its range is that of its token and it
  // has a message. The message itself is the engine's explanation, which no rule here gives.
  private static String line(int[] text, JsonNode finding, boolean utf16) {
    assertFalse(finding.path("message").asString().isEmpty(), "message");
    JsonNode start = finding.path("range").path("start");
    int from = index(text, start, utf16);
    String rest = new String(text, from, text.length - from);
    Matcher token = TOKEN.matcher(rest);
    assertTrue(token.lookingAt());
    String spelled = rest.startsWith("\n") ? "" : token.group();
    int to = from + spelled.codePointCount(0, spelled.length());
    assertEquals(position(text, to, utf16), finding.path("range").path("end"), "range end");

    var parts = new ArrayList<String>();
    parts.add(finding.path("code").asString());
    parts.add(finding.path("cause").asString());
    parts.add("kit.aekit");
    int[] place = Language.place(text, from);
    parts.add(place[0] + ":" + place[1]);
    if (!finding.path("name").isNull()) {
      parts.add(finding.path("name").asString());
    }
    return String.join(" ", parts);
  }

  // The position of a code point index, with lines ended as LSP ends them.
  private static ObjectNode position(int[] text, int index, boolean utf16) {
    int line = 0;
    int start = 0;
    for (int i = 0; i < index; i++) {
      if (text[i] == '\n' || text[i] == '\r' && (i + 1 == text.length || text[i + 1] != '\n')) {
        line++;
        start = i + 1;
      }
    }
    int character = utf16 ? new String(text, start, index - start).length() : index - start;
    return JSON.createObjectNode().put("line", line).put("character", character);
  }

  private static int index(int[] text, JsonNode position, boolean utf16) {
    for (int index = 0; index <= text.length; index++) {
      if (position(text, index, utf16).equals(position)) return index;
    }
    throw new AssertionError("no character at " + position);
  }

  private static void assertValid(String schema, JsonNode value) throws IOException {
    var reading = ContractSchemas.load(REPOSITORY, schema);
    assertEquals(List.of(), reading.findings());
    assertEquals(
        List.of(), List.copyOf(reading.loaded().orElseThrow().schema().validate(value)), schema);
  }
}
