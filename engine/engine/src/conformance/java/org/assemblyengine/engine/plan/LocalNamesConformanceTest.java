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
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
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
import org.assemblyengine.engine.language.LocalNameKinds;
import org.assemblyengine.engine.language.MemberPrinter;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.language.SiteCheck;
import org.assemblyengine.engine.language.TestSites;
import org.assemblyengine.engine.language.explain.EditorQueries;
import org.assemblyengine.engine.language.explain.Explainer;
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
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.RecordValue;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/// Runs the design cases of the local names fixtures through the engine: the findings of binding,
/// the reads a lowerer makes, the descriptors and values a form receives, and what the editor
/// offers. Each case is run for every stage its files give it.
class LocalNamesConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "local-names");
  private static final String COMPONENT = "fixture";
  private static final String SITE =
      "site test { language = 1 dimension = \"minecraft:overworld\" "
          + "bounds = { min = [0, 0, 0] max = [10, 10, 10] } uses = [\"fixture\"] }\n";
  private static final Pattern CALL =
      Pattern.compile("(?:record\\((\\w+), (\\d+)\\)\\.)?(\\w+)\\((\\w+)\\)");

  @TestFactory
  Stream<DynamicTest> bindingOfEveryDesign() throws IOException {
    List<Path> cases = withFile("design.ae");
    assertFalse(cases.isEmpty(), "the local names fixtures hold no design case");

    return cases.stream().map(directory -> dynamicTest(name(directory), () -> binding(directory)));
  }

  @TestFactory
  Stream<DynamicTest> readsOfEveryCaseWithReads() throws IOException {
    List<Path> cases = withFile("reads.txt");
    assertFalse(cases.isEmpty(), "no local names case has reads");

    return cases.stream().map(directory -> dynamicTest(name(directory), () -> reads(directory)));
  }

  @TestFactory
  Stream<DynamicTest> formOfEveryCaseWithDescriptors() throws IOException {
    List<Path> cases = withFile("members.json");
    assertFalse(cases.isEmpty(), "no local names case has descriptors");

    return cases.stream().map(directory -> dynamicTest(name(directory), () -> form(directory)));
  }

  @TestFactory
  Stream<DynamicTest> editorAnswersOfEveryCaseWithQueries() throws IOException {
    List<Path> cases = withFile("editor.txt");
    assertFalse(cases.isEmpty(), "no local names case has editor queries");

    return cases.stream().map(directory -> dynamicTest(name(directory), () -> editor(directory)));
  }

  @Test
  void everyCaseIsADesignCaseOrARegistrationCase() throws IOException {
    for (Path directory : cases()) {
      assertTrue(
          Files.exists(directory.resolve("design.ae"))
              || Files.exists(directory.resolve("kinds.txt")),
          name(directory));
    }
  }

  @Test
  void hoverOnAValueGivesItsScopeAndWhereALookedUpNameIsDefined() throws IOException {
    String design = design(FIXTURES.resolve("editor"));
    var editor = new Editor(design, EditorProjection.metadata(load(), List.of()));

    assertEquals("guide rib at design.ae:7:14", editor.valueHover("4:22"));
    assertEquals("guide rib at design.ae:7:14", editor.valueHover("7:14"));
    // An open value is never looked up, so it has no place of definition.
    assertEquals("role hanger", editor.valueHover("4:43"));

    // A tie's `like` is open and has none even where the scope defines its word.
    var topLevel =
        new Editor(
            design(FIXTURES.resolve("editor-top-level")),
            EditorProjection.metadata(load(), List.of()));
    assertEquals("mast boom at design.ae:2:11", topLevel.valueHover("5:18"));
    assertEquals("mast boom", topLevel.valueHover("5:30"));
  }

  // A string is not a name: it stays as written, and the element does not hold it as a name.
  @Test
  void renameLeavesAValueWrittenAsAStringAlone() throws IOException {
    String design =
        """
        structure_type arch {
          guides = [{ name = rib rise = -9 part = rib }]
          braces = [
            { from = "rib" to = rib part = hanger },
            { from = "keel" to = rib part = hanger }
          ]
        }
        """;
    var editor = new Editor(design, EditorProjection.metadata(load(), List.of()));

    // `keel` is free for the new name, since only a string spells it.
    assertEquals("2:22 4:25 5:26", editor.ask("rename 2:22 keel"));
    assertEquals("2:22 4:25 5:26", editor.ask("rename 4:25 keel"));
    assertEquals("-", editor.ask("prepare 4:15"));
    assertEquals(
        List.of("AE2004 quoted_word from 4:14", "AE2004 quoted_word from 5:14"),
        TestSites.check(files(design), load().kinds()).stream()
            .map(LocalNamesConformanceTest::entry)
            .toList());
  }

  // Only rename needs every value of a name, so only rename is withheld from a broken file.
  @Test
  void aFileThatDoesNotParseIsStillReadButNotRenamed() throws IOException {
    String design =
        """
        structure_type arch {
          guides = [{ name = rib rise = -9 part = rib }]
          braces = [{ from = rib to = rib part = hanger }]
        """;
    var editor = new Editor(design, EditorProjection.metadata(load(), List.of()));

    assertEquals("2:22", editor.ask("definition 3:22"));
    assertEquals("2:22 3:22 3:31", editor.ask("references+ 3:22"));
    assertEquals("-", editor.ask("prepare 3:22"));
    assertEquals("refused", editor.ask("rename 3:22 keel"));
  }

  // An open value may name a thing no element holds, so only a name is asked for there.
  @Test
  void asksForANameOfThisElementOnlyWhereTheNameIsDefinedOrLookedUp() throws IOException {
    String design =
        """
        gantry east {
          title = 4
          finish = 5
          ties = [{ at = 6 like = 7 }]
        }
        """;
    var editor = new Editor(design, EditorProjection.metadata(load(), List.of()));

    List<String> messages = messages(design, load());
    assertEquals(4, messages.size(), messages.toString());
    assertAsks("a name of this element", messages.get(0));
    assertAsks("a name", messages.get(1));
    assertAsks("a name of this element", messages.get(2));
    assertAsks("a name", messages.get(3));

    // The hover on `title`, `finish`, `at` and `like`.
    assertAsks("a name of this element", editor.memberHover("2:3"));
    assertAsks("a name", editor.memberHover("3:3"));
    assertAsks("a name of this element", editor.memberHover("4:13"));
    assertAsks("a name", editor.memberHover("4:20"));

    // The hover on the kind lists each member with what it takes.
    List<String> listed = editor.listedMembers("1:1");
    assertAsks("a name of this element", about(listed, "`title`"));
    assertAsks("a name", about(listed, "`finish`"));
  }

  // A kind with presentation words its help another way, and a missing or misspelled member is
  // named with what it takes.
  @Test
  void asksOnlyForANameOfAnOpenMemberOfAPresentedKind() throws IOException {
    var role = Member.openName(new Name("role"), new Name("paint"));
    var coat = Member.openName(new Name("coat"), new Name("paint"));
    var label = MemberPresentation.builder().label("Role").build();
    var sign =
        new Registration(
            "sign",
            COMPONENT,
            List.of(role, Member.optional(Member.records(new Name("layers"), coat))),
            List.of(),
            List.of(),
            new Lowers.Forms(_ -> List.of()),
            new TreeMap<>(),
            new MemberPresentation.Kind(List.of(role.withPresentation(label)), List.of()));
    Loaded load = loaded(List.of(sign));

    String whole = "sign one {\n  role = deck\n  layers = [{}]\n}\n";
    var editor = new Editor(whole, EditorProjection.metadata(load, List.of()));
    assertAsks("a name", editor.memberHover("2:3"));
    assertAsks("a name", editor.hoverDoc("1:1").presentation().orElseThrow());

    assertAsks("a name", about(messages(whole, load), "is missing `coat`"));
    assertAsks("a name", about(messages("sign one {\n}\n", load), "is missing `role`"));
    assertAsks(
        "a name", about(messages("sign one {\n  rolf = deck\n}\n", load), "Did you mean `role`"));
  }

  /// The one text that speaks of the subject.
  private static String about(List<String> texts, String subject) {
    var found = texts.stream().filter(text -> text.contains(subject)).toList();
    assertEquals(1, found.size(), texts.toString());
    return found.getFirst();
  }

  /// The summary of each explanation of what a design is refused for.
  private static List<String> messages(String design, Loaded load) {
    var explainer = new Explainer(captured(design, EditorProjection.metadata(load, List.of())));
    return TestSites.check(files(design), load.kinds()).stream()
        .map(finding -> explainer.explain(finding).summary())
        .toList();
  }

  /// Requires a text to ask for the thing in so many words: `a name` is followed at once by how to
  /// write it, so it is not the start of `a name of this element`.
  private static void assertAsks(String thing, String text) {
    var asked = Pattern.compile(Pattern.quote(thing) + "(, written| without quotes)");
    assertTrue(asked.matcher(text).find(), text);
  }

  @Test
  void aNameDefinedTwiceHasNoDefinitionAndNoRename() throws IOException {
    String design = design(FIXTURES.resolve("bind-duplicate"));
    var editor = new Editor(design, EditorProjection.metadata(load(), List.of()));

    assertEquals("-", editor.ask("definition 7:22"));
    assertEquals("-", editor.ask("prepare 7:22"));
    assertEquals("refused", editor.ask("rename 7:22 spine"));
    assertEquals("refused", editor.ask("rename 4:14 spine"));
    assertEquals("4:14 5:14 7:22", editor.ask("references+ 7:22"));
  }

  @Test
  void anotherElementsSpellingOfANameIsLeftAlone() throws IOException {
    String design =
        """
        structure_type arch {
          guides = [{ name = rib rise = -9 part = rib }]
          braces = [{ from = rib to = rib part = hanger }]
        }

        structure_type truss {
          guides = [{ name = rib rise = 0 part = rib }]
          main = rib
        }
        """;
    var editor = new Editor(design, EditorProjection.metadata(load(), List.of()));

    assertEquals("2:22 3:22 3:31", editor.ask("rename 2:22 keel"));
    assertEquals("7:22 8:10", editor.ask("rename 8:10 keel"));
    assertEquals("2:22 3:22 3:31", editor.ask("references+ 3:22"));
    assertEquals("7:22", editor.ask("definition 8:10"));
  }

  // Printing looks no name up, so a word nothing defines is written and anything else is not.
  @Test
  void printsAWordThatIsANameAndRefusesEveryOtherValue() throws IOException {
    String design = "structure_type arch {\n  main = deck\n}\n";

    for (JsonValue name : List.of(new JsonString("deck"), new JsonString("undefined_anywhere"))) {
      var edited = assertInstanceOf(MemberEdit.Edited.class, print(design, name));
      assertTrue(edited.block().contains("main = " + ((JsonString) name).value()), edited.block());
    }
    for (JsonValue value :
        List.of(new JsonString("Deck"), new JsonString("two words"), new JsonInteger(3))) {
      assertInstanceOf(MemberEdit.InvalidValue.class, print(design, value), value.toString());
    }
  }

  private static MemberEdit print(String design, JsonValue value) {
    return MemberPrinter.edit(
        "design.ae",
        design.getBytes(StandardCharsets.UTF_8),
        new Place.Position("design.ae", 1, 1),
        Map.of("main", new MemberEdit.Declaration("NAME", true, List.of(), List.of())),
        "main",
        value,
        List.of(),
        Map.of(),
        Map.of());
  }

  private static List<Path> cases() throws IOException {
    try (Stream<Path> entries = Files.list(FIXTURES)) {
      return entries
          .filter(Files::isDirectory)
          .filter(directory -> !name(directory).equals("base"))
          .sorted()
          .toList();
    }
  }

  private static List<Path> withFile(String file) throws IOException {
    return cases().stream().filter(directory -> Files.exists(directory.resolve(file))).toList();
  }

  private static String name(Path directory) {
    return directory.getFileName().toString();
  }

  private static List<String> lines(Path directory, String file) throws IOException {
    Path path = directory.resolve(file);
    return Files.exists(path) ? Files.readAllLines(path, StandardCharsets.UTF_8) : List.of();
  }

  private static String design(Path directory) throws IOException {
    return Files.readString(directory.resolve("design.ae"), StandardCharsets.UTF_8);
  }

  private static Map<String, byte[]> files(String design) {
    return Map.of(
        "site.ae", SITE.getBytes(StandardCharsets.UTF_8),
        "design.ae", design.getBytes(StandardCharsets.UTF_8));
  }

  // The kinds ---------------------------------------------------------------------------------

  private static Map<String, List<Member>> declarations() throws IOException {
    return LocalNameKinds.read(FIXTURES.resolve("base/kinds.txt")).kinds();
  }

  private static Loaded load() throws IOException {
    List<Registration> registrations =
        declarations().entrySet().stream()
            .map(entry ->
                new Registration(
                    entry.getKey(),
                    COMPONENT,
                    entry.getValue(),
                    List.of(),
                    List.of(),
                    new Lowers.Forms(_ -> List.of()),
                    new TreeMap<>()))
            .toList();

    return loaded(registrations);
  }

  private static Loaded loaded(List<Registration> registrations) {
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

  private static Site compiled(Path directory) throws IOException {
    Outcome<Site> compiled = TestSites.compile(files(design(directory)), load().kinds());
    return (Site) assertInstanceOf(Outcome.Done.class, compiled, compiled.toString()).value();
  }

  // Binding -----------------------------------------------------------------------------------

  private static void binding(Path directory) throws IOException {
    List<String> found =
        TestSites.check(files(design(directory)), load().kinds()).stream()
            .map(LocalNamesConformanceTest::entry)
            .toList();

    assertEquals(lines(directory, "findings.txt"), found);
  }

  /// A finding as `findings.txt` writes it: code, cause, the local name or the member, line and
  /// column.
  private static String entry(Finding finding) {
    var named = assertInstanceOf(Finding.Named.class, finding, finding.toString());
    var place = (Place.Position) finding.place();
    return finding.code().text()
        + " "
        + finding.cause().text()
        + " "
        + named.name()
        + " "
        + place.line()
        + ":"
        + place.column();
  }

  // Reads -------------------------------------------------------------------------------------

  private static void reads(Path directory) throws Exception {
    Site site = compiled(directory);

    for (String line : lines(directory, "reads.txt")) {
      String[] parts = line.split(" \\| ", -1);
      Site.Extension extension =
          site.extensions().stream()
              .filter(candidate -> candidate.name().equals(parts[0]))
              .findFirst()
              .orElseThrow();
      var block =
          new ElementBlock(
              extension,
              declarations().get(extension.kind()),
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
      // A read of a name is no read of an element, so it refuses nothing.
      assertFalse(block.reads().log().refused(), line);
    }
  }

  /// The answer of a call such as `record(guides, 0).name(part)`, as `reads.txt` writes it.
  private static String ask(Element element, String call) {
    Matcher read = CALL.matcher(call);
    if (!read.matches()) {
      throw new AssertionError(call);
    }
    Name member = read.group(4).equals("null") ? null : new Name(read.group(4));
    try {
      if (read.group(1) == null) {
        return switch (read.group(3)) {
          case "has" -> String.valueOf(element.has(member));
          case "name" -> element.name(member).text();
          case "element" -> element.element(member).text();
          default -> throw new AssertionError(call);
        };
      }

      RecordValue record = element.record(new Name(read.group(1)), Integer.parseInt(read.group(2)));
      return switch (read.group(3)) {
        case "has" -> String.valueOf(record.has(member));
        case "name" -> record.name(member).text();
        case "element" -> record.element(member).text();
        default -> throw new AssertionError(call);
      };
    } catch (RuntimeException thrown) {
      return thrown.getClass().getSimpleName();
    }
  }

  // The form ----------------------------------------------------------------------------------

  /// Compares the captured declarations and bound values of the first block with `members.json`.
  private static void form(Path directory) throws IOException {
    SiteCheck.BoundElement element =
        SiteCheck.inspect(files(design(directory)), load().kinds(), _ -> false)
            .elements()
            .orElseThrow()
            .getFirst();
    EditorResult.Kind kind =
        EditorProjection.metadata(load(), List.of()).kinds().stream()
            .filter(candidate -> candidate.name().equals(element.kind()))
            .findFirst()
            .orElseThrow();
    ReadResult read =
        CanonicalJson.readValue(Files.readAllBytes(directory.resolve("members.json")));
    var expected =
        (JsonObject) assertInstanceOf(ReadResult.Accepted.class, read, read.toString()).value();

    for (var entry : expected.members().entrySet()) {
      String member = entry.getKey();
      Map<String, JsonValue> descriptor = ((JsonObject) entry.getValue()).members();
      assertEquals(text(descriptor, "type"), kind.members().get(member), member);
      assertEquals(
          text(descriptor, "presence").equals("optional"),
          kind.optional().contains(member),
          member);
      assertEquals(
          names(descriptor), Optional.ofNullable(kind.names().get(member)), member + " names");
      if (descriptor.get("fields") instanceof JsonArray fields) {
        assertEquals(
            fields.elements().stream().map(field -> field((JsonObject) field)).toList(),
            kind.fields().get(member),
            member + " fields");
      }
      EditorResult.Value value = element.members().get(member);
      assertEquals(descriptor.get("value"), value == null ? JsonNull.NULL : value.value(), member);
    }
  }

  private static String text(Map<String, JsonValue> descriptor, String key) {
    return ((JsonString) descriptor.get(key)).value();
  }

  private static Optional<EditorResult.LocalNames> names(Map<String, JsonValue> descriptor) {
    if (!(descriptor.get("names") instanceof JsonObject names)) {
      return Optional.empty();
    }
    var use =
        EditorResult.NameUse.valueOf(
            text(names.members(), "use").toUpperCase(java.util.Locale.ROOT));
    return Optional.of(new EditorResult.LocalNames(text(names.members(), "scope"), use));
  }

  private static EditorResult.Field field(JsonObject descriptor) {
    Map<String, JsonValue> field = descriptor.members();
    return new EditorResult.Field(
        text(field, "name"),
        text(field, "type"),
        new JsonString("optional").equals(field.get("presence")),
        List.of(),
        names(field));
  }

  // The editor --------------------------------------------------------------------------------

  private static void editor(Path directory) throws IOException {
    var editor = new Editor(design(directory), EditorProjection.metadata(load(), List.of()));

    for (String line : lines(directory, "editor.txt")) {
      String[] parts = line.split(" \\| ", -1);
      assertEquals(parts[1], editor.ask(parts[0]), line);
    }
  }

  /// What an editor captures of the site and one design file.
  private static EditorResult captured(String design, EditorResult.Metadata metadata) {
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

  /// The queries of `editor.txt`, answered by the editor's queries over one design.
  private static final class Editor {
    private final String design;
    private final EditorQueries queries;

    Editor(String design, EditorResult.Metadata metadata) {
      this.design = design;
      this.queries = new EditorQueries(captured(design, metadata));
    }

    EditorQuery.HoverDoc hoverDoc(String place) {
      return queries.hover("design.ae", offset(place)).orElseThrow().doc();
    }

    /// The summary of the hover at a member or a field name.
    String memberHover(String place) {
      return hoverDoc(place).summary();
    }

    /// The members the hover on a kind lists.
    List<String> listedMembers(String place) {
      return hoverDoc(place).sections().stream()
          .filter(section -> section.heading().equals("Members"))
          .flatMap(section -> section.items().stream())
          .toList();
    }

    String ask(String query) {
      List<String> words = List.of(query.split(" ", -1));
      return switch (words.get(0)) {
        case "completion" -> completion(offset(words.get(1)));
        case "definition" -> places(queries.definition("design.ae", offset(words.get(1))));
        case "references" -> references(words.get(1), EditorQuery.Declaration.OMIT);
        case "references+" -> references(words.get(1), EditorQuery.Declaration.INCLUDE);
        case "prepare" -> prepare(offset(words.get(1)));
        case "rename" -> rename(offset(words.get(1)), words.get(2));
        case "hover" -> hover(words.get(1));
        default -> throw new AssertionError(query);
      };
    }

    /// The title of the hover at a value, and the place it says the name is defined at.
    String valueHover(String place) {
      var doc = queries.hover("design.ae", offset(place)).orElseThrow().doc();
      return doc.sections().stream()
          .filter(section -> section.heading().equals("Defined at"))
          .flatMap(section -> section.items().stream())
          .reduce(doc.title(), (title, defined) -> title + " at " + defined);
    }

    private String references(String place, EditorQuery.Declaration declaration) {
      return places(queries.references("design.ae", offset(place), declaration));
    }

    private String completion(int offset) {
      String items =
          queries.completion("design.ae", offset).stream()
              .sorted(Comparator.comparing(EditorQuery.Completion::label))
              .map(item -> item.label() + "/" + kind(item.kind()) + "/" + item.detail())
              .collect(Collectors.joining(" "));
      return items.isEmpty() ? "-" : items;
    }

    private static int kind(EditorQuery.CompletionKind kind) {
      assertEquals(EditorQuery.CompletionKind.LOCAL_NAME, kind);
      return 6;
    }

    private String prepare(int offset) {
      return queries
          .prepareRename("design.ae", offset)
          .map(range -> place(range) + " " + design.substring(range.start(), range.end()))
          .orElse("-");
    }

    private String rename(int offset, String name) {
      return switch (queries.rename("design.ae", offset, name)) {
        case EditorQuery.Rename.Changes changes -> places(changes.words());
        case EditorQuery.Rename.Refused refused -> {
          assertFalse(refused.reason().isEmpty());
          yield "refused";
        }
      };
    }

    private String places(List<EditorQuery.Range> ranges) {
      var places = new ArrayList<EditorQuery.Range>(ranges);
      places.sort(Comparator.comparingInt(EditorQuery.Range::start));
      return places.isEmpty()
          ? "-"
          : places.stream().map(this::place).collect(Collectors.joining(" "));
    }

    private String place(EditorQuery.Range range) {
      String before = design.substring(0, range.start());
      long line = before.chars().filter(c -> c == '\n').count() + 1;
      return line + ":" + (range.start() - before.lastIndexOf('\n'));
    }

    /// The offset of a `line:column` place, both counted from 1. The designs are ASCII.
    private int offset(String place) {
      String[] parts = place.split(":", -1);
      int start = 0;
      for (int line = 1; line < Integer.parseInt(parts[0]); line++) {
        start = design.indexOf('\n', start) + 1;
      }
      return start + Integer.parseInt(parts[1]) - 1;
    }

    /// The type, presence, use and scope a hover gives at a member name, or at a field name in the
    /// first record of a member.
    private String hover(String target) {
      var names = new LinkedHashMap<String, String>();
      int at = 0;
      for (String part : target.split("\\.", -1)) {
        at = design.indexOf(part + " =", at);
      }
      var doc = queries.hover("design.ae", at).orElseThrow().doc();
      String title = doc.title();
      String type = title.substring(title.indexOf(": ") + 2, title.indexOf(" ("));
      String presence = title.contains("(optional)") ? "optional" : "required";
      doc.sections().stream()
          .filter(section -> section.heading().equals("Local name"))
          .flatMap(section -> section.items().stream())
          .forEach(item -> {
            String[] pair = item.split(": ", -1);
            names.put(pair[0], pair[1]);
          });
      return "type="
          + type
          + " presence="
          + presence
          + " names="
          + names.get("use")
          + ":"
          + names.get("scope");
    }
  }
}
