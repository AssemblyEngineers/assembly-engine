package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Kinds;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.language.TestSites;
import org.assemblyengine.engine.language.syntax.Canonical;
import org.assemblyengine.engine.language.syntax.Parser;
import org.assemblyengine.engine.language.syntax.SourceText;
import org.assemblyengine.engine.language.syntax.Syntax;
import org.assemblyengine.engine.language.syntax.Utf8;
import org.assemblyengine.engine.plan.cells.CellPlanner;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.core.Conditions;
import org.assemblyengine.engine.plan.core.FamilyDeclarations;
import org.assemblyengine.engine.plan.core.Reports;
import org.assemblyengine.engine.plan.core.Rules;
import org.assemblyengine.engine.plan.element.Digests;
import org.assemblyengine.engine.plan.element.ElementBlock;
import org.assemblyengine.engine.plan.lower.Lowering;
import org.assemblyengine.engine.registry.DigestCaseKinds;
import org.assemblyengine.engine.registry.Lowers;
import org.assemblyengine.engine.registry.Registration;
import org.assemblyengine.engine.registry.TestGuards;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.report.Report;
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

/// Runs the design cases of the element digests fixtures through the engine: each design is read
/// and bound against the kinds of its `kinds.txt`, registered in a test component, and lowered. The
/// lowerer of the element a call of `digests.txt` names makes the call, a rule or a report
/// contributor of the plan makes the calls written with `rule ` or `contributor `, and the answers,
/// the findings and the order of the lowerers are compared with the case.
///
/// An answer that a case writes with `refused` after the exception is the exception the call
/// throws. That the engine refuses the element at that call is what the `lowering.txt` of the case
/// shows, and what the unit tests of the element show for each call.
class ElementDigestsConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "element-digests");
  private static final String COMPONENT = "fixture.digests";
  private static final String SITE =
      "site test { language = 1 dimension = \"minecraft:overworld\" "
          + "bounds = { min = [-64, -64, -64] max = [63, 319, 63] } uses = [\""
          + COMPONENT
          + "\"] }\n";
  private static final Role BODY =
      new Role(new RoleName("digests:body"), SpatialClass.BODY, Scope.UNSCOPED);
  private static final BlockState DIRT = new BlockState("minecraft:dirt", Map.of());

  /// Cases whose design a list stands in a field of a record in, which binding refuses since a
  /// field is a scalar or a box. They are read from the tree of the design, with no binding and no
  /// lowering, and still go through the engine's text of a member and its digest.
  private static final Set<String> READ_FROM_THE_TREE = Set.of("own-long-list-in-record");

  /// Who makes a call of `digests.txt`.
  private enum Caller {
    LOWERER(""),
    RULE("rule "),
    CONTRIBUTOR("contributor ");

    final String prefix;

    Caller(String prefix) {
      this.prefix = prefix;
    }
  }

  /// A line of `digests.txt`.
  ///
  /// @param text the line's call, with its prefix
  /// @param caller who makes it
  /// @param method `digest`, `digestOf` or `dataFileDigest`
  /// @param arguments the call's arguments, the element first
  /// @param expected the answer the case gives
  private record Line(
      String text, Caller caller, String method, List<String> arguments, String expected) {
    String element() {
      return arguments.getFirst();
    }
  }

  @TestFactory
  Stream<DynamicTest> everyCase() throws IOException {
    List<Path> cases = designCases();
    assertFalse(cases.isEmpty(), "the element digests fixtures hold no design case");

    return cases.stream().map(directory -> dynamicTest(name(directory), () -> run(directory)));
  }

  @Test
  void theCasesReadFromTheTreeAreCasesAndNeedNoLoweringOrFile() throws IOException {
    var names = new TreeSet<String>();
    for (Path directory : designCases()) {
      names.add(name(directory));
    }

    assertTrue(names.containsAll(READ_FROM_THE_TREE));
    for (String name : READ_FROM_THE_TREE) {
      assertFalse(Files.exists(FIXTURES.resolve(name).resolve("lowering.txt")), name);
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

  private static String name(Path directory) {
    return directory.getFileName().toString();
  }

  private static List<String> lines(Path directory, String file) throws IOException {
    return Files.readAllLines(directory.resolve(file), StandardCharsets.UTF_8);
  }

  private static SourceText source(String text) {
    var decoded = Utf8.decode("design.ae", text.getBytes(StandardCharsets.UTF_8));
    return assertInstanceOf(Utf8.Decoded.Valid.class, decoded).source();
  }

  // The case --------------------------------------------------------------------------------

  private static void run(Path directory) throws IOException, LoweringRefusal {
    List<DigestCaseKinds.Kind> kinds = DigestCaseKinds.parse(directory.resolve("kinds.txt"));
    String design = Files.readString(directory.resolve("design.ae"), StandardCharsets.UTF_8);
    Syntax.FileTree tree =
        assertInstanceOf(Parser.Result.Matched.class, Parser.parse(source(design))).tree();
    Map<String, byte[]> data = dataFiles(directory);
    List<Line> calls = calls(directory);

    var answers = new LinkedHashMap<String, String>();
    List<String> order = new ArrayList<>();
    List<Lowered> lowered = List.of();
    Site site;
    if (READ_FROM_THE_TREE.contains(name(directory))) {
      site = siteOf(tree, kinds);
      readDirectly(site, kinds, data, calls, answers);
    } else {
      site = bound(design, directory, kinds, tree, data);
      lowered = lower(site, kinds, data, calls, answers, order);
      plan(site, lowered, kinds, data, calls, answers);
    }

    for (Line line : calls) {
      assertEquals(line.expected(), answers.get(line.text()), line.text());
    }
    if (Files.exists(directory.resolve("lowering.txt"))) {
      assertEquals(lines(directory, "lowering.txt"), lowering(site, lowered, order));
    }
  }

  /// The files of the case's `data/` directory, by path relative to the site.
  private static Map<String, byte[]> dataFiles(Path directory) throws IOException {
    var data = new TreeMap<String, byte[]>(CodePointOrder.INSTANCE);
    Path root = directory.resolve("data");
    if (Files.isDirectory(root)) {
      try (Stream<Path> walk = Files.walk(root)) {
        for (Path file : walk.filter(Files::isRegularFile).toList()) {
          data.put(
              "data/" + root.relativize(file).toString().replace('\\', '/'),
              Files.readAllBytes(file));
        }
      }
    }

    return data;
  }

  /// The lines of `digests.txt`, none for a case without it.
  private static List<Line> calls(Path directory) throws IOException {
    var calls = new ArrayList<Line>();
    if (!Files.exists(directory.resolve("digests.txt"))) {
      return calls;
    }

    for (String line : lines(directory, "digests.txt")) {
      String call = line.substring(0, line.indexOf(" | "));
      String expected = line.substring(line.indexOf(" | ") + 3).replace(" refused", "");
      Caller caller = Caller.LOWERER;
      for (Caller each : Caller.values()) {
        if (!each.prefix.isEmpty() && call.startsWith(each.prefix)) {
          caller = each;
        }
      }

      String bare = call.substring(caller.prefix.length());
      int open = bare.indexOf('(');
      List<String> arguments =
          Stream.of(bare.substring(open + 1, bare.length() - 1).split(","))
              .map(String::trim)
              .toList();
      calls.add(new Line(call, caller, bare.substring(0, open), arguments, expected));
    }

    return calls;
  }

  // The site -------------------------------------------------------------------------------

  /// The design bound against the kinds, which must read without a finding.
  private static Site bound(
      String design,
      Path directory,
      List<DigestCaseKinds.Kind> kinds,
      Syntax.FileTree tree,
      Map<String, byte[]> data) {
    var files = new HashMap<String, byte[]>(data);
    files.put("site.ae", SITE.getBytes(StandardCharsets.UTF_8));
    files.put("design.ae", design.getBytes(StandardCharsets.UTF_8));

    Outcome<Site> compiled = TestSites.compile(files, declared(kinds, tree));
    return (Site)
        assertInstanceOf(Outcome.Done.class, compiled, name(directory) + ": " + compiled).value();
  }

  /// The kinds as binding sees them. A part kind also holds its `on` and `slot`, and a records
  /// member holds the fields its records give.
  private static Kinds declared(List<DigestCaseKinds.Kind> kinds, Syntax.FileTree tree) {
    var byKind = new TreeMap<String, Map<String, Kinds.Declared>>();
    for (DigestCaseKinds.Kind kind : kinds) {
      if (kind.kernel()) {
        continue;
      }

      var members = new TreeMap<String, Kinds.Declared>();
      for (DigestCaseKinds.Declared member : kind.members()) {
        Kinds.Type type = Kinds.Type.valueOf(member.type());
        List<Kinds.Field> fields =
            type == Kinds.Type.RECORDS ? fieldsOf(tree, member.name()) : List.of();
        members.put(
            member.name(), new Kinds.Declared(type, member.optional(), List.of(), fields, false));
      }
      if (kind.part()) {
        members.put("on", Kinds.Declared.required(Kinds.Type.ELEMENT));
        members.put("slot", Kinds.Declared.required(Kinds.Type.SLOT));
      }
      byKind.put(kind.name(), members);
    }

    return TestSites.declaredKinds(Map.of(COMPONENT, byKind), Map.of());
  }

  /// The members of the records every block of the design gives a records member, each of the type
  /// its value has in the first record: an integer, a choice of the words the records give it, or a
  /// box.
  private static List<Kinds.Field> fieldsOf(Syntax.FileTree tree, String member) {
    var fields = new LinkedHashMap<String, Kinds.Type>();
    var words = new LinkedHashMap<String, Set<String>>();
    for (Syntax.Value value : valuesOf(tree, member)) {
      for (Syntax.Value record : ((Syntax.ListValue) value).items()) {
        for (Syntax.Entry entry : ((Syntax.RecordValue) record).entries()) {
          if (entry instanceof Syntax.Member field) {
            String name = field.name().text();
            switch (field.value()) {
              case Syntax.IntegerValue _ -> fields.putIfAbsent(name, Kinds.Type.INTEGER);
              case Syntax.StringValue string -> {
                fields.putIfAbsent(name, Kinds.Type.CHOICE);
                words.computeIfAbsent(name, _ -> new LinkedHashSet<>()).add(string.text());
              }
              case Syntax.WordValue word -> {
                fields.putIfAbsent(name, Kinds.Type.CHOICE);
                words.computeIfAbsent(name, _ -> new LinkedHashSet<>()).add(word.text());
              }
              case Syntax.NumberValue _ -> fields.putIfAbsent(name, Kinds.Type.NUMBER);
              case Syntax.Placeholder _ -> throw new AssertionError("expected an ordinary design");
              case Syntax.ListValue _, Syntax.RecordValue _ ->
                  fields.putIfAbsent(name, Kinds.Type.BOX);
            }
          }
        }
      }
    }

    var declared = new ArrayList<Kinds.Field>();
    fields.forEach((name, type) ->
        declared.add(new Kinds.Field(name, type, List.copyOf(words.getOrDefault(name, Set.of())))));
    return declared;
  }

  private static List<Syntax.Value> valuesOf(Syntax.FileTree tree, String member) {
    var values = new ArrayList<Syntax.Value>();
    for (Syntax.FileItem item : tree.items()) {
      if (item instanceof Syntax.Block block) {
        for (Syntax.Entry entry : block.body().entries()) {
          if (entry instanceof Syntax.Member found && found.name().text().equals(member)) {
            values.add(found.value());
          }
        }
      }
    }

    return values;
  }

  /// The elements of a design read from its tree: each block of an extension kind with the text of
  /// each member that canonical form gives it, and no value, since binding refuses the design.
  private static Site siteOf(Syntax.FileTree tree, List<DigestCaseKinds.Kind> kinds) {
    var extensions = new ArrayList<Site.Extension>();
    for (Syntax.FileItem item : tree.items()) {
      if (item instanceof Syntax.Block block
          && kinds.stream()
              .anyMatch(kind -> !kind.kernel() && kind.name().equals(block.type().text()))) {
        var texts = new TreeMap<String, String>(CodePointOrder.INSTANCE);
        for (Syntax.Entry entry : block.body().entries()) {
          if (entry instanceof Syntax.Member member) {
            texts.put(member.name().text(), Canonical.memberText(member));
          }
        }
        extensions.add(
            new Site.Extension(
                block.name().text(),
                new Place.Position("design.ae", 1, 1),
                COMPONENT,
                block.type().text(),
                Map.of(),
                texts));
      }
    }

    return new Site(
        "minecraft:overworld",
        new Box(new Position(0, 0, 0), new Position(15, 15, 15)),
        List.of(),
        extensions,
        List.of(),
        List.of());
  }

  // The calls ------------------------------------------------------------------------------

  private static Name name(String text) {
    return text.equals("null") ? null : new Name(text);
  }

  /// What a call of the digest API answers: 64 lowercase hexadecimal digits, or the simple name of
  /// the exception it throws.
  private static String ask(Element element, Line line) {
    List<String> arguments = line.arguments();
    try {
      ByteBuffer digest =
          switch (line.method() + "/" + arguments.size()) {
            case "digest/1" -> element.digest();
            case "digestOf/2" -> element.digestOf(name(arguments.get(1)));
            case "digestOf/3" ->
                element.digestOf(name(arguments.get(1)), Integer.parseInt(arguments.get(2)));
            case "dataFileDigest/2" -> element.dataFileDigest(name(arguments.get(1)));
            default -> throw new AssertionError(line.text());
          };
      byte[] bytes = new byte[digest.remaining()];
      digest.get(bytes);
      return HexFormat.of().formatHex(bytes);
    } catch (RuntimeException thrown) {
      return thrown.getClass().getSimpleName();
    }
  }

  /// Answers the calls of the lowerers of a design read from its tree, as the lowerer of the
  /// element named would.
  private static void readDirectly(
      Site site,
      List<DigestCaseKinds.Kind> kinds,
      Map<String, byte[]> data,
      List<Line> calls,
      Map<String, String> answers)
      throws LoweringRefusal {
    var digests = new Digests(site.extensions(), data);
    for (Site.Extension extension : site.extensions()) {
      DigestCaseKinds.Kind kind = kind(kinds, extension.kind());
      var block = ElementBlock.ofRule(extension, members(kind), kind.reads(), digests, data);
      TestGuards.lowerer(
              element -> {
                answer(element, kind, calls, answers, new ArrayList<>(), Caller.LOWERER);
                return List.of();
              })
          .lower(block);
    }
  }

  private static DigestCaseKinds.Kind kind(List<DigestCaseKinds.Kind> kinds, String name) {
    return kinds.stream().filter(kind -> kind.name().equals(name)).findFirst().orElseThrow();
  }

  /// The members of a kind as the API declares them. A records member has the fields the engine
  /// does not need to read a digest.
  private static List<Member> members(DigestCaseKinds.Kind kind) {
    return kind.members().stream().map(member -> member.member(List.of())).toList();
  }

  // Lowering -------------------------------------------------------------------------------

  /// Lowers the site through a component whose lowerers answer the calls of their elements and set
  /// one cell each, and notes the order the lowerers are called in.
  private static List<Lowered> lower(
      Site site,
      List<DigestCaseKinds.Kind> kinds,
      Map<String, byte[]> data,
      List<Line> calls,
      Map<String, String> answers,
      List<String> order) {
    var registrations = new ArrayList<Registration>();
    for (DigestCaseKinds.Kind kind : kinds) {
      if (!kind.kernel()) {
        registrations.add(registration(site, kind, calls, answers, order));
      }
    }

    return Lowering.lower(
        registrations, new Lowering.Inputs(site, snapshot(), registry(), data, Map.of(), Map.of()));
  }

  private static Registration registration(
      Site site,
      DigestCaseKinds.Kind kind,
      List<Line> calls,
      Map<String, String> answers,
      List<String> order) {
    Lowers lowers =
        kind.part()
            ? new Lowers.Parts(
                TestGuards.partLowerer(element -> {
                  answer(element, kind, calls, answers, order, Caller.LOWERER);
                  return Map.of();
                }))
            : new Lowers.Forms(
                TestGuards.lowerer(element -> {
                  answer(element, kind, calls, answers, order, Caller.LOWERER);
                  return List.of(solid(site, element.name().text()));
                }));

    var roles = new TreeMap<String, Role>(CodePointOrder.INSTANCE);
    roles.put(BODY.name().text(), BODY);
    return new Registration(
        kind.name(), COMPONENT, members(kind), List.of(), kind.reads(), lowers, roles);
  }

  /// Makes the calls of the caller for the element, and notes a lowerer's call. A lowerer first
  /// does what its kind's `lowerer` lines say of it.
  private static void answer(
      Element element,
      DigestCaseKinds.Kind kind,
      List<Line> calls,
      Map<String, String> answers,
      List<String> order,
      Caller caller) {
    String name = element.name().text();
    if (caller == Caller.LOWERER) {
      order.add(name);
      readsOf(element, kind);
    }
    calls.stream()
        .filter(line -> line.caller() == caller && line.element().equals(name))
        .forEach(line -> answers.put(line.text(), ask(element, line)));
  }

  /// The digest reads the kind's `lowerer` lines give its lowerer: `reads` reads through the member
  /// whether or not the block holds it, and `checks` tests `has` first. A list is read at each
  /// index below its count. A lowerer that is thrown at carries on.
  private static void readsOf(Element element, DigestCaseKinds.Kind kind) {
    kind.lowerers()
        .forEach((member, mode) -> {
          var name = new Name(member);
          boolean list =
              kind.members().stream()
                  .anyMatch(declared ->
                      declared.name().equals(member) && declared.type().equals("ELEMENTS"));
          try {
            if (mode.equals("checks") && !element.has(name)) {
              return;
            }
            if (list) {
              for (int index = 0, count = element.count(name); index < count; index++) {
                element.digestOf(name, index);
              }
            } else {
              element.digestOf(name);
            }
          } catch (RuntimeException thrown) {
            // The engine refused the element at the call, whatever the lowerer does after it.
          }
        });
  }

  /// One cell of dirt on the floor of the snapshot, a cell to each element in the order of the
  /// site.
  private static Form solid(Site site, String name) {
    int index = 0;
    for (Site.Extension extension : site.extensions()) {
      if (extension.name().equals(name)) {
        break;
      }
      index++;
    }

    var at = new Position(1 + index, 1, 5);
    return new Form.Solid(new Box(at, at), Part.of(BODY, "a", DIRT));
  }

  /// A snapshot of one chunk that is stone on its lowest layer and air above.
  private static StoredSnapshot snapshot() {
    var stone = new Content.Plain("minecraft:stone", Map.of());
    var air = new Content.Plain("minecraft:air", Map.of());
    var runs = List.of(new SnapshotChunk.Run(0, 256), new SnapshotChunk.Run(1, 256 * 15));
    return new StoredSnapshot(
        "minecraft:overworld",
        0,
        0,
        16,
        new Snapshot.Area(0, 0, 1, 1),
        List.of(new SnapshotChunk.Ok(new ChunkPos(0, 0), List.of(stone, air), runs)));
  }

  private static Registry registry() {
    var none = new Registry.States(Map.of(), Map.of());
    return new Registry(
        "1.20.1",
        Map.of("minecraft", "1.20.1"),
        Map.of(
            "minecraft:air", RegistryFixtures.family(none),
            "minecraft:stone", RegistryFixtures.family(none),
            "minecraft:dirt", RegistryFixtures.family(none)));
  }

  /// What lowering made of each extension element, in the order of their names, then the order of
  /// the lowerers.
  private static List<String> lowering(Site site, List<Lowered> lowered, List<String> order) {
    var lines = new ArrayList<String>();
    for (Site.Extension extension : site.extensions()) {
      Lowered made =
          lowered.stream()
              .filter(each -> each.element().name().equals(extension.name()))
              .findFirst()
              .orElseThrow();
      lines.add(
          extension.name()
              + " "
              + switch (made) {
                case Lowered.Composed _ -> "lowered";
                case Lowered.Unresolved unresolved ->
                    unresolved.causes().stream()
                        .map(cause -> "AE3003 " + cause.text())
                        .reduce((first, second) -> first + "," + second)
                        .orElseThrow();
              });
    }
    lines.add("order: " + (order.isEmpty() ? "-" : String.join(" ", order)));
    return lines;
  }

  // The rules and the contributors -----------------------------------------------------------

  /// Plans the cells of the lowered elements with a rule and a report contributor for each kind,
  /// which make the calls written with `rule ` and `contributor `.
  private static void plan(
      Site site,
      List<Lowered> lowered,
      List<DigestCaseKinds.Kind> kinds,
      Map<String, byte[]> data,
      List<Line> calls,
      Map<String, String> answers) {
    if (calls.stream().allMatch(line -> line.caller() == Caller.LOWERER)) {
      return;
    }

    var rules = new ArrayList<Rules.Registered>();
    var contributors = new ArrayList<Reports.Registered>();
    for (DigestCaseKinds.Kind kind : kinds) {
      if (kind.kernel() || kind.part()) {
        continue;
      }

      rules.add(
          new Rules.Registered(
              COMPONENT,
              kind.name(),
              "check",
              1,
              TestGuards.rule((element, view) -> {
                answer(element, kind, calls, answers, new ArrayList<>(), Caller.RULE);
                return List.of();
              }),
              members(kind),
              kind.reads(),
              List.of()));
      contributors.add(
          new Reports.Registered(
              COMPONENT,
              kind.name(),
              "report",
              TestGuards.contributor((element, planned) -> {
                answer(element, kind, calls, answers, new ArrayList<>(), Caller.CONTRIBUTOR);
                return Report.Bool.TRUE;
              }),
              members(kind),
              kind.reads(),
              List.of()));
    }

    CellPlanner.plan(
        new CellPlanner.SiteInput(site, lowered),
        new CellPlanner.Stored(snapshot(), registry()),
        FamilyDeclarations.NONE,
        new CellPlanner.Declared(
            Conditions.NONE, new Rules(rules, data), new Reports(contributors, data)));
  }
}
