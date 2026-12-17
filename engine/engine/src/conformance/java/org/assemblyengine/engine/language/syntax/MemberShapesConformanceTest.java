package org.assemblyengine.engine.language.syntax;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorQuery;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.language.CanonicalText;
import org.assemblyengine.engine.language.Formatter;
import org.assemblyengine.engine.language.Kinds;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.language.TestSites;
import org.assemblyengine.engine.language.explain.EditorQueries;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.element.Digests;
import org.assemblyengine.engine.plan.element.ElementBlock;
import org.assemblyengine.engine.plan.element.ReadLog;
import org.assemblyengine.engine.plan.lower.Lowering;
import org.assemblyengine.engine.registry.Lowers;
import org.assemblyengine.engine.registry.Registration;
import org.assemblyengine.engine.registry.TestGuards;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Anchor;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.read.Facet;
import org.assemblyengine.extension.api.read.Read;
import org.assemblyengine.extension.api.read.Value;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.RegistryFixtures;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/// Runs the design cases of the member shapes fixtures through the engine: the syntax findings and
/// canonical form of every design file, the findings of binding, the answers of the reads a lowerer
/// makes, what the editor offers, and what lowering makes of the elements of a design.
///
/// Each case is run for every stage its files give it. The reads go through the proxy a component's
/// lowerer is given, and the lowerers of a lowering case are registered behind the proxy a loaded
/// component's are, so they read the elements and the records as a component does.
class MemberShapesConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "member-shapes");
  private static final String SITE =
      "site test { language = 1 dimension = \"minecraft:overworld\" "
          + "bounds = { min = [0, 0, 0] max = [10, 10, 10] } uses = [\"fixture\"] }\n";
  private static final String COMPONENT = "fixture";
  private static final String STONE = "minecraft:stone";
  private static final String AIR = "minecraft:air";
  private static final Role FRAME =
      new Role(new RoleName("shapes:frame"), SpatialClass.BODY, Scope.UNSCOPED);
  // A role the component does not register, so a part of it breaks the extension contract.
  private static final Role FOREIGN =
      new Role(new RoleName("other:role"), SpatialClass.BODY, Scope.UNSCOPED);
  private static final String GROUND_KIND = "zz_ground_kind";
  private static final String GROUND = "zz_ground";

  @TestFactory
  Stream<DynamicTest> syntaxAndCanonicalFormOfEveryDesign() throws IOException {
    List<Path> cases = designCases();
    assertFalse(cases.isEmpty(), "the member shapes fixtures hold no design case");

    return cases.stream()
        .map(directory -> dynamicTest(name(directory), () -> syntaxAndCanonicalForm(directory)));
  }

  @TestFactory
  Stream<DynamicTest> bindingOfEveryCaseWithKinds() throws IOException {
    List<Path> cases =
        designCases().stream().filter(MemberShapesConformanceTest::hasKinds).toList();
    assertFalse(cases.isEmpty(), "no member shapes case has kinds");

    return cases.stream().map(directory -> dynamicTest(name(directory), () -> binding(directory)));
  }

  @TestFactory
  Stream<DynamicTest> readsOfEveryCaseWithReads() throws IOException {
    List<Path> cases = withFile("reads.txt");
    assertFalse(cases.isEmpty(), "no member shapes case has reads");

    return cases.stream().map(directory -> dynamicTest(name(directory), () -> reads(directory)));
  }

  @TestFactory
  Stream<DynamicTest> editorAnswersOfEveryCaseWithQueries() throws IOException {
    List<Path> cases = withFile("editor.txt");
    assertFalse(cases.isEmpty(), "no member shapes case has editor queries");

    return cases.stream().map(directory -> dynamicTest(name(directory), () -> editor(directory)));
  }

  @TestFactory
  Stream<DynamicTest> loweringOfEveryCaseWithLowering() throws IOException {
    List<Path> cases = withFile("lowering.txt");
    assertFalse(cases.isEmpty(), "no member shapes case has lowering");

    return cases.stream().map(directory -> dynamicTest(name(directory), () -> lowering(directory)));
  }

  @Test
  void aCaseThatReadsLowersOrAsksTheEditorHasKindsToDoItWith() throws IOException {
    for (Path directory : designCases()) {
      boolean stages =
          Files.exists(directory.resolve("reads.txt"))
              || Files.exists(directory.resolve("lowering.txt"))
              || Files.exists(directory.resolve("editor.txt"));

      assertTrue(!stages || hasKinds(directory), name(directory));
    }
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

  private static List<Path> withFile(String file) throws IOException {
    return designCases().stream()
        .filter(directory -> Files.exists(directory.resolve(file)))
        .toList();
  }

  private static boolean hasKinds(Path directory) {
    return Files.exists(directory.resolve("kinds.txt"));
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
    var decoded = Utf8.decode("design.ae", text.getBytes(StandardCharsets.UTF_8));
    return assertInstanceOf(Utf8.Decoded.Valid.class, decoded).source();
  }

  // The syntax and canonical form -------------------------------------------------------------

  private static void syntaxAndCanonicalForm(Path directory) throws IOException {
    String design = text(directory, "design.ae");
    SourceText source = source(design);
    Parser.Result parsed = Parser.parse(source);

    if (!Files.exists(directory.resolve("canonical.ae"))) {
      var failed = assertInstanceOf(Parser.Result.Failed.class, parsed);
      assertEquals(lines(directory, "findings.txt"), List.of(syntaxFinding(source, failed)));
      return;
    }

    String canonical = text(directory, "canonical.ae");
    var matched = assertInstanceOf(Parser.Result.Matched.class, parsed);
    assertEquals(canonical, Canonical.of(matched.tree()));

    // Canonical form is canonical form of itself.
    var again = assertInstanceOf(Parser.Result.Matched.class, Parser.parse(source(canonical)));
    assertEquals(canonical, Canonical.of(again.tree()));

    // The formatter writes the same text for the file.
    Outcome<CanonicalText> formatted =
        Formatter.format("design.ae", design.getBytes(StandardCharsets.UTF_8));
    var done = assertInstanceOf(Outcome.Done.class, formatted, formatted.toString());
    assertEquals(canonical, ((CanonicalText) done.value()).text());
  }

  private static String syntaxFinding(SourceText source, Parser.Result.Failed failed) {
    String cause = failed.offset() == source.length() ? "unexpected_end" : "unexpected_character";
    SourceText.LineColumn at = source.lineColumn(failed.offset());
    return "AE1001 " + cause + " design.ae " + at.line() + ":" + at.column();
  }

  // The kinds ---------------------------------------------------------------------------------

  /// A member or a field as `kinds.txt` writes it, with the fields of a records member.
  private record Declared(
      String name, String type, boolean optional, List<String> words, List<Declared> fields) {}

  /// A read a kind declares, as `read <member> <feature|facet|composed> <name>` writes it.
  private record ReadLine(String member, String what, String target) {}

  /// A way a kind's lowerer goes about the reads through a member.
  private record LowererLine(String member, String way) {}

  /// An element kind of a case, in the order `kinds.txt` writes its lines.
  private record KindCase(
      String name,
      List<Declared> members,
      List<Declared> features,
      List<ReadLine> reads,
      List<LowererLine> lowerers) {
    Declared member(String named) {
      return members.stream()
          .filter(member -> member.name().equals(named))
          .findFirst()
          .orElseThrow();
    }
  }

  /// The kinds of a case by name, in the order they are written.
  private static Map<String, KindCase> declarations(Path directory) throws IOException {
    var kinds = new LinkedHashMap<String, KindCase>();
    if (!hasKinds(directory)) {
      return kinds;
    }

    KindCase current = null;
    for (String line : lines(directory, "kinds.txt")) {
      List<String> fields = List.of(line.split(" "));
      switch (fields.getFirst()) {
        case "kind" -> {
          current =
              new KindCase(
                  fields.get(1),
                  new ArrayList<>(),
                  new ArrayList<>(),
                  new ArrayList<>(),
                  new ArrayList<>());
          kinds.put(current.name(), current);
        }
        case "member" ->
            Objects.requireNonNull(current)
                .members()
                .add(declared(fields.subList(1, fields.size()), new ArrayList<>()));
        case "field" ->
            // A field belongs to the member of the name its line gives, which comes before it.
            Objects.requireNonNull(current)
                .member(fields.get(1))
                .fields()
                .add(declared(fields.subList(2, fields.size()), List.of()));
        case "feature" ->
            Objects.requireNonNull(current)
                .features()
                .add(declared(fields.subList(1, fields.size()), List.of()));
        case "read" ->
            Objects.requireNonNull(current)
                .reads()
                .add(new ReadLine(fields.get(1), fields.get(2), fields.get(3)));
        case "lowerer" ->
            Objects.requireNonNull(current)
                .lowerers()
                .add(new LowererLine(fields.get(1), fields.get(2)));
        default -> throw new AssertionError(line);
      }
    }

    return kinds;
  }

  /// A member or a field from `name type presence [values]`.
  private static Declared declared(List<String> fields, List<Declared> held) {
    return new Declared(
        fields.get(0),
        fields.get(1),
        fields.get(2).equals("optional"),
        fields.subList(3, fields.size()),
        held);
  }

  /// The kinds of a case as binding and the editor see them, each kind's members in the order
  /// `kinds.txt` writes them.
  private static Kinds kinds(Path directory) throws IOException {
    var kinds = new LinkedHashMap<String, Map<String, Kinds.Declared>>();
    declarations(directory)
        .forEach((name, kind) -> {
          var declared = new LinkedHashMap<String, Kinds.Declared>();
          for (Declared member : kind.members()) {
            declared.put(
                member.name(),
                new Kinds.Declared(
                    Kinds.Type.valueOf(member.type()),
                    member.optional(),
                    member.words(),
                    member.fields().stream()
                        .map(field ->
                            new Kinds.Field(
                                field.name(), Kinds.Type.valueOf(field.type()), field.words()))
                        .toList(),
                    false));
          }
          kinds.put(name, declared);
        });
    return TestSites.declaredKinds(Map.of(COMPONENT, kinds), Map.of());
  }

  /// A member or a field of `kinds.txt` as the API declares it.
  private static Member member(Declared declared) {
    var name = new Name(declared.name());
    Member member =
        switch (declared.type()) {
          case "CHOICE" -> Member.choice(name, declared.words().toArray(String[]::new));
          case "RECORDS" ->
              Member.records(
                  name,
                  declared.fields().stream().map(field -> member(field)).toArray(Member[]::new));
          case "ELEMENTS" -> Member.elements(name);
          default -> new Member(name, Member.Type.valueOf(declared.type()));
        };
    return declared.optional() ? Member.optional(member) : member;
  }

  private static Read read(ReadLine line) {
    var member = new Name(line.member());
    return switch (line.what()) {
      case "feature" -> new Read.OfFeature(member, new Name(line.target()));
      case "facet" -> new Read.OfFacet(member, new RoleName(line.target()));
      case "composed" -> new Read.OfComposedFacet(member, new RoleName(line.target()));
      default -> throw new AssertionError(line.what());
    };
  }

  // Binding -----------------------------------------------------------------------------------

  /// The files of a site: its block, the design and the data file the designs of the cases name.
  private static Map<String, byte[]> files(String design) {
    return Map.of(
        "site.ae", SITE.getBytes(StandardCharsets.UTF_8),
        "design.ae", design.getBytes(StandardCharsets.UTF_8),
        "data/routes/route3.txt", new byte[0]);
  }

  private static void binding(Path directory) throws IOException {
    List<String> actual =
        TestSites.check(files(text(directory, "design.ae")), kinds(directory)).stream()
            .map(MemberShapesConformanceTest::entry)
            .toList();
    List<String> expected =
        Files.exists(directory.resolve("findings.txt"))
            ? lines(directory, "findings.txt")
            : List.of();

    assertEquals(expected, actual);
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

  private static Site compiled(Path directory) throws IOException {
    Outcome<Site> compiled =
        TestSites.compile(files(text(directory, "design.ae")), kinds(directory));
    return (Site) assertInstanceOf(Outcome.Done.class, compiled, compiled.toString()).value();
  }

  // Reads -------------------------------------------------------------------------------------

  /// Answers each line of `reads.txt` with a block of its own, as a lowerer is given it, and holds
  /// the refusal of the element to the line: an answer that ends in `refused` is a call that
  /// refused the element, and any other is one that did not.
  private static void reads(Path directory) throws Exception {
    Site.Extension extension = compiled(directory).extensions().getFirst();
    KindCase kind = declarations(directory).get(extension.kind());

    for (String line : lines(directory, "reads.txt")) {
      String call = line.substring(0, line.indexOf(" | "));
      String answer = line.substring(line.indexOf(" | ") + 3);
      boolean refused = answer.endsWith(" refused");

      ElementBlock block = block(extension, kind);
      var received = new AtomicReference<Element>();
      TestGuards.lowerer(
              seen -> {
                received.set(seen);
                return List.of();
              })
          .lower(block);

      assertEquals(
          refused ? answer.substring(0, answer.length() - 8) : answer,
          ask(received.get(), call),
          line);
      assertEquals(refused, block.reads().log().refused(), line);
    }
  }

  /// The element as a lowerer is given it: every read its kind declares through a member the block
  /// holds has a value for each name of the member, and a read through one it leaves out has none.
  private static ElementBlock block(Site.Extension extension, KindCase kind) {
    var declared = kind.reads().stream().map(MemberShapesConformanceTest::read).toList();
    var features = new LinkedHashMap<Read.OfFeature, List<Value>>();
    var facets = new LinkedHashMap<Read.OfFacet, List<SortedMap<Position, Lowered.SetCell>>>();
    var composed =
        new LinkedHashMap<Read.OfComposedFacet, List<SortedMap<Position, Lowered.SetCell>>>();

    for (Read read : declared) {
      Site.MemberValue held = extension.members().get(read.member().text());
      if (held == null) {
        continue;
      }

      int names =
          held instanceof Site.MemberValue.ElementsValue(List<String> list) ? list.size() : 1;
      List<SortedMap<Position, Lowered.SetCell>> cells =
          Collections.nCopies(names, new TreeMap<Position, Lowered.SetCell>());
      switch (read) {
        case Read.OfFeature feature ->
            features.put(feature, Collections.nCopies(names, new Value.OfInteger(1)));
        case Read.OfFacet facet -> facets.put(facet, cells);
        case Read.OfComposedFacet facet -> composed.put(facet, cells);
        // A digest is a function of the model, so the engine gives it no value to note.
        case Read.OfDigest _ -> {}
      }
    }

    var reads = new ElementBlock.Reads(declared, features, facets, composed, new ReadLog());
    return new ElementBlock(
        extension,
        kind.members().stream().map(MemberShapesConformanceTest::member).toList(),
        reads,
        Map.of(),
        new Digests(List.of(extension), Map.of()));
  }

  /// One call of a chain such as `record(stretches, 1).integer(from)`.
  ///
  /// @param method the method's name
  /// @param arguments the arguments as `reads.txt` writes them, a call among them written whole
  private record Call(String method, List<String> arguments) {}

  /// The calls of a chain, in order.
  private static List<Call> chain(String text) {
    var calls = new ArrayList<Call>();
    int at = 0;
    while (at < text.length()) {
      int open = text.indexOf('(', at);
      int depth = 0;
      int close = open;
      for (int i = open; i < text.length(); i++) {
        if (text.charAt(i) == '(') depth++;
        if (text.charAt(i) == ')' && --depth == 0) {
          close = i;
          break;
        }
      }

      calls.add(new Call(text.substring(at, open), arguments(text.substring(open + 1, close))));
      at = close + 1;
      if (at < text.length() && text.charAt(at) == '.') at++;
    }

    return calls;
  }

  /// The arguments of a call, split at the commas that are not inside a call of their own.
  private static List<String> arguments(String text) {
    var arguments = new ArrayList<String>();
    int depth = 0;
    int from = 0;
    for (int i = 0; i < text.length(); i++) {
      if (text.charAt(i) == '(') depth++;
      if (text.charAt(i) == ')') depth--;
      if (text.charAt(i) == ',' && depth == 0) {
        arguments.add(text.substring(from, i).trim());
        from = i + 1;
      }
    }
    if (!text.isBlank()) arguments.add(text.substring(from).trim());

    return arguments;
  }

  /// What a call of `Element`, or a chain that goes on with the `RecordValue` it gives, answers, as
  /// `reads.txt` writes an answer: a value, or the name of the exception the call throws.
  private static String ask(Element element, String call) {
    List<Call> calls = chain(call);
    try {
      Object result = onElement(element, calls.getFirst());
      for (Call next : calls.subList(1, calls.size())) {
        result = onRecord(element, (RecordValue) result, next);
      }
      return text(result);
    } catch (RuntimeException thrown) {
      return thrown.getClass().getSimpleName();
    }
  }

  /// What a call on the element gives.
  private static Object onElement(Element element, Call call) {
    List<String> arguments = call.arguments();
    Name member = arguments.isEmpty() ? null : name(arguments.getFirst());
    return switch (call.method() + "/" + arguments.size()) {
      case "has/1" -> element.has(member);
      case "choice/1" -> element.choice(member);
      case "count/1" -> element.count(member);
      case "record/2" -> element.record(member, Integer.parseInt(arguments.get(1)));
      case "box/1" -> element.box(member);
      case "integer/1" -> element.integer(member);
      case "resourceId/1" -> element.resourceId(member);
      case "element/1" -> element.element(member).text();
      case "element/2" -> element.element(member, Integer.parseInt(arguments.get(1))).text();
      case "dataFile/1" -> element.dataFile(member);
      case "feature/2" -> element.feature(member, name(arguments.get(1)));
      case "feature/3" ->
          element.feature(member, Integer.parseInt(arguments.get(1)), name(arguments.get(2)));
      case "facet/2" -> element.facet(member, role(arguments.get(1)));
      case "facet/3" ->
          element.facet(member, Integer.parseInt(arguments.get(1)), role(arguments.get(2)));
      case "composedFacet/2" -> element.composedFacet(member, role(arguments.get(1)));
      case "composedFacet/3" ->
          element.composedFacet(member, Integer.parseInt(arguments.get(1)), role(arguments.get(2)));
      default -> throw new AssertionError(call);
    };
  }

  /// What a call on a record gives, with `self` standing for the record and a call among the
  /// arguments made on the element.
  private static Object onRecord(Element element, RecordValue record, Call call) {
    List<String> arguments = call.arguments();
    return switch (call.method() + "/" + arguments.size()) {
      case "box/1" -> record.box(name(arguments.getFirst()));
      case "integer/1" -> record.integer(name(arguments.getFirst()));
      case "resourceId/1" -> record.resourceId(name(arguments.getFirst()));
      case "choice/1" -> record.choice(name(arguments.getFirst()));
      case "hashCode/0" -> record.hashCode();
      case "toString/0" -> record.toString();
      case "equals/1" ->
          record.equals(
              arguments.getFirst().equals("self")
                  ? record
                  : onElement(element, chain(arguments.getFirst()).getFirst()));
      default -> throw new AssertionError(call);
    };
  }

  /// A value as `reads.txt` writes an answer: `view` for a record, a box as `x,y,z..x,y,z`, a
  /// buffer as `bytes`, and `served` for a facet or a feature a publisher gave.
  private static String text(Object value) {
    return switch (value) {
      case RecordValue _ -> "view";
      case Box box -> position(box.min()) + ".." + position(box.max());
      case ByteBuffer _ -> "bytes";
      case Facet _, Value _ -> "served";
      default -> String.valueOf(value);
    };
  }

  private static String position(Position at) {
    return at.x() + "," + at.y() + "," + at.z();
  }

  private static Name name(String text) {
    return text.equals("null") ? null : new Name(text);
  }

  private static RoleName role(String text) {
    return text.equals("null") ? null : new RoleName(text);
  }

  // The editor --------------------------------------------------------------------------------

  /// Answers the queries of `editor.txt` against a compile of the design and the kinds.
  private static void editor(Path directory) throws IOException {
    var editor = new Editor(directory);
    for (String line : lines(directory, "editor.txt")) {
      String query = line.substring(0, line.indexOf(" | "));
      String expected = line.substring(line.indexOf(" | ") + 3);

      assertEquals(expected, editor.ask(query), line);
    }
  }

  /// The queries of `editor.txt`, answered by the editor's queries over a compile of the design.
  private static final class Editor {
    private final Path directory;
    private final String design;
    private final EditorQueries queries;

    /// The design is edited with a blank line before the closing brace, where the cursor stands
    /// when the editor is asked for the members the block does not hold, and with an empty value
    /// for each member a hover asks about that the design does not hold, since a hover needs the
    /// member's name in the file.
    Editor(Path directory) throws IOException {
      this.directory = directory;
      var asked = new StringBuilder();
      for (String line : lines(directory, "editor.txt")) {
        List<String> query = List.of(line.substring(0, line.indexOf(" | ")).split(" "));
        if (query.getFirst().equals("hover")
            && !text(directory, "design.ae").contains(query.get(1) + " =")) {
          asked.append("  ").append(query.get(1)).append(" = []\n");
        }
      }

      String written = text(directory, "design.ae");
      this.design = written.substring(0, written.lastIndexOf('}')) + asked + "  \n}\n";
      this.queries = queries();
    }

    private EditorQueries queries() throws IOException {
      var kinds = new ArrayList<EditorResult.Kind>();
      declarations(directory)
          .forEach((name, kind) -> {
            var types = new LinkedHashMap<String, String>();
            var optional = new TreeSet<String>();
            var choices = new LinkedHashMap<String, List<String>>();
            var fields = new LinkedHashMap<String, List<EditorResult.Field>>();
            for (Declared member : kind.members()) {
              types.put(member.name(), member.type());
              if (member.optional()) {
                optional.add(member.name());
              }
              if (member.type().equals("CHOICE")) {
                choices.put(member.name(), member.words());
              }
              if (member.type().equals("RECORDS")) {
                fields.put(
                    member.name(),
                    member.fields().stream()
                        .map(field ->
                            new EditorResult.Field(field.name(), field.type(), field.words()))
                        .toList());
              }
            }
            kinds.add(
                new EditorResult.Kind(
                    COMPONENT,
                    name,
                    types,
                    kind.features().stream()
                        .map(feature -> new EditorResult.Feature(feature.name(), feature.type()))
                        .toList(),
                    kind.reads().stream().map(Editor::kindRead).toList(),
                    Optional.empty(),
                    optional,
                    choices,
                    fields));
          });

      var status =
          new EditorResult.Status(
              new EditorResult.Stored.Unselected(),
              new EditorResult.Stored.Unselected(),
              List.of());
      return new EditorQueries(
          new EditorResult(
              List.of(),
              Map.of(
                  "site.ae", new EditorResult.Source(SITE.getBytes(StandardCharsets.UTF_8)),
                  "design.ae", new EditorResult.Source(design.getBytes(StandardCharsets.UTF_8))),
              List.of(),
              Optional.empty(),
              Optional.of(new EditorResult.Metadata(kinds, Map.of(), List.of())),
              Optional.empty(),
              status));
    }

    private static EditorResult.KindRead kindRead(ReadLine read) {
      EditorResult.ReadKind kind =
          switch (read.what()) {
            case "feature" -> EditorResult.ReadKind.FEATURE;
            case "facet" -> EditorResult.ReadKind.FACET;
            default -> EditorResult.ReadKind.COMPOSED_FACET;
          };
      return new EditorResult.KindRead(read.member(), kind, read.target());
    }

    String ask(String query) {
      List<String> words = List.of(query.split(" "));
      return switch (words.get(0) + " " + words.get(1)) {
        case "completion members" -> members();
        case "completion choice" -> choice(words.get(2));
        case "completion elements" -> elements();
        default -> {
          if (words.getFirst().equals("references")) {
            yield references(words.get(1));
          }
          if (words.getFirst().equals("hover")) {
            yield hover(words.get(1));
          }
          throw new AssertionError(query);
        }
      };
    }

    /// The members the first block does not hold, from the cursor on the blank line before its
    /// closing brace.
    private String members() {
      int cursor = design.lastIndexOf("  \n}") + 2;
      return queries.completion("design.ae", cursor).stream()
          .map(item -> item.label() + "/" + item.detail())
          .collect(Collectors.joining(" "));
    }

    /// The words of a choice, from the cursor at the start of the member's value, a word.
    private String choice(String member) {
      int cursor = design.indexOf(member + " = ") + (member + " = ").length();
      return queries.completion("design.ae", cursor).stream()
          .map(item -> item.label() + "/" + kind(item.kind()) + "/" + item.detail())
          .collect(Collectors.joining(" "));
    }

    private static int kind(EditorQuery.CompletionKind kind) {
      assertEquals(EditorQuery.CompletionKind.CHOICE, kind);
      return 20;
    }

    /// The elements of the design, from the cursor at the start of the first name in the first list
    /// of names, a word.
    private String elements() {
      int cursor = design.indexOf('[') + 1;
      return queries.completion("design.ae", cursor).stream()
          .map(item -> item.label() + "/" + elementKind(item.kind()) + "/" + item.detail())
          .collect(Collectors.joining(" "));
    }

    private static int elementKind(EditorQuery.CompletionKind kind) {
      assertEquals(EditorQuery.CompletionKind.ELEMENT, kind);
      return 18;
    }

    /// The places of the strings that name the element, found from its declaration.
    private String references(String element) {
      int declaration = design.indexOf(" " + element + " {") + 1;
      String places =
          queries.references("design.ae", declaration, EditorQuery.Declaration.OMIT).stream()
              .map(range -> lineColumn(range.start()))
              .collect(Collectors.joining(" "));
      return places.isEmpty() ? "-" : places;
    }

    private String lineColumn(int offset) {
      int line = (int) design.substring(0, offset).chars().filter(c -> c == '\n').count() + 1;
      return line + ":" + (offset - design.lastIndexOf('\n', offset - 1));
    }

    /// A member's type, presence and, for a choice, words and, for a records member, fields, as
    /// `editor.txt` writes them.
    private String hover(String member) {
      var doc = queries.hover("design.ae", design.indexOf(member + " =")).orElseThrow().doc();
      String title = doc.title();
      String type = title.substring(title.indexOf(": ") + 2, title.indexOf(" ("));
      String presence = title.contains("(optional)") ? "optional" : "required";
      String words =
          doc.sections().stream()
              .filter(section -> section.heading().equals("Values"))
              .findFirst()
              .map(section -> " values=" + String.join(",", section.items()))
              .orElse("");
      String fields =
          doc.sections().stream()
              .filter(section -> section.heading().equals("Fields"))
              .findFirst()
              .map(section -> " fields=" + String.join(",", section.items()).replace(": ", ":"))
              .orElse("");
      return "type=" + type + " presence=" + presence + words + fields;
    }
  }

  // Lowering ----------------------------------------------------------------------------------

  /// Lowers the elements of the design with lowerers that read as each kind's `lowerer` lines say,
  /// and compares what each element lowered to and the order of the calls with `lowering.txt`.
  ///
  /// A kind whose lowerer reads a facet that comes out unsettled is judged against a site that has
  /// an element besides the design's, which sets the ground the publisher stands on after the
  /// publisher's candidate was made. That element is no part of the case: it is left out of the
  /// answers.
  private static void lowering(Path directory) throws IOException {
    Site designed = compiled(directory);
    Map<String, KindCase> kinds = declarations(directory);
    boolean grounded =
        kinds.values().stream()
            .anyMatch(
                kind -> kind.lowerers().stream().anyMatch(line -> line.way().equals("unsettled")));

    var called = new ArrayList<String>();
    var registrations = new ArrayList<Registration>();
    kinds.values().forEach(kind -> registrations.add(registration(kind, called, grounded)));

    var extensions = new ArrayList<>(designed.extensions());
    if (grounded) {
      registrations.add(groundRegistration());
      extensions.add(
          new Site.Extension(
              GROUND,
              new Place.Position("design.ae", 1, 1),
              COMPONENT,
              GROUND_KIND,
              Map.of(),
              Map.of()));
    }

    var site =
        new Site(
            designed.dimension(), designed.bounds(), List.of(), extensions, List.of(), List.of());
    List<Lowered> lowered = Lowering.lower(registrations, inputs(site));

    var actual = new ArrayList<String>();
    for (Lowered element : lowered) {
      String name = element.element().name();
      if (name.equals(GROUND)) {
        continue;
      }
      actual.add(
          name
              + (element instanceof Lowered.Unresolved unresolved
                  ? " AE3003 " + cause(unresolved)
                  : " lowered"));
    }
    actual.add("order: " + (called.isEmpty() ? "-" : String.join(" ", called)));

    assertEquals(lines(directory, "lowering.txt"), actual);
  }

  private static String cause(Lowered.Unresolved unresolved) {
    assertEquals(1, unresolved.causes().size(), unresolved.toString());
    Cause cause = unresolved.causes().getFirst();
    return cause.text();
  }

  private static Registration registration(KindCase kind, List<String> called, boolean grounded) {
    Lowerer lowerer =
        (Lowerer)
            Proxy.newProxyInstance(
                Lowerer.class.getClassLoader(),
                new Class<?>[] {Lowerer.class},
                // A checked exception thrown from here reaches the engine as the cause of an
                // undeclared throwable, as it does from a component's class file.
                (proxy, method, args) -> run(kind, (Element) args[0], called, grounded));
    return new Registration(
        kind.name(),
        COMPONENT,
        kind.members().stream().map(MemberShapesConformanceTest::member).toList(),
        kind.features().stream().map(MemberShapesConformanceTest::member).toList(),
        kind.reads().stream().map(MemberShapesConformanceTest::read).toList(),
        new Lowers.Forms(TestGuards.lowerer(lowerer)),
        roles());
  }

  private static SortedMap<String, Role> roles() {
    var roles = new TreeMap<String, Role>();
    roles.put(FRAME.name().text(), FRAME);
    return roles;
  }

  /// The kind of the element that sets the ground a published facet stands on.
  private static Registration groundRegistration() {
    Lowerer lowerer =
        _ ->
            List.of(
                new Form.Solid(new Box(new Position(0, 2, 0), new Position(0, 3, 0)), part(FRAME)));
    return new Registration(
        GROUND_KIND,
        COMPONENT,
        List.of(),
        List.of(),
        List.of(),
        new Lowers.Forms(TestGuards.lowerer(lowerer)),
        roles());
  }

  private static Part part(Role role) {
    return Part.of(role, "p", new BlockState(STONE, Map.of()));
  }

  /// The forms of an element whose lowerer reads as its kind's lines say. A read the block's member
  /// allows is made, one through a member the block leaves out is made only as the way says, and
  /// the lowerer then returns its kind's features, and the stamp of a kind that has no line when
  /// the case has an unsettled facet to read.
  private static List<Form> run(
      KindCase kind, Element element, List<String> called, boolean grounded) throws Exception {
    called.add(element.name().text());

    for (LowererLine line : kind.lowerers()) {
      Declared member = kind.member(line.member());
      boolean held = !member.optional() || element.has(new Name(member.name()));
      if (held) {
        readThrough(element, kind, member);
        continue;
      }

      switch (line.way()) {
        case "checks" -> {}
        case "reads", "unsettled" -> readThrough(element, kind, member);
        case "catches" -> tryRead(element, kind, member);
        case "nulls" -> {
          tryRead(element, kind, member);
          return null;
        }
        case "checked" -> {
          tryRead(element, kind, member);
          throw new java.io.IOException("a checked failure");
        }
        case "errors" -> {
          tryRead(element, kind, member);
          throw new AssertionError("an error");
        }
        case "foreign" -> {
          tryRead(element, kind, member);
          return List.of(
              new Form.Solid(new Box(new Position(1, 1, 1), new Position(1, 1, 1)), part(FOREIGN)));
        }
        default -> throw new AssertionError(line.way());
      }
    }

    var forms = new ArrayList<Form>();
    kind.features()
        .forEach(feature -> forms.add(new Form.Feature(new Name(feature.name()), value(feature))));
    if (grounded && kind.lowerers().isEmpty()) {
      // The ground below (0, 9, 0) is the stone of the snapshot at y 1 for the candidate of this
      // element and the stone another element sets above it for its resolution.
      forms.add(
          new Form.Stamp(
              new Anchor.GroundBelow(new Anchor.At(new Position(0, 9, 0)), List.of()),
              0,
              Map.of(new Position(0, 1, 0), part(FRAME))));
    }
    return forms;
  }

  private static Value value(Declared feature) {
    return switch (feature.type()) {
      case "BOX" -> new Value.OfBox(new Box(new Position(0, 0, 0), new Position(0, 0, 0)));
      case "RESOURCE_ID" -> new Value.OfResourceId(STONE);
      default -> new Value.OfInteger(1);
    };
  }

  /// The reads of the kind through a member: a list is counted, and each of its names read.
  private static void readThrough(Element element, KindCase kind, Declared member) {
    var name = new Name(member.name());
    boolean list = member.type().equals("ELEMENTS");
    int count = list ? element.count(name) : 1;

    for (int index = 0; index < count; index++) {
      for (ReadLine line : kind.reads()) {
        if (line.member().equals(member.name())) {
          readOne(element, name, list, index, line);
        }
      }
    }
  }

  private static void readOne(
      Element element, Name member, boolean list, int index, ReadLine line) {
    switch (read(line)) {
      case Read.OfFeature feature when list -> element.feature(member, index, feature.feature());
      case Read.OfFeature feature -> element.feature(member, feature.feature());
      case Read.OfFacet facet when list -> element.facet(member, index, facet.role());
      case Read.OfFacet facet -> element.facet(member, facet.role());
      case Read.OfComposedFacet facet when list ->
          element.composedFacet(member, index, facet.role());
      case Read.OfComposedFacet facet -> element.composedFacet(member, facet.role());
      case Read.OfDigest _ when list -> element.digestOf(member, index);
      case Read.OfDigest _ -> element.digestOf(member);
    }
  }

  /// The reads through a member made by a lowerer that catches the failure of the ones it cannot
  /// make and carries on.
  private static void tryRead(Element element, KindCase kind, Declared member) {
    try {
      readThrough(element, kind, member);
    } catch (IllegalStateException absent) {
      assertTrue(absent.getMessage().contains(member.name()), absent.getMessage());
    }
  }

  /// A lowering of the site against a stored snapshot of one chunk, stone at y 0 and 1 and air
  /// above, and a registry dump that lists both blocks.
  private static Lowering.Inputs inputs(Site site) {
    var palette =
        List.<Content>of(new Content.Plain(STONE, Map.of()), new Content.Plain(AIR, Map.of()));
    var chunk =
        new SnapshotChunk.Ok(
            new ChunkPos(0, 0),
            palette,
            List.of(new SnapshotChunk.Run(0, 512), new SnapshotChunk.Run(1, 256 * 14)));
    var snapshot =
        new StoredSnapshot(
            "minecraft:overworld", 0, 0, 16, new Snapshot.Area(0, 0, 1, 1), List.of(chunk));

    var none = new Registry.States(Map.of(), Map.of());
    var blocks = new TreeMap<String, Registry.Family>();
    blocks.put(STONE, RegistryFixtures.family(none));
    blocks.put(AIR, RegistryFixtures.family(none));
    var registry = new Registry("1.20.1", Map.of("minecraft", "1.20.1"), blocks);

    return new Lowering.Inputs(site, snapshot, registry, Map.of(), Map.of(), Map.of());
  }
}
