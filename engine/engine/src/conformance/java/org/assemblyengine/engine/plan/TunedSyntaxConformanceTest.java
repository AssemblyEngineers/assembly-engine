package org.assemblyengine.engine.plan;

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
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.FindingCatalog;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorQuery;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.Explanation;
import org.assemblyengine.engine.editor.MemberEdit;
import org.assemblyengine.engine.language.CanonicalText;
import org.assemblyengine.engine.language.Formatter;
import org.assemblyengine.engine.language.Kinds;
import org.assemblyengine.engine.language.MemberPrinter;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.language.TestSites;
import org.assemblyengine.engine.language.explain.EditorQueries;
import org.assemblyengine.engine.language.explain.Explainer;
import org.assemblyengine.engine.language.syntax.Canonical;
import org.assemblyengine.engine.language.syntax.Parser;
import org.assemblyengine.engine.language.syntax.SourceText;
import org.assemblyengine.engine.language.syntax.Utf8;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Runs the cases of `tuned-syntax` through the engine: the syntax finding or the canonical form of
/// each design file, in the formatter too and for the variant of its layout, the findings of
/// binding and the fixes the finding explanations offer, what print writes into the first block,
/// and what the editor's queries answer. Each case is run for every file it holds, against the
/// kinds of `base/kinds.txt`.
class TunedSyntaxConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "tuned-syntax");
  private static final String DESIGN = "design.ae";

  @TestFactory
  Stream<DynamicTest> syntaxAndCanonicalFormOfEveryDesign() throws IOException {
    return cases().stream()
        .map(directory -> dynamicTest(name(directory), () -> syntaxAndCanonicalForm(directory)));
  }

  @TestFactory
  Stream<DynamicTest> bindingAndFixesOfEveryCaseThatBinds() throws IOException {
    return cases().stream()
        .filter(directory -> Files.exists(directory.resolve("canonical.ae")))
        .filter(directory -> Files.exists(directory.resolve("findings.txt")))
        .map(directory -> dynamicTest(name(directory), () -> binding(directory)));
  }

  @TestFactory
  Stream<DynamicTest> printOfEveryCaseWithPrints() throws IOException {
    return withFile("print.txt").stream()
        .map(directory -> dynamicTest(name(directory), () -> print(directory)));
  }

  @TestFactory
  Stream<DynamicTest> editorAnswersOfEveryCaseWithQueries() throws IOException {
    return withFile("editor.txt").stream()
        .map(directory -> dynamicTest(name(directory), () -> editor(directory)));
  }

  // The cases ---------------------------------------------------------------------------------

  private static List<Path> cases() throws IOException {
    List<Path> cases;
    try (Stream<Path> entries = Files.list(FIXTURES)) {
      cases =
          entries
              .filter(Files::isDirectory)
              .filter(directory -> Files.exists(directory.resolve(DESIGN)))
              .sorted()
              .toList();
    }
    assertFalse(cases.isEmpty(), "the tuned syntax fixtures hold no design case");
    return cases;
  }

  private static List<Path> withFile(String file) throws IOException {
    var found =
        cases().stream().filter(directory -> Files.exists(directory.resolve(file))).toList();
    assertFalse(found.isEmpty(), "no tuned syntax case holds " + file);
    return found;
  }

  private static String name(Path directory) {
    return directory.getFileName().toString();
  }

  private static String text(Path directory, String file) throws IOException {
    return Files.readString(directory.resolve(file), StandardCharsets.UTF_8);
  }

  private static List<String> lines(Path directory, String file) throws IOException {
    return Files.readAllLines(directory.resolve(file), StandardCharsets.UTF_8);
  }

  private static SourceText source(String text) {
    var decoded = Utf8.decode(DESIGN, text.getBytes(StandardCharsets.UTF_8));
    return assertInstanceOf(Utf8.Decoded.Valid.class, decoded).source();
  }

  // The syntax and canonical form -------------------------------------------------------------

  private static void syntaxAndCanonicalForm(Path directory) throws IOException {
    String design = text(directory, DESIGN);
    SourceText source = source(design);
    Parser.Result parsed = Parser.parse(source);

    if (!Files.exists(directory.resolve("canonical.ae"))) {
      var failed = assertInstanceOf(Parser.Result.Failed.class, parsed);
      String cause = failed.offset() == source.length() ? "unexpected_end" : "unexpected_character";
      SourceText.LineColumn at = source.lineColumn(failed.offset());
      assertEquals(
          lines(directory, "findings.txt"),
          List.of("AE1001 " + cause + " design.ae " + at.line() + ":" + at.column()));
      return;
    }

    String canonical = text(directory, "canonical.ae");
    var matched = assertInstanceOf(Parser.Result.Matched.class, parsed);
    assertEquals(canonical, Canonical.of(matched.tree()));
    assertEquals(canonical, formatted(design));
    assertEquals(canonical, formatted(canonical), "canonical form is its own canonical form");
    if (Files.exists(directory.resolve("variant.ae"))) {
      assertEquals(canonical, formatted(text(directory, "variant.ae")));
    }
  }

  private static String formatted(String design) {
    Outcome<CanonicalText> formatted =
        Formatter.format(DESIGN, design.getBytes(StandardCharsets.UTF_8));
    var done = assertInstanceOf(Outcome.Done.class, formatted, formatted.toString());
    return ((CanonicalText) done.value()).text();
  }

  // The kinds ---------------------------------------------------------------------------------

  /// A member or field of `base/kinds.txt` as `name type presence [words]` writes it.
  private record Declared(List<String> fields, List<Declared> nested) {
    String name() {
      return fields.get(0);
    }

    Kinds.Type type() {
      return fields.get(1).equals("SOLVED")
          ? Kinds.Type.DATA_FILE
          : Kinds.Type.valueOf(fields.get(1));
    }

    boolean solved() {
      return fields.get(1).equals("SOLVED");
    }

    boolean optional() {
      return fields.get(2).equals("optional");
    }

    List<String> words() {
      return fields.subList(3, fields.size());
    }

    Kinds.Declared declared() {
      return new Kinds.Declared(
          type(),
          optional(),
          words(),
          nested.stream()
              .map(field ->
                  new Kinds.Field(field.name(), field.type(), field.optional(), field.words()))
              .toList(),
          solved());
    }
  }

  /// A kind or a settings group of `base/kinds.txt` with the members its lines gave.
  private record Block(
      String component, String name, boolean group, boolean part, List<Declared> members) {}

  /// The kinds of every component `base/kinds.txt` writes, and its settings groups. A part kind
  /// holds `on` and `slot` before its members.
  private static Kinds kinds() throws IOException {
    var blocks = new ArrayList<Block>();
    var components = new LinkedHashMap<String, Map<String, Map<String, Kinds.Declared>>>();
    String component = null;
    for (String line :
        Files.readAllLines(FIXTURES.resolve("base/kinds.txt"), StandardCharsets.UTF_8)) {
      List<String> fields = List.of(line.split(" "));
      switch (fields.getFirst()) {
        case "component" -> {
          component = fields.get(1);
          components.put(component, new LinkedHashMap<>());
        }
        case "kind" ->
            blocks.add(
                new Block(component, fields.get(1), false, fields.size() > 2, new ArrayList<>()));
        case "group" ->
            blocks.add(new Block(component, fields.get(1), true, false, new ArrayList<>()));
        case "member" ->
            blocks
                .getLast()
                .members()
                .add(new Declared(fields.subList(1, fields.size()), new ArrayList<>()));
        case "field" ->
            blocks.getLast().members().stream()
                .filter(member -> member.name().equals(fields.get(1)))
                .findFirst()
                .orElseThrow()
                .nested()
                .add(new Declared(fields.subList(2, fields.size()), List.of()));
        default -> throw new AssertionError(line);
      }
    }

    var groups = new LinkedHashMap<String, Kinds.Group>();
    for (Block block : blocks) {
      var members = new LinkedHashMap<String, Kinds.Declared>();
      if (block.part()) {
        members.put("on", Kinds.Declared.required(Kinds.Type.ELEMENT));
        members.put("slot", Kinds.Declared.required(Kinds.Type.SLOT));
      }
      block.members().forEach(member -> members.put(member.name(), member.declared()));
      if (block.group()) {
        groups.put(block.component(), new Kinds.Group(block.name(), members));
      } else {
        components.get(block.component()).put(block.name(), members);
      }
    }
    return new Kinds(components, Map.of(), Map.of(), groups);
  }

  // Binding -----------------------------------------------------------------------------------

  /// The site file a case binds with: its own, or one that uses every component of the kinds.
  private static byte[] siteFile(Path directory, Kinds kinds) throws IOException {
    if (Files.exists(directory.resolve("site.ae"))) {
      return Files.readAllBytes(directory.resolve("site.ae"));
    }
    String uses =
        kinds.components().keySet().stream()
            .map(component -> "\"" + component + "\"")
            .collect(Collectors.joining(", "));
    return ("site s { language = 1 dimension = \"minecraft:overworld\" "
            + "bounds = { min = [0, 0, 0] max = [9, 9, 9] } uses = ["
            + uses
            + "] }\n")
        .getBytes(StandardCharsets.UTF_8);
  }

  private static Map<String, byte[]> files(Path directory, Kinds kinds) throws IOException {
    var files = new TreeMap<String, byte[]>();
    files.put("site.ae", siteFile(directory, kinds));
    files.put(DESIGN, Files.readAllBytes(directory.resolve(DESIGN)));
    return files;
  }

  private static void binding(Path directory) throws IOException {
    Kinds kinds = kinds();
    Map<String, byte[]> files = files(directory, kinds);
    List<Finding> findings = TestSites.check(files, kinds);

    assertEquals(
        lines(directory, "findings.txt"),
        findings.stream().map(TunedSyntaxConformanceTest::entry).toList());
    if (Files.exists(directory.resolve("fixes.txt"))) {
      assertEquals(lines(directory, "fixes.txt"), fixes(findings, files, kinds));
    }
  }

  /// A finding as `findings.txt` writes it: code, cause, path, line and column, and for `AE2003`
  /// the member.
  private static String entry(Finding finding) {
    var place = (Place.Position) finding.place();
    String member =
        finding instanceof Finding.Named named && finding.code() == Code.MEMBER
            ? " " + named.name()
            : "";
    return finding.code().text()
        + " "
        + finding.cause().text()
        + " "
        + place.path()
        + " "
        + place.line()
        + ":"
        + place.column()
        + member;
  }

  /// The first fix of each finding that has one, as `fixes.txt` writes it, with the text its one
  /// edit puts where the finding's token is.
  private static List<String> fixes(
      List<Finding> findings, Map<String, byte[]> files, Kinds kinds) {
    var sources = new LinkedHashMap<String, EditorResult.Source>();
    files.forEach((path, bytes) -> sources.put(path, new EditorResult.Source(bytes)));
    var explainer = new Explainer(editor(sources, kinds));

    var lines = new ArrayList<String>();
    for (Finding finding : findings) {
      var place = (Place.Position) finding.place();
      for (var fix : explainer.explain(finding).fixes()) {
        if (FindingCatalog.fix(finding.code(), finding.cause())
            .filter(listed -> listed.title().equals(fix.title()))
            .isPresent()) {
          range(place, fix, files);
          lines.add(
              place.line()
                  + ":"
                  + place.column()
                  + " | "
                  + fix.title()
                  + " | "
                  + fix.effect()
                  + " | "
                  + fix.edits().getFirst().text());
        }
      }
    }
    return lines;
  }

  /// Checks that the one edit of a fix replaces exactly the token at the finding's place: the word
  /// that the quotes go around, or the string, quotes included, that they come off.
  private static void range(Place.Position place, Explanation.Fix fix, Map<String, byte[]> files) {
    Explanation.Edit edit = fix.edits().getFirst();
    String text = new String(files.get(place.path()), StandardCharsets.UTF_8);
    int start = 0;
    for (int line = 1; line < place.line(); line++) {
      start = text.indexOf('\n', start) + 1;
    }
    start = text.offsetByCodePoints(start, place.column() - 1);
    int from = text.codePointCount(0, start);

    int replaced = edit.text().codePointCount(0, edit.text().length());
    int quoted = fix.title().equals("Add quotes") ? replaced - 2 : replaced + 2;
    assertEquals(place.path(), edit.range().path(), fix.title());
    assertEquals(from, edit.range().start(), fix.title());
    assertEquals(from + quoted, edit.range().end(), fix.title());
  }

  private static EditorQueries queries(Map<String, EditorResult.Source> sources, Kinds kinds) {
    return new EditorQueries(editor(sources, kinds));
  }

  private static EditorResult editor(Map<String, EditorResult.Source> sources, Kinds kinds) {
    return new EditorResult(
        List.of(),
        sources,
        List.of(),
        Optional.empty(),
        Optional.of(EditorProjection.metadata(kinds)),
        Optional.empty(),
        new EditorResult.Status(
            new EditorResult.Stored.Unselected(), new EditorResult.Stored.Unselected(), List.of()));
  }

  // Print -------------------------------------------------------------------------------------

  /// Prints each line of `print.txt` into the first block and holds the text of the member's value
  /// to the line.
  private static void print(Path directory) throws IOException {
    Kinds kinds = kinds();
    String design = text(directory, DESIGN);
    EditorResult.Metadata metadata = EditorProjection.metadata(kinds);
    Site site = compiled(directory, kinds);
    String kind = site.extensions().getFirst().kind();
    EditorResult.Kind declared =
        metadata.kinds().stream()
            .filter(candidate -> candidate.name().equals(kind))
            .findFirst()
            .orElseThrow();
    var members = new LinkedHashMap<String, MemberEdit.Declaration>();
    declared
        .members()
        .forEach((member, type) ->
            members.put(
                member,
                new MemberEdit.Declaration(
                    type,
                    declared.optional().contains(member),
                    declared.choices().getOrDefault(member, List.of()),
                    declared.fields().getOrDefault(member, List.of()))));

    for (String line : lines(directory, "print.txt")) {
      int bar = line.indexOf(" | ");
      String request = line.substring(0, bar);
      int space = request.indexOf(' ');
      String member = request.substring(0, space);
      JsonValue value = json(request.substring(space + 1));
      String expected = assertInstanceOf(JsonString.class, json(line.substring(bar + 3))).value();

      MemberEdit edit =
          MemberPrinter.edit(
              DESIGN,
              design.getBytes(StandardCharsets.UTF_8),
              new Place.Position(DESIGN, 1, 1),
              members,
              member,
              value,
              List.of(),
              Map.of(),
              Map.of());

      var edited = assertInstanceOf(MemberEdit.Edited.class, edit, line);
      assertEquals(expected, edited.text().orElseThrow(), line);
    }
  }

  private static JsonValue json(String text) {
    ReadResult read = CanonicalJson.readValue(text.getBytes(StandardCharsets.UTF_8));
    return assertInstanceOf(ReadResult.Accepted.class, read, text).value();
  }

  private static Site compiled(Path directory, Kinds kinds) throws IOException {
    Outcome<Site> compiled = TestSites.compile(files(directory, kinds), kinds);
    return (Site) assertInstanceOf(Outcome.Done.class, compiled, compiled.toString()).value();
  }

  // The editor --------------------------------------------------------------------------------

  private static void editor(Path directory) throws IOException {
    Kinds kinds = kinds();
    String design = text(directory, DESIGN);
    Site site = compiled(directory, kinds);
    byte[] siteFile = siteFile(directory, kinds);

    for (String line : lines(directory, "editor.txt")) {
      int bar = line.indexOf(" | ");
      String query = line.substring(0, bar);
      String expected = line.substring(bar + 3);

      assertEquals(expected, ask(query, design, siteFile, kinds, site), line);
    }
  }

  private static String ask(String query, String design, byte[] siteFile, Kinds kinds, Site site) {
    List<String> words = List.of(query.split(" "));
    var queries = queries(sources(siteFile, design), kinds);
    return switch (words.getFirst()) {
      case "value" -> value(site, words.get(1));
      case "completion" -> completion(queries, offset(design, words.get(1)));
      case "empty" -> {
        // The word that starts at the place is taken away, so that nothing is typed after the `= `.
        int start = offset(design, words.get(1));
        int end = start;
        while (end < design.length() && isWordCharacter(design.charAt(end))) {
          end++;
        }
        String emptied = design.substring(0, start) + design.substring(end);
        yield completion(queries(sources(siteFile, emptied), kinds), start);
      }
      case "definition" -> {
        var ranges = queries.definition(DESIGN, offset(design, words.get(1)));
        yield ranges.stream()
            .map(range -> place(design, range.start()) + "-" + place(design, range.end()))
            .collect(Collectors.joining(" "));
      }
      case "references" -> {
        int declaration = design.indexOf(" " + words.get(1) + " {") + 1;
        String places =
            queries.references(DESIGN, declaration, EditorQuery.Declaration.OMIT).stream()
                .map(range -> place(design, range.start()))
                .collect(Collectors.joining(" "));
        yield places.isEmpty() ? "-" : places;
      }
      case "hover" -> {
        var hover = queries.hover(DESIGN, offset(design, words.get(1))).orElseThrow();
        yield hover.doc().title()
            + " "
            + place(design, hover.range().start())
            + "-"
            + place(design, hover.range().end());
      }
      default -> throw new AssertionError(query);
    };
  }

  private static Map<String, EditorResult.Source> sources(byte[] siteFile, String design) {
    return Map.of(
        "site.ae",
        new EditorResult.Source(siteFile),
        DESIGN,
        new EditorResult.Source(design.getBytes(StandardCharsets.UTF_8)));
  }

  private static boolean isWordCharacter(char c) {
    return Character.isLowerCase(c) || Character.isDigit(c) || c == '_';
  }

  /// The value of the first block's member as a word or a string in JSON.
  private static String value(Site site, String member) {
    var value = site.extensions().getFirst().members().get(member);
    String text;
    if (value instanceof Site.MemberValue.ChoiceValue choice) {
      text = choice.word();
    } else {
      text = assertInstanceOf(Site.MemberValue.ElementValue.class, value).name();
    }
    return "\"" + text + "\"";
  }

  private static String completion(EditorQueries queries, int offset) {
    return queries.completion(DESIGN, offset).stream()
        .map(item -> item.label() + "/" + kind(item.kind()) + "/" + item.detail())
        .collect(Collectors.joining(" "));
  }

  private static int kind(EditorQuery.CompletionKind kind) {
    if (kind == EditorQuery.CompletionKind.ELEMENT) {
      return 18;
    }
    assertEquals(EditorQuery.CompletionKind.CHOICE, kind);
    return 20;
  }

  /// The offset of a place written `line:column`, counted in code points from `1:1`.
  private static int offset(String design, String place) {
    int colon = place.indexOf(':');
    int line = Integer.parseInt(place.substring(0, colon));
    int offset = 0;
    for (int seen = 1; seen < line; seen++) {
      offset = design.indexOf('\n', offset) + 1;
    }
    return offset + Integer.parseInt(place.substring(colon + 1)) - 1;
  }

  private static String place(String design, int offset) {
    int line = (int) design.substring(0, offset).chars().filter(c -> c == '\n').count() + 1;
    return line + ":" + (offset - (design.lastIndexOf('\n', offset - 1) + 1) + 1);
  }
}
