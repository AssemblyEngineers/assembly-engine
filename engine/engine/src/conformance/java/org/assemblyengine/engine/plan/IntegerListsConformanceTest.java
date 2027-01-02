package org.assemblyengine.engine.plan;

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
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorQuery;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.MemberEdit;
import org.assemblyengine.engine.language.CanonicalText;
import org.assemblyengine.engine.language.Formatter;
import org.assemblyengine.engine.language.MemberPrinter;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.language.SiteCheck;
import org.assemblyengine.engine.language.TestSites;
import org.assemblyengine.engine.language.explain.EditorQueries;
import org.assemblyengine.engine.plan.core.Conditions;
import org.assemblyengine.engine.plan.element.Digests;
import org.assemblyengine.engine.plan.element.ElementBlock;
import org.assemblyengine.engine.plan.element.ElementData;
import org.assemblyengine.engine.plan.element.GroupSettings;
import org.assemblyengine.engine.plan.element.ReadLog;
import org.assemblyengine.engine.plan.element.SettingRefusals;
import org.assemblyengine.engine.registry.IntegerListsKinds;
import org.assemblyengine.engine.registry.Loaded;
import org.assemblyengine.engine.registry.Lowers;
import org.assemblyengine.engine.registry.Registration;
import org.assemblyengine.engine.registry.TestGuards;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.SettingsDeclaration;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/// Runs the design cases of the integer lists fixtures through the engine: the syntax findings and
/// canonical form of each design, the findings of binding it against the kinds of its case, the
/// reads a lowerer makes through the guarded view, what the editor offers, the values and the
/// presentation `ae serve` gives, the typed value of a solver's context and what the printer writes
/// for a JSON value. The registration cases are run by the registry's test of the same fixtures,
/// and the stop rows by the command line's.
class IntegerListsConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "integer-lists");
  private static final String COMPONENT = "fixture";
  private static final String SITE =
      "site test { language = 1 dimension = \"minecraft:overworld\" "
          + "bounds = { min = [0, 0, 0] max = [10, 10, 10] } uses = [\"fixture\"] }\n";
  private static final Pattern CALL =
      Pattern.compile("(\\w+)\\((\\w+)(?:, (\\d+))?\\)(?:\\.(\\w+)\\(\\))?");
  private static final Pattern BLOCK = Pattern.compile("^(\\w+) (\\w+) \\{", Pattern.MULTILINE);

  @TestFactory
  Stream<DynamicTest> everyDesignCase() throws IOException {
    List<Path> cases = designCases();
    assertFalse(cases.isEmpty(), "the integer lists fixtures hold no design case");

    return cases.stream()
        .map(directory -> dynamicTest(directory.getFileName().toString(), () -> run(directory)));
  }

  @Test
  void aPrintsValueSitsTwoLevelsBelowTheFrameForTheDepthLimitAndARepeatedKeyIsUnreadable()
      throws IOException {
    Path directory = FIXTURES.resolve("serve-values");
    String design = text(directory, "design.ae");
    List<IntegerListsKinds.Declaration> declarations = IntegerListsKinds.read(directory);

    // A value nested 510 deep fits in a frame that nests 512, and one 511 deep does not.
    assertEquals("invalid", outcome(design, declarations, "a", "radius", nested(510)));
    assertEquals("unreadable", outcome(design, declarations, "a", "radius", nested(511)));
    assertEquals("invalid", outcome(design, declarations, "a", "radius", "{\"k\":1}"));
    assertEquals("unreadable", outcome(design, declarations, "a", "radius", "{\"k\":1,\"k\":2}"));
  }

  private static String nested(int depth) {
    return "[".repeat(depth) + "]".repeat(depth);
  }

  @Test
  void theEngineRunsEveryKindOfFileTheDesignCasesHold() throws IOException {
    var held = new TreeSet<String>();
    for (Path directory : designCases()) {
      try (Stream<Path> files = Files.list(directory)) {
        files.map(file -> file.getFileName().toString()).forEach(held::add);
      }
    }

    // The stop rows are the command line's to run.
    held.remove("stops.txt");
    assertEquals(
        new TreeSet<>(
            Set.of(
                "canonical.ae",
                "case.txt",
                "design.ae",
                "editor.txt",
                "findings.txt",
                "kinds.txt",
                "presentation.json",
                "print.txt",
                "reads.txt",
                "values.json")),
        held);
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

  private static void run(Path directory) throws Exception {
    String design = text(directory, "design.ae");
    Map<String, byte[]> files =
        Map.of(
            "site.ae", SITE.getBytes(StandardCharsets.UTF_8),
            "design.ae", design.getBytes(StandardCharsets.UTF_8));
    List<IntegerListsKinds.Declaration> declarations = IntegerListsKinds.read(directory);
    Loaded loaded = load(declarations);

    List<String> findings = lines(directory, "findings.txt");
    List<String> syntax = findings.stream().filter(line -> line.startsWith("AE1")).toList();
    if (!syntax.isEmpty()) {
      // A file the syntax stage refuses gets no binding, and its findings are all it states.
      assertEquals(syntax, findings);
      Outcome<CanonicalText> formatted =
          Formatter.format("design.ae", design.getBytes(StandardCharsets.UTF_8));
      var refused = assertInstanceOf(Outcome.Refused.class, formatted, formatted.toString());
      List<String> actual = new ArrayList<>();
      for (Object finding : refused.findings()) {
        actual.add(entry((Finding) finding));
      }
      assertEquals(syntax, actual);
      return;
    }

    List<String> bound =
        TestSites.check(files, loaded.kinds()).stream()
            .map(IntegerListsConformanceTest::entry)
            .toList();
    assertEquals(findings, bound);
    if (!bound.isEmpty()) {
      return;
    }

    assertEquals(text(directory, "canonical.ae"), canonical(design));
    Outcome<Site> compiled = TestSites.compile(files, loaded.kinds());
    Site site = (Site) assertInstanceOf(Outcome.Done.class, compiled, compiled.toString()).value();
    EditorResult.Metadata metadata = EditorProjection.metadata(loaded, List.of());

    if (Files.exists(directory.resolve("reads.txt"))) reads(directory, site, declarations);
    if (Files.exists(directory.resolve("editor.txt"))) editor(directory, design, metadata);
    if (Files.exists(directory.resolve("values.json"))) values(directory, files, loaded, metadata);
    if (Files.exists(directory.resolve("presentation.json"))) presentation(directory, metadata);
    if (Files.exists(directory.resolve("print.txt"))) print(directory, design, declarations);
  }

  // The kinds ---------------------------------------------------------------------------------

  /// The element kinds and the group of settings of a case, as the registry loads them for the
  /// component `fixture`.
  private static Loaded load(List<IntegerListsKinds.Declaration> declarations) {
    var registrations = new ArrayList<Registration>();
    var settings = new TreeMap<String, SettingsDeclaration>();
    for (IntegerListsKinds.Declaration declaration : declarations) {
      switch (declaration.role()) {
        case KIND ->
            registrations.add(
                new Registration(
                    declaration.name(),
                    COMPONENT,
                    declaration.members(),
                    declaration.features(),
                    List.of(),
                    new Lowers.Forms(_ -> List.of()),
                    new TreeMap<>(),
                    declaration.presentation()));
        case GROUP -> settings.put(COMPONENT, declaration.group());
        case PART -> throw new AssertionError("a design case declares no part kind");
      }
    }

    return new Loaded(
        registrations,
        List.of(COMPONENT),
        List.of(),
        Conditions.NONE,
        List.of(),
        List.of(),
        Map.of(),
        settings,
        Map.of(),
        Optional.empty(),
        Map.of());
  }

  // The findings and the canonical form ------------------------------------------------------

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

  private static String canonical(String design) {
    Outcome<CanonicalText> formatted =
        Formatter.format("design.ae", design.getBytes(StandardCharsets.UTF_8));
    var done = assertInstanceOf(Outcome.Done.class, formatted, formatted.toString());
    return ((CanonicalText) done.value()).text();
  }

  // Reads -------------------------------------------------------------------------------------

  /// Makes each read of `reads.txt` through the element a component's lowerer is given, with the
  /// settings of the group the site's block holds, and holds that no read refuses the element.
  private static void reads(
      Path directory, Site site, List<IntegerListsKinds.Declaration> declarations)
      throws Exception {
    var groups = new TreeMap<String, SettingsDeclaration>();
    declarations.stream()
        .filter(declaration -> declaration.role() == IntegerListsKinds.Role.GROUP)
        .forEach(declaration -> groups.put(COMPONENT, declaration.group()));
    var settings = new GroupSettings(groups, site.settings());

    for (String line : lines(directory, "reads.txt")) {
      String[] parts = line.split(" \\| ", -1);
      Site.Extension extension = element(site, parts[0]);
      List<Member> members =
          declarations.stream()
              .filter(declaration -> declaration.name().equals(extension.kind()))
              .findFirst()
              .orElseThrow()
              .members();
      var log = new ReadLog();
      var block =
          new ElementBlock(
              extension,
              members,
              new ElementBlock.Reads(List.of(), Map.of(), Map.of(), Map.of(), log),
              ElementData.raw(Map.of()),
              new Digests(site.extensions(), Map.of()),
              settings.reads(extension, new SettingRefusals(), log),
              List.of());
      var received = new AtomicReference<Element>();
      TestGuards.lowerer(
              seen -> {
                received.set(seen);
                return List.of();
              })
          .lower(block);

      assertEquals(parts[2], ask(received.get(), parts[1]), line);
      assertFalse(log.refused(), line + " refuses the element");
    }
  }

  private static Site.Extension element(Site site, String name) {
    return site.extensions().stream()
        .filter(extension -> extension.name().equals(name))
        .findFirst()
        .orElseThrow();
  }

  /// The answer of a read as `reads.txt` writes it: the value as `List.toString` and the other
  /// values as `String.valueOf` write it, or the simple name of the exception thrown.
  private static String ask(Element element, String call) {
    Matcher parts = CALL.matcher(call);
    assertTrue(parts.matches(), call);
    Name name = parts.group(2).equals("null") ? null : new Name(parts.group(2));
    try {
      Object value =
          parts.group(3) != null
              ? indexed(element, parts.group(1), name, Integer.parseInt(parts.group(3)))
              : parts.group(4) != null
                  ? setting(element, name, parts.group(4))
                  : read(element, parts.group(1), name);
      return String.valueOf(value);
    } catch (RuntimeException thrown) {
      return thrown.getClass().getSimpleName();
    }
  }

  private static Object read(Element element, String method, Name member) {
    return switch (method) {
      case "integers" -> element.integers(member);
      case "mutate" -> element.integers(member).add(0L);
      case "has" -> element.has(member);
      case "integer" -> element.integer(member);
      case "box" -> element.box(member);
      case "resourceId" -> element.resourceId(member);
      case "positions" -> element.positions(member);
      case "number" -> element.number(member);
      case "dataFile" -> element.dataFile(member);
      case "choice" -> element.choice(member);
      case "count" -> element.count(member);
      case "element" -> element.element(member);
      default -> throw new AssertionError(method);
    };
  }

  private static Object indexed(Element element, String method, Name member, int index) {
    return switch (method) {
      case "record" -> element.record(member, index);
      case "element" -> element.element(member, index);
      default -> throw new AssertionError(method);
    };
  }

  private static Object setting(Element element, Name setting, String method) {
    return switch (method) {
      case "integers" -> element.setting(setting).integers();
      case "integer" -> element.setting(setting).integer();
      default -> throw new AssertionError(method);
    };
  }

  // The editor --------------------------------------------------------------------------------

  /// Asks the editor each query of `editor.txt` with the case's kinds as a compile registers them.
  private static void editor(Path directory, String design, EditorResult.Metadata metadata)
      throws IOException {
    for (String line : lines(directory, "editor.txt")) {
      String query = line.substring(0, line.indexOf(" | "));
      String expected = line.substring(line.indexOf(" | ") + 3);
      String[] words = query.split(" ", -1);
      String actual =
          switch (words[0]) {
            case "detail" -> detail(design, metadata, words[1]);
            case "hover" -> hover(design, metadata, words[1]);
            case "offer" -> offer(design, metadata, words[1]);
            default -> throw new AssertionError(line);
          };

      assertEquals(expected, actual, line);
    }
  }

  /// The detail of the completion item of `kind.member`, which a new block of the kind offers.
  private static String detail(String design, EditorResult.Metadata metadata, String subject) {
    String kind = subject.substring(0, subject.indexOf('.'));
    String member = subject.substring(subject.indexOf('.') + 1);
    String edited = design + "\n" + kind + " probe {\n  \n}\n";
    int cursor = edited.lastIndexOf("  \n}") + 2;
    return completion(edited, metadata, cursor).stream()
        .filter(item -> item.label().equals(member))
        .findFirst()
        .orElseThrow(() -> new AssertionError("no item for " + subject))
        .detail();
  }

  /// The members the block of the name offers, with the cursor on a blank line before its closing
  /// brace.
  private static String offer(String design, EditorResult.Metadata metadata, String element) {
    int open = design.indexOf(" " + element + " {");
    int close = design.indexOf("\n}", open);
    String edited = design.substring(0, close) + "\n  " + design.substring(close);
    int cursor = close + 3;
    List<String> labels =
        completion(edited, metadata, cursor).stream().map(EditorQuery.Completion::label).toList();
    return labels.isEmpty() ? "none" : String.join(", ", labels);
  }

  private static List<EditorQuery.Completion> completion(
      String edited, EditorResult.Metadata metadata, int cursor) {
    return new EditorQueries(result(edited, metadata)).completion("design.ae", cursor);
  }

  /// The type and the presence a hover of the member's name gives, in the first block of its kind.
  /// A member the block leaves out is written at the end of the block first.
  private static String hover(String design, EditorResult.Metadata metadata, String subject) {
    String kind = subject.substring(0, subject.indexOf('.'));
    String member = subject.substring(subject.indexOf('.') + 1);
    Matcher block = BLOCK.matcher(design);
    int open = -1;
    while (open < 0 && block.find()) {
      if (block.group(1).equals(kind)) open = block.start();
    }
    assertTrue(open >= 0, "no block of " + kind);
    int close = design.indexOf("\n}", open);
    int written = design.indexOf("  " + member + " = ", open);
    String edited =
        written >= 0 && written < close
            ? design
            : design.substring(0, close) + "\n  " + member + " = []" + design.substring(close);
    int at = edited.indexOf("  " + member + " = ", open) + 2;

    var doc =
        new EditorQueries(result(edited, metadata)).hover("design.ae", at).orElseThrow().doc();
    String title = doc.title();
    String type = title.substring(title.indexOf(": ") + 2, title.indexOf(" ("));
    return type + (title.contains("(optional)") ? " optional" : " required");
  }

  private static EditorResult result(String design, EditorResult.Metadata metadata) {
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
        Optional.of(metadata),
        Optional.empty(),
        status);
  }

  // The values of ae serve and a solver's context ---------------------------------------------

  /// Holds the value `ae serve` gives each integers member of each block of `values.json`, and the
  /// typed value a solver's context gives each setting of the group's block.
  private static void values(
      Path directory, Map<String, byte[]> files, Loaded loaded, EditorResult.Metadata metadata)
      throws IOException {
    JsonObject expected = json(directory, "values.json");
    SiteCheck.Inspection inspection = SiteCheck.inspect(files, loaded.kinds(), _ -> false);
    List<SiteCheck.BoundElement> elements = inspection.elements().orElseThrow();

    for (Map.Entry<String, JsonValue> block : expected.members().entrySet()) {
      String name = block.getKey();
      var wanted = assertInstanceOf(JsonObject.class, block.getValue()).members();
      Optional<SiteCheck.BoundElement> element =
          elements.stream().filter(candidate -> candidate.name().equals(name)).findFirst();
      Map<String, EditorResult.Value> given =
          element
              .map(SiteCheck.BoundElement::members)
              .orElseGet(() -> setting(inspection, name).members());
      Map<String, String> types =
          element.isPresent()
              ? kindTypes(metadata, element.orElseThrow().kind())
              : groupTypes(metadata, name);

      var integers = new TreeMap<String, JsonValue>();
      given.forEach((member, value) -> {
        if ("INTEGERS".equals(types.get(member))) integers.put(member, value.value());
      });
      assertEquals(new TreeMap<>(wanted), integers, name);
    }

    for (EditorResult.Setting setting : inspection.settings()) {
      if (expected.members().containsKey(setting.group())) {
        context(expected, inspection, metadata, setting.group());
      }
    }
  }

  private static EditorResult.Setting setting(SiteCheck.Inspection inspection, String group) {
    return inspection.settings().stream()
        .filter(setting -> setting.group().equals(group))
        .findFirst()
        .orElseThrow(() -> new AssertionError("no block " + group));
  }

  /// The type of each member the kind declares.
  private static Map<String, String> kindTypes(EditorResult.Metadata metadata, String kind) {
    return metadata.kinds().stream()
        .filter(candidate -> candidate.name().equals(kind))
        .findFirst()
        .orElseThrow()
        .members();
  }

  /// The type of each setting of the group a `settings` block is named for.
  private static Map<String, String> groupTypes(EditorResult.Metadata metadata, String group) {
    return metadata.groups().stream()
        .filter(candidate -> candidate.name().equals(group))
        .findFirst()
        .orElseThrow()
        .members();
  }

  /// Holds the typed value the context of a solve gives each setting of the group's block to the
  /// value `ae serve` gives it.
  private static void context(
      JsonObject expected,
      SiteCheck.Inspection inspection,
      EditorResult.Metadata metadata,
      String group) {
    List<EditorResult.Element> elements =
        inspection.elements().orElseThrow().stream()
            .map(element ->
                new EditorResult.Element(
                    element.name(),
                    element.kind(),
                    element.component(),
                    element.start(),
                    element.end(),
                    element.nameStart(),
                    element.nameEnd(),
                    Optional.empty(),
                    Optional.empty(),
                    element.members()))
            .toList();
    var binding =
        new EditorResult.SolvedBinding(
            metadata,
            List.of(COMPONENT),
            new EditorResult.SiteConstraints(
                new EditorResult.Box(0, 0, 0, 10, 10, 10),
                Map.of(),
                Optional.empty(),
                Optional.empty()),
            elements,
            inspection.settings());
    byte[] bytes = SolvedContext.of(binding, elements.getFirst().name(), "solved");
    JsonValue context =
        assertInstanceOf(ReadResult.Accepted.class, CanonicalJson.read(bytes)).value();

    var wanted = assertInstanceOf(JsonObject.class, expected.members().get(group)).members();
    JsonArray groups = (JsonArray) ((JsonObject) context).members().get("groups");
    JsonArray entry = (JsonArray) groups.elements().getFirst();
    assertEquals(new JsonString(group), entry.elements().get(1));
    for (JsonValue declaration : ((JsonArray) entry.elements().get(3)).elements()) {
      List<JsonValue> parts = ((JsonArray) declaration).elements();
      String name = ((JsonString) parts.getFirst()).value();
      if (!wanted.containsKey(name)) continue;
      assertEquals(new JsonString("INTEGERS"), parts.get(1), name);
      assertEquals(
          new JsonArray(List.of(new JsonString("present"), wanted.get(name))), parts.get(5), name);
    }
  }

  // Presentation ------------------------------------------------------------------------------

  /// Holds the presentation each `kind.member` or `group.setting` of `presentation.json` has in the
  /// members or settings reply.
  private static void presentation(Path directory, EditorResult.Metadata metadata)
      throws IOException {
    JsonObject expected = json(directory, "presentation.json");
    for (Map.Entry<String, JsonValue> entry : expected.members().entrySet()) {
      String owner = entry.getKey().substring(0, entry.getKey().indexOf('.'));
      String member = entry.getKey().substring(entry.getKey().indexOf('.') + 1);
      EditorResult.Presentation presentation =
          metadata.kinds().stream()
              .filter(kind -> kind.name().equals(owner))
              .map(EditorResult.Kind::presentation)
              .findFirst()
              .orElseGet(() ->
                  metadata.groups().stream()
                      .filter(group -> group.name().equals(owner))
                      .findFirst()
                      .orElseThrow()
                      .presentation());
      assertEquals(entry.getValue(), presentation.member(member).facts(), entry.getKey());
    }
  }

  // Print -------------------------------------------------------------------------------------

  /// Prints each JSON value of `print.txt` into the member of the block it names, and holds the
  /// row's outcome to the one the print gives: the member's text in the printed block, `invalid`,
  /// `unreadable`, `required` or `omitted`.
  private static void print(
      Path directory, String design, List<IntegerListsKinds.Declaration> declarations)
      throws IOException {
    for (String line : lines(directory, "print.txt")) {
      String[] parts = line.split(" \\| ", -1);
      assertEquals(parts[3], outcome(design, declarations, parts[0], parts[1], parts[2]), line);
    }
  }

  /// What a print of the JSON into the member of the element gives. The JSON travels as the `value`
  /// of the request's `params`, as a client sends it, and the whole request is read as `ae serve`
  /// reads a frame's body: one that is no value of canonical JSON, by a number's spelling, an
  /// integer past a `long`, a key repeated or a nesting past the limit, is unreadable and never
  /// reaches the printer.
  private static String outcome(
      String design,
      List<IntegerListsKinds.Declaration> declarations,
      String element,
      String member,
      String json) {
    Place.Position start = start(design, element);
    String frame =
        "{\"id\":1,\"jsonrpc\":\"2.0\",\"method\":\"ae/workspace/print\",\"params\":{\"member\":\""
            + member
            + "\",\"target\":{\"path\":\"design.ae\",\"start\":{\"character\":0,\"line\":"
            + (start.line() - 1)
            + "}},\"value\":"
            + json
            + "}}";
    if (!(CanonicalJson.readValue(frame.getBytes(StandardCharsets.UTF_8))
        instanceof ReadResult.Accepted(JsonObject request))) {
      return "unreadable";
    }
    JsonValue value = ((JsonObject) request.members().get("params")).members().get("value");

    MemberEdit edit =
        MemberPrinter.edit(
            "design.ae",
            design.getBytes(StandardCharsets.UTF_8),
            start,
            Map.of(member, declaration(design, declarations, element, member)),
            member,
            value,
            List.of(),
            Map.of(),
            Map.of());
    String written = "  " + member + " = ";
    return switch (edit) {
      case MemberEdit.RequiredMember _ -> "required";
      case MemberEdit.InvalidValue _ -> "invalid";
      case MemberEdit.Edited edited
          when edited.text().isEmpty()
              && edited.block().lines().noneMatch(held -> held.startsWith(written)) ->
          "omitted";
      case MemberEdit.Edited edited ->
          edited
              .block()
              .lines()
              .filter(held -> held.startsWith(written))
              .map(held -> held.substring(written.length()))
              .findFirst()
              .orElse("no line in " + edited.block());
      case MemberEdit.UnknownMember _,
          MemberEdit.Template _,
          MemberEdit.InvalidSettingValue _,
          MemberEdit.UnknownBlock _ ->
          edit.toString();
    };
  }

  /// The printer's declaration of a member of the element's kind, with its presence.
  private static MemberEdit.Declaration declaration(
      String design,
      List<IntegerListsKinds.Declaration> declarations,
      String element,
      String member) {
    Matcher block = BLOCK.matcher(design);
    String kind = null;
    while (kind == null && block.find()) {
      if (block.group(2).equals(element)) kind = block.group(1);
    }
    String named = kind;
    Member declared =
        declarations.stream()
            .filter(declaration -> declaration.name().equals(named))
            .flatMap(declaration -> declaration.members().stream())
            .filter(candidate -> candidate.name().text().equals(member))
            .findFirst()
            .orElseThrow(() -> new AssertionError("no member " + member + " of " + element));
    return new MemberEdit.Declaration(
        declared.type().name(),
        declared.presence() == Member.Presence.OPTIONAL,
        List.of(),
        List.of());
  }

  /// Where the block of the element's name starts.
  private static Place.Position start(String design, String element) {
    List<String> lines = List.of(design.split("\n", -1));
    for (int i = 0; i < lines.size(); i++) {
      if (lines.get(i).matches("\\w+ " + element + " \\{.*")) {
        return new Place.Position("design.ae", i + 1, 1);
      }
    }
    throw new AssertionError("no block " + element);
  }

  // Files -------------------------------------------------------------------------------------

  private static String text(Path directory, String file) throws IOException {
    return Files.readString(directory.resolve(file), StandardCharsets.UTF_8);
  }

  private static List<String> lines(Path directory, String file) throws IOException {
    return Files.exists(directory.resolve(file))
        ? Files.readAllLines(directory.resolve(file), StandardCharsets.UTF_8)
        : List.of();
  }

  private static JsonObject json(Path directory, String file) throws IOException {
    ReadResult read = CanonicalJson.readValue(Files.readAllBytes(directory.resolve(file)));
    return assertInstanceOf(
        JsonObject.class, assertInstanceOf(ReadResult.Accepted.class, read).value());
  }
}
