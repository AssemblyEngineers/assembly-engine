package org.assemblyengine.engine.language;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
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
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.language.explain.EditorQueries;
import org.assemblyengine.engine.language.explain.EditorTokenRanges;
import org.assemblyengine.engine.language.syntax.Canonical;
import org.assemblyengine.engine.language.syntax.Parser;
import org.assemblyengine.engine.language.syntax.Utf8;
import org.assemblyengine.engine.plan.core.TestBlocks;
import org.assemblyengine.engine.plan.element.ElementBlock;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/// Runs the design cases of the exact numbers fixtures through the engine: the syntax findings and
/// canonical form of every design file, the findings of binding against the kinds of a case, the
/// answers of the reads a lowerer makes, and what the editor offers. The registration cases are run
/// by the registry's test of the same fixtures.
///
/// A case with a `kernel` line holds a kernel block type, which the registry registers no kind for:
/// its design is read as `site.ae`, where a `site` block belongs, and only the findings of the
/// value types the case declares are compared, since a real `site` block has other members the case
/// does not.
class ExactNumbersConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "exact-numbers");
  private static final String SITE =
      "site test { language = 1 dimension = \"minecraft:overworld\" "
          + "bounds = { min = [0, 0, 0] max = [10, 10, 10] } uses = [\"fixture\"] }\n";
  private static final Pattern CALL = Pattern.compile("(\\w+)\\((\\w+)\\)(\\.\\w+\\(\\))?");

  @TestFactory
  Stream<DynamicTest> syntaxFindingsAndCanonicalFormOfEveryDesign() throws IOException {
    List<Path> cases = designCases();
    assertFalse(cases.isEmpty(), "the exact numbers fixtures hold no design case");

    return cases.stream()
        .map(directory -> dynamicTest(name(directory), () -> syntaxAndCanonicalForm(directory)));
  }

  @TestFactory
  Stream<DynamicTest> bindingOfEveryCaseWithKinds() throws IOException {
    return designCases().stream()
        .filter(directory -> Files.exists(directory.resolve("kinds.txt")))
        .map(directory -> dynamicTest(name(directory), () -> binding(directory)));
  }

  @TestFactory
  Stream<DynamicTest> readsOfEveryCaseThatHasThem() throws IOException {
    return designCases().stream()
        .filter(directory -> Files.exists(directory.resolve("reads.txt")))
        .map(directory -> dynamicTest(name(directory), () -> reads(directory)));
  }

  @TestFactory
  Stream<DynamicTest> theEditorOfEveryCaseThatHasQueries() throws IOException {
    return designCases().stream()
        .filter(directory -> Files.exists(directory.resolve("editor.txt")))
        .map(directory -> dynamicTest(name(directory), () -> editor(directory)));
  }

  @Test
  void theEngineRunsEveryKindOfFileTheCasesHold() throws IOException {
    var kinds = new java.util.TreeSet<String>();
    for (Path directory : designCases()) {
      for (String file :
          List.of("canonical.ae", "findings.txt", "kinds.txt", "reads.txt", "editor.txt")) {
        if (Files.exists(directory.resolve(file))) {
          kinds.add(file);
        }
      }
    }

    assertEquals(
        java.util.Set.of("canonical.ae", "findings.txt", "kinds.txt", "reads.txt", "editor.txt"),
        kinds);
  }

  private static List<Path> designCases() throws IOException {
    try (Stream<Path> entries = Files.list(FIXTURES)) {
      return entries
          .filter(Files::isDirectory)
          .filter(directory -> Files.exists(directory.resolve("design.ae")))
          .sorted()
          .toList();
    }
  }

  private static String name(Path directory) {
    return directory.getFileName().toString();
  }

  private static String text(Path directory, String file) throws IOException {
    return Files.readString(directory.resolve(file), StandardCharsets.UTF_8);
  }

  private static List<String> lines(Path directory, String file) throws IOException {
    return Files.exists(directory.resolve(file))
        ? Files.readAllLines(directory.resolve(file), StandardCharsets.UTF_8)
        : List.of();
  }

  // The syntax findings and the canonical form ------------------------------------------------

  private static void syntaxAndCanonicalForm(Path directory) throws IOException {
    String design = text(directory, "design.ae");
    List<String> expected =
        lines(directory, "findings.txt").stream()
            .filter(line -> line.startsWith("AE1001 ") || line.startsWith("AE1004 "))
            .toList();

    Outcome<CanonicalText> formatted =
        Formatter.format("design.ae", design.getBytes(StandardCharsets.UTF_8));
    if (!expected.isEmpty()) {
      var refused = assertInstanceOf(Outcome.Refused.class, formatted, formatted.toString());
      List<String> actual = new ArrayList<>();
      for (Object finding : refused.findings()) {
        actual.add(entry((Finding) finding));
      }
      assertEquals(expected, actual);
    }

    if (!Files.exists(directory.resolve("canonical.ae"))) {
      // The grammar refuses the file, and the refusal is all the case states.
      assertFalse(
          Parser.parse(source(design)) instanceof Parser.Result.Matched, "the grammar refuses it");
      assertFalse(expected.isEmpty());
      return;
    }

    String canonical = text(directory, "canonical.ae");
    var matched = assertInstanceOf(Parser.Result.Matched.class, Parser.parse(source(design)));
    assertEquals(canonical, Canonical.of(matched.tree()));

    // Canonical form is canonical form of itself.
    var again = assertInstanceOf(Parser.Result.Matched.class, Parser.parse(source(canonical)));
    assertEquals(canonical, Canonical.of(again.tree()));

    if (expected.isEmpty()) {
      var done = assertInstanceOf(Outcome.Done.class, formatted, formatted.toString());
      assertEquals(canonical, ((CanonicalText) done.value()).text());
    }
  }

  private static org.assemblyengine.engine.language.syntax.SourceText source(String text) {
    var decoded = Utf8.decode("design.ae", text.getBytes(StandardCharsets.UTF_8));
    return assertInstanceOf(Utf8.Decoded.Valid.class, decoded).source();
  }

  /// A finding as `findings.txt` writes it: code, cause, path, line and column.
  private static String entry(Finding finding) {
    var place = (Place.Position) finding.place();
    return finding.code().text()
        + " "
        + finding.cause().text()
        + " "
        + place.path()
        + " "
        + place.line()
        + ":"
        + place.column();
  }

  // The kinds ---------------------------------------------------------------------------------

  /// A member as `kinds.txt` writes it.
  private record Declared(String name, String type, boolean optional) {}

  /// The kinds of a case in the order written, each with its members. A `kernel` line is a kind
  /// too, since its members are what the case declares.
  private static Map<String, List<Declared>> declarations(Path directory) throws IOException {
    var kinds = new LinkedHashMap<String, List<Declared>>();
    String current = "";
    for (String line : lines(directory, "kinds.txt")) {
      List<String> fields = List.of(line.split(" "));
      switch (fields.getFirst()) {
        case "kind", "kernel" -> {
          current = fields.get(1);
          kinds.put(current, new ArrayList<>());
        }
        case "member" ->
            kinds
                .get(current)
                .add(new Declared(fields.get(1), fields.get(2), fields.get(3).equals("optional")));
        default -> {}
      }
    }

    return kinds;
  }

  private static boolean holdsKernelBlock(Path directory) throws IOException {
    return lines(directory, "kinds.txt").stream().anyMatch(line -> line.startsWith("kernel "));
  }

  private static Kinds kinds(Path directory) throws IOException {
    var kinds = new TreeMap<String, Map<String, Kinds.Declared>>();
    declarations(directory)
        .forEach((name, members) -> {
          var declared = new TreeMap<String, Kinds.Declared>();
          for (Declared member : members) {
            declared.put(
                member.name(),
                new Kinds.Declared(
                    Kinds.Type.valueOf(member.type()),
                    member.optional(),
                    List.of(),
                    List.of(),
                    false));
          }
          kinds.put(name, declared);
        });
    return TestSites.declaredKinds(Map.of("fixture", kinds), Map.of());
  }

  // Binding -----------------------------------------------------------------------------------

  private static Map<String, byte[]> files(Path directory) throws IOException {
    byte[] design = text(directory, "design.ae").getBytes(StandardCharsets.UTF_8);
    return holdsKernelBlock(directory)
        ? Map.of("site.ae", design)
        : Map.of("site.ae", SITE.getBytes(StandardCharsets.UTF_8), "design.ae", design);
  }

  private static void binding(Path directory) throws IOException {
    List<String> expected =
        lines(directory, "findings.txt").stream()
            .filter(line -> !line.startsWith("AE1001 ") && !line.startsWith("AE1004 "))
            .toList();
    boolean syntaxFinding = lines(directory, "findings.txt").size() > expected.size();
    if (syntaxFinding) {
      // A file with a syntax finding is not bound.
      return;
    }

    boolean kernel = holdsKernelBlock(directory);
    List<String> actual =
        TestSites.check(files(directory), kinds(directory)).stream()
            // A real site block holds members the case does not declare, which it lacks.
            .filter(finding -> !kernel || finding.code() == Code.VALUE)
            .map(finding -> entry(finding).replace(" site.ae ", " design.ae "))
            .toList();

    assertEquals(expected, actual);
  }

  // Reads -------------------------------------------------------------------------------------

  private static void reads(Path directory) throws IOException {
    var compiled = TestSites.compile(files(directory), kinds(directory));
    Site site = (Site) assertInstanceOf(Outcome.Done.class, compiled, compiled.toString()).value();
    Site.Extension extension = site.extensions().getFirst();

    var members = new ArrayList<Member>();
    for (Declared declared : declarations(directory).get(extension.kind())) {
      Member member = new Member(new Name(declared.name()), Member.Type.valueOf(declared.type()));
      members.add(declared.optional() ? Member.optional(member) : member);
    }

    var element = TestBlocks.ofRule(extension, members, Map.of());
    for (String line : lines(directory, "reads.txt")) {
      String call = line.substring(0, line.indexOf(" | "));
      String answer = line.substring(line.indexOf(" | ") + 3);
      assertEquals(answer, ask(element, call), line);
    }
  }

  /// What a call gives as `reads.txt` writes an answer: a `Rational` as `numerator/denominator`,
  /// any other value as its text, and a throw as the name of the exception.
  private static String ask(ElementBlock element, String call) {
    Matcher parts = CALL.matcher(call);
    assertTrue(parts.matches(), call);
    Name member = parts.group(2).equals("null") ? null : new Name(parts.group(2));
    try {
      Object value =
          switch (parts.group(1)) {
            case "number" -> element.number(member);
            case "has" -> element.has(member);
            case "integer" -> element.integer(member);
            case "box" -> element.box(member);
            case "resourceId" -> element.resourceId(member);
            case "positions" -> element.positions(member);
            case "dataFile" -> element.dataFile(member);
            default -> throw new AssertionError(call);
          };
      if (parts.group(3) != null) {
        Rational number = (Rational) value;
        value =
            switch (parts.group(3)) {
              case ".numerator()" -> number.numerator();
              case ".denominator()" -> number.denominator();
              case ".floor()" -> number.floor();
              case ".ceil()" -> number.ceil();
              case ".round()" -> number.round();
              default -> throw new AssertionError(call);
            };
      }

      return value instanceof Rational number
          ? number.numerator() + "/" + number.denominator()
          : String.valueOf(value);
    } catch (RuntimeException thrown) {
      return thrown.getClass().getSimpleName();
    }
  }

  // The editor --------------------------------------------------------------------------------

  private static void editor(Path directory) throws IOException {
    String design = text(directory, "design.ae");
    EditorResult result = result(directory, design);
    for (String line : lines(directory, "editor.txt")) {
      String query = line.substring(0, line.indexOf(" | "));
      String expected = line.substring(line.indexOf(" | ") + 3);
      List<String> words = List.of(query.split(" "));
      String actual =
          switch (words.getFirst()) {
            case "completion" -> members(directory, design);
            case "hover" -> hover(directory, design, words.get(1));
            case "range" -> range(result, design, words.get(1));
            default -> throw new AssertionError(line);
          };

      assertEquals(expected, actual, line);
    }
  }

  private static EditorResult result(Path directory, String design) throws IOException {
    var kinds = new ArrayList<EditorResult.Kind>();
    declarations(directory)
        .forEach((name, members) -> {
          var types = new LinkedHashMap<String, String>();
          var optional = new java.util.TreeSet<String>();
          for (Declared member : members) {
            types.put(member.name(), member.type());
            if (member.optional()) {
              optional.add(member.name());
            }
          }
          kinds.add(
              new EditorResult.Kind(
                  "fixture",
                  name,
                  types,
                  List.of(),
                  List.of(),
                  Optional.empty(),
                  optional,
                  Map.of(),
                  Map.of()));
        });

    var status =
        new EditorResult.Status(
            new EditorResult.Stored.Unselected(), new EditorResult.Stored.Unselected(), List.of());
    return new EditorResult(
        List.of(),
        Map.of(
            "site.ae", new EditorResult.Source(SITE.getBytes(StandardCharsets.UTF_8)),
            "design.ae", new EditorResult.Source(design.getBytes(StandardCharsets.UTF_8))),
        List.of(),
        Optional.empty(),
        Optional.of(new EditorResult.Metadata(kinds, Map.of(), List.of())),
        Optional.empty(),
        status);
  }

  /// The members the first block does not hold, as the editor offers them with the cursor on a
  /// blank line before the block's closing brace.
  private static String members(Path directory, String design) throws IOException {
    String edited = design.substring(0, design.lastIndexOf('}')) + "  \n}\n";
    var queries = new EditorQueries(result(directory, edited));
    int cursor = edited.lastIndexOf("  \n}") + 2;
    return queries.completion("design.ae", cursor).stream()
        .map(item -> item.label() + "/" + item.detail())
        .collect(Collectors.joining(" "));
  }

  /// A member's type and presence, as `editor.txt` writes them. The name is hovered where the block
  /// holds it, and a member the block leaves out is written at the end of the block first.
  private static String hover(Path directory, String design, String member) throws IOException {
    String edited =
        design.contains(member + " =")
            ? design
            : design.substring(0, design.lastIndexOf('}')) + "  " + member + " = 0\n}\n";
    var queries = new EditorQueries(result(directory, edited));
    var doc = queries.hover("design.ae", edited.indexOf(member + " =")).orElseThrow().doc();
    String title = doc.title();
    String type = title.substring(title.indexOf(": ") + 2, title.indexOf(" ("));
    String presence = title.contains("(optional)") ? "optional" : "required";
    return "type=" + type + " presence=" + presence;
  }

  /// The range of a diagnostic placed at a line and column: from the place to the end of the token
  /// that holds it.
  private static String range(EditorResult result, String design, String place) {
    int[] points = design.codePoints().toArray();
    int colon = place.indexOf(':');
    int offset =
        offsetOf(
            points,
            Integer.parseInt(place.substring(0, colon)),
            Integer.parseInt(place.substring(colon + 1)));
    var token = EditorTokenRanges.of(result, "design.ae").containing(offset).orElseThrow();
    int[] end = lineColumn(points, token.end());
    return place + "-" + end[0] + ":" + end[1];
  }

  private static int offsetOf(int[] points, int line, int column) {
    int offset = 0;
    for (int seen = 1; seen < line; offset++) {
      if (points[offset] == '\n') {
        seen++;
      }
    }

    return offset + column - 1;
  }

  private static int[] lineColumn(int[] points, int offset) {
    int line = 1;
    int start = 0;
    for (int i = 0; i < offset; i++) {
      if (points[i] == '\n') {
        line++;
        start = i + 1;
      }
    }

    return new int[] {line, offset - start + 1};
  }
}
