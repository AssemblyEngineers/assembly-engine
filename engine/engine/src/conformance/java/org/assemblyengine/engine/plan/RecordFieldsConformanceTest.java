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
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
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
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.MemberEdit;
import org.assemblyengine.engine.language.CanonicalText;
import org.assemblyengine.engine.language.Formatter;
import org.assemblyengine.engine.language.Kinds;
import org.assemblyengine.engine.language.MemberPrinter;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.language.SiteCheck;
import org.assemblyengine.engine.language.TestSites;
import org.assemblyengine.engine.plan.core.Conditions;
import org.assemblyengine.engine.plan.element.Digests;
import org.assemblyengine.engine.plan.element.ElementBlock;
import org.assemblyengine.engine.plan.element.ReadLog;
import org.assemblyengine.engine.registry.Loaded;
import org.assemblyengine.engine.registry.Lowers;
import org.assemblyengine.engine.registry.Registration;
import org.assemblyengine.engine.registry.TestGuards;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.space.Box;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Runs the record field fixtures through the engine: the findings of binding a design that holds
/// optional, number and element name fields, its canonical form, what a lowerer reads from each
/// record through the guarded view, the digest of each element, the field descriptors and values a
/// form receives, and the text the printer writes back for the form's value.
class RecordFieldsConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "record-fields");
  private static final String COMPONENT = "fixture";
  private static final Name ROWS = new Name("rows");
  private static final String SITE =
      "site test { language = 1 dimension = \"minecraft:overworld\" "
          + "bounds = { min = [0, 0, 0] max = [10, 10, 10] } uses = [\"fixture\"] }\n";
  private static final Pattern READ =
      Pattern.compile("record\\(rows, (\\d+)\\)\\.(\\w+)\\((\\w+)\\)");

  /// A member or a field as `kinds.txt` writes it.
  private record Declared(
      String name, String type, boolean optional, List<String> words, List<Declared> fields) {}

  @TestFactory
  Stream<DynamicTest> everyCase() throws IOException {
    List<Path> cases = cases();
    assertFalse(cases.isEmpty(), "the record field fixtures hold no case");

    return cases.stream()
        .map(directory -> dynamicTest(directory.getFileName().toString(), () -> run(directory)));
  }

  private static List<Path> cases() throws IOException {
    try (Stream<Path> entries = Files.list(FIXTURES)) {
      return entries
          .filter(Files::isDirectory)
          .filter(directory -> !directory.getFileName().toString().equals("base"))
          .sorted()
          .toList();
    }
  }

  private static void run(Path directory) throws Exception {
    String design = Files.readString(directory.resolve("design.ae"), StandardCharsets.UTF_8);
    Map<String, byte[]> files =
        Map.of(
            "site.ae", SITE.getBytes(StandardCharsets.UTF_8),
            "design.ae", design.getBytes(StandardCharsets.UTF_8));
    Map<String, Declared> declared = declarations();
    Loaded loaded = load(declared);
    Kinds kinds = loaded.kinds();

    List<String> found =
        TestSites.check(files, kinds).stream().map(RecordFieldsConformanceTest::entry).toList();
    Path findings = directory.resolve("findings.txt");
    assertEquals(
        Files.exists(findings) ? Files.readAllLines(findings, StandardCharsets.UTF_8) : List.of(),
        found);
    if (!found.isEmpty()) {
      return;
    }

    assertEquals(
        Files.readString(directory.resolve("canonical.ae"), StandardCharsets.UTF_8),
        canonical(design));
    Site site = compiled(files, kinds);
    reads(directory, site, declared);
    digests(directory, site);
    var fields = new LinkedHashMap<String, List<EditorResult.Field>>();
    EditorProjection.metadata(loaded, List.of())
        .kinds()
        .forEach(kind -> fields.put(kind.name(), kind.fields().get(ROWS.text())));

    members(directory, files, kinds, fields);
    print(directory, design, site, fields);
  }

  // The kinds ---------------------------------------------------------------------------------

  /// The records member of each kind of `base/kinds.txt`, by the kind's name, with its fields in
  /// the order the file gives.
  private static Map<String, Declared> declarations() throws IOException {
    var members = new LinkedHashMap<String, Declared>();
    String kind = "";
    for (String line :
        Files.readAllLines(FIXTURES.resolve("base/kinds.txt"), StandardCharsets.UTF_8)) {
      List<String> words = List.of(line.split(" ", -1));
      switch (words.getFirst()) {
        case "kind" -> kind = words.get(1);
        case "member" -> members.put(kind, declared(words.subList(1, words.size())));
        case "field" ->
            Objects.requireNonNull(members.get(kind))
                .fields()
                .add(declared(words.subList(2, words.size())));
        default -> throw new AssertionError(line);
      }
    }
    return members;
  }

  private static Declared declared(List<String> words) {
    return new Declared(
        words.get(0),
        words.get(1),
        words.get(2).equals("optional"),
        words.subList(3, words.size()),
        new ArrayList<>());
  }

  /// Loads the fixture kinds with their extension API declarations for binding and projection.
  private static Loaded load(Map<String, Declared> members) {
    List<Registration> registrations =
        members.entrySet().stream()
            .map(entry ->
                new Registration(
                    entry.getKey(),
                    COMPONENT,
                    List.of(member(entry.getValue())),
                    List.of(),
                    List.of(),
                    new Lowers.Forms(_ -> List.of()),
                    new TreeMap<>()))
            .toList();

    return new Loaded(
        registrations,
        List.of(COMPONENT),
        List.of(),
        Conditions.NONE,
        List.of(),
        List.of(),
        Map.of(),
        Map.of(),
        Map.of(),
        Optional.empty(),
        Map.of());
  }

  private static Member member(Declared declared) {
    var name = new Name(declared.name());
    Member member =
        switch (declared.type()) {
          case "CHOICE" -> Member.choice(name, declared.words().toArray(String[]::new));
          case "RECORDS" ->
              Member.records(
                  name,
                  declared.fields().stream()
                      .map(RecordFieldsConformanceTest::member)
                      .toArray(Member[]::new));
          case "NUMBER" -> Member.number(name);
          default -> new Member(name, Member.Type.valueOf(declared.type()));
        };
    return declared.optional() ? Member.optional(member) : member;
  }

  // The findings and the canonical form ------------------------------------------------------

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

  private static String canonical(String design) {
    Outcome<CanonicalText> formatted =
        Formatter.format("design.ae", design.getBytes(StandardCharsets.UTF_8));
    var done = assertInstanceOf(Outcome.Done.class, formatted, formatted.toString());
    return ((CanonicalText) done.value()).text();
  }

  private static Site compiled(Map<String, byte[]> files, Kinds kinds) {
    Outcome<Site> compiled = TestSites.compile(files, kinds);
    return (Site) assertInstanceOf(Outcome.Done.class, compiled, compiled.toString()).value();
  }

  // Reads and digests ------------------------------------------------------------------------

  private static void reads(Path directory, Site site, Map<String, Declared> declared)
      throws Exception {
    for (String line : Files.readAllLines(directory.resolve("reads.txt"), StandardCharsets.UTF_8)) {
      String[] parts = line.split(" \\| ", -1);
      Site.Extension extension = element(site, parts[0]);
      var block =
          new ElementBlock(
              extension,
              List.of(member(declared.get(extension.kind()))),
              new ElementBlock.Reads(List.of(), Map.of(), Map.of(), Map.of(), new ReadLog()),
              Map.of(),
              new Digests(site.extensions(), Map.of()));
      var received = new AtomicReference<Element>();
      TestGuards.lowerer(
              seen -> {
                received.set(seen);
                return List.of();
              })
          .lower(block);

      assertEquals(parts[2], ask(received.get(), parts[1]), line);
      // A read of a field makes no read of an element, so it refuses nothing.
      assertEquals(false, block.reads().log().refused(), line);
    }
  }

  private static Site.Extension element(Site site, String name) {
    return site.extensions().stream()
        .filter(extension -> extension.name().equals(name))
        .findFirst()
        .orElseThrow();
  }

  /// The answer of `record(rows, <index>).<call>(<field>)`, as `reads.txt` writes it.
  private static String ask(Element element, String call) {
    Matcher read = READ.matcher(call);
    if (!read.matches()) {
      throw new AssertionError(call);
    }
    String method = read.group(2);
    Name field = read.group(3).equals("null") ? null : new Name(read.group(3));
    try {
      RecordValue record = element.record(ROWS, Integer.parseInt(read.group(1)));
      Object result =
          switch (method) {
            case "has" -> record.has(field);
            case "number" -> record.number(field);
            case "element" -> record.element(field).text();
            case "choice" -> record.choice(field);
            case "integer" -> record.integer(field);
            case "box" -> record.box(field);
            default -> throw new AssertionError(call);
          };
      return text(result);
    } catch (RuntimeException thrown) {
      return thrown.getClass().getSimpleName();
    }
  }

  private static String text(Object value) {
    return switch (value) {
      case Rational rational -> rational.numerator() + "/" + rational.denominator();
      case Box box -> box.toString();
      default -> String.valueOf(value);
    };
  }

  private static void digests(Path directory, Site site) throws IOException {
    var digests = new Digests(site.extensions(), Map.of());
    for (String line :
        Files.readAllLines(directory.resolve("digests.txt"), StandardCharsets.UTF_8)) {
      String[] parts = line.split(" ", -1);
      assertEquals(HexFormat.of().formatHex(digests.own(parts[0])), parts[1], line);
    }
  }

  // The forms --------------------------------------------------------------------------------

  /// Compares each bound element's record value and registered field descriptors with the form
  /// data.
  private static void members(
      Path directory,
      Map<String, byte[]> files,
      Kinds kinds,
      Map<String, List<EditorResult.Field>> fields)
      throws IOException {
    JsonObject expected = object(Files.readAllBytes(directory.resolve("members.json")));
    for (SiteCheck.BoundElement element :
        SiteCheck.inspect(files, kinds, files::containsKey).elements().orElseThrow()) {
      var entry = assertInstanceOf(JsonObject.class, expected.members().get(element.name()));
      var descriptors = assertInstanceOf(JsonArray.class, entry.members().get("fields"));
      assertEquals(
          descriptors.elements().stream().map(RecordFieldsConformanceTest::field).toList(),
          fields.get(element.kind()),
          element.name() + " fields");
      assertEquals(
          entry.members().get("value"), element.members().get(ROWS.text()).value(), element.name());
    }
  }

  /// Reads the expected name, type, presence and words from one fixture field descriptor.
  private static EditorResult.Field field(JsonValue descriptor) {
    var field = assertInstanceOf(JsonObject.class, descriptor).members();
    List<String> words =
        field.get("words") instanceof JsonArray array
            ? array.elements().stream()
                .map(word -> assertInstanceOf(JsonString.class, word).value())
                .toList()
            : List.of();
    return new EditorResult.Field(
        assertInstanceOf(JsonString.class, field.get("name")).value(),
        assertInstanceOf(JsonString.class, field.get("type")).value(),
        new JsonString("optional").equals(field.get("presence")),
        words);
  }

  private static JsonObject object(byte[] bytes) {
    ReadResult read = CanonicalJson.readValue(bytes);
    JsonValue value = assertInstanceOf(ReadResult.Accepted.class, read).value();
    return assertInstanceOf(JsonObject.class, value);
  }

  /// Prints each JSON value of `print.txt` for the records of the block it names, and holds the
  /// edit to the block as the design wrote it, or to the refusal of a value.
  private static void print(
      Path directory, String design, Site site, Map<String, List<EditorResult.Field>> fields)
      throws IOException {
    List<String> blocks = List.of(canonical(design).split("\n\n"));
    List<String> lines = List.of(design.split("\n", -1));

    for (String line : Files.readAllLines(directory.resolve("print.txt"), StandardCharsets.UTF_8)) {
      String[] parts = line.split(" \\| ", -1);
      String name = parts[0];
      var declaration =
          new MemberEdit.Declaration(
              "RECORDS", false, List.of(), fields.get(element(site, name).kind()));
      JsonValue value =
          assertInstanceOf(
                  ReadResult.Accepted.class,
                  CanonicalJson.readValue(parts[1].getBytes(StandardCharsets.UTF_8)))
              .value();
      int blockLine = 0;
      for (int i = 0; i < lines.size(); i++) {
        if (lines.get(i).matches("\\w+ " + name + " .*")) {
          blockLine = i + 1;
        }
      }

      MemberEdit edit =
          MemberPrinter.edit(
              "design.ae",
              design.getBytes(StandardCharsets.UTF_8),
              new Place.Position("design.ae", blockLine, 1),
              Map.of("rows", declaration),
              "rows",
              value,
              List.of(),
              Map.of(),
              Map.of());
      if (parts[2].equals("invalid")) {
        assertInstanceOf(MemberEdit.InvalidValue.class, edit, line);
        continue;
      }

      var edited = assertInstanceOf(MemberEdit.Edited.class, edit, line);
      String block =
          blocks.stream()
              .filter(candidate -> candidate.split(" ", -1)[1].equals(name))
              .findFirst()
              .orElseThrow();
      assertEquals(block.stripTrailing(), edited.block().stripTrailing(), line);
    }
  }
}
