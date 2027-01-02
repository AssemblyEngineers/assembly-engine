package org.assemblyengine.engine.language;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assemblyengine.engine.language.TemplateBindingConformanceTest.checkFindings;
import static org.assemblyengine.engine.language.TemplateFixtures.read;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.MemberEdit;
import org.assemblyengine.engine.language.syntax.Canonical;
import org.assemblyengine.engine.language.syntax.Syntax.Block;
import org.assemblyengine.engine.plan.cells.CellPlanner;
import org.assemblyengine.engine.plan.compose.WriteCell;
import org.assemblyengine.engine.plan.core.Conditions;
import org.assemblyengine.engine.plan.core.FamilyDeclarations;
import org.assemblyengine.engine.plan.core.Reports;
import org.assemblyengine.engine.plan.core.Rules;
import org.assemblyengine.engine.plan.element.Digests;
import org.assemblyengine.engine.plan.lower.Lowering;
import org.assemblyengine.engine.registry.Lowers;
import org.assemblyengine.engine.registry.Registration;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.RegistryFixtures;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.junit.jupiter.api.Test;

/// Compare the two written forms through the retained editor, binder and cell planner.
class BoxFormsConformanceTest {
  private static final String PATH = "main/design.ae";
  private static final Map<String, MemberEdit.Declaration> MEMBERS =
      Map.of("box", new MemberEdit.Declaration("BOX", false, List.of(), List.of()));
  private final TemplateFixtures fixtures = new TemplateFixtures();

  BoxFormsConformanceTest() throws IOException {}

  /// The syntax stage owns the decimal point. Binding owns the remaining fixture cases.
  @Test
  void boxErrorsSelectTheWrittenFieldOrAxis() throws IOException {
    var lines = read("boxes/written").lines().toList();
    var expected = read("boxes/findings").lines().toList();
    assertEquals(lines.size(), expected.size());
    for (int i = 0; i < lines.size(); i++) {
      String source = "\n".repeat(i) + lines.get(i);
      if (expected.get(i).startsWith("AE1001")) {
        var result = SourceReader.readDesign(PATH, source.getBytes(UTF_8));
        var finding = refused(result).findings().getFirst();
        assertEquals(
            "AE1001 unexpected_character", finding.code().text() + " " + finding.cause().text());
        assertEquals(
            new Place.Position(PATH, i + 1, lines.get(i).indexOf('.') + 1), finding.place());
        continue;
      }
      var result = fixtures.bind(source);
      checkFindings(source, result, List.of(expected.get(i)));
      var finding = refused(result).findings().getFirst();
      assertTrue(finding.message().contains("positive"), finding.message());
      if (source.contains("9223372036854775807")) {
        assertTrue(finding.message().contains("x axis"), finding.message());
        assertTrue(finding.message().contains("smaller size"), finding.message());
      }
    }
  }

  /// A failed literal is reported once, even if two instances use its definition.
  @Test
  void suppliedSizesPointToTheCallerAndBadDefinitionsAreCheckedOnce() {
    String definition =
        "template glint pin(h) { box = { at = [0, 0, 0] size = [1, $h, 1] } shade ="
            + " \"minecraft:stone\" }\n";
    String calls = "glint amber = pin(h = 0)\nglint blue = pin(h = 1)";
    var bad = refused(fixtures.bind(definition + calls));
    assertEquals(1, bad.findings().size());
    var finding = bad.findings().getFirst();
    assertEquals("AE2004", finding.code().text());
    assertEquals(new Place.Position(PATH, 2, 23), finding.place());
    assertTrue(finding.message().contains("y axis"), finding.message());
    String literal = definition.replace("pin(h)", "pin").replace("$h", "-1");
    String source = literal + "glint amber = pin\nglint blue = pin";
    checkFindings(source, fixtures.bind(source), List.of("AE2004 wrong_type | 1 -1"));
  }

  /// An unused default and a forwarded coordinate both carry the size constraint.
  @Test
  void checksEachSizeAtItsSupplier() {
    String definition =
        "template glint pin(span = [1, 1, 0]) { box = { at = [0, 0, 0] size = $span }"
            + " shade = \"minecraft:stone\" }";
    checkFindings(definition, fixtures.bind(definition), List.of("AE2004 wrong_type | 1 0"));
    String forwarded =
        definition.replace("span = [1, 1, 0]", "span")
            + "\ntemplate glint stem(height = -1) = pin(span = [1, $height, 1])";
    checkFindings(forwarded, fixtures.bind(forwarded), List.of("AE2004 wrong_type | 2 -1"));
    String overflow =
        definition.replace("span = [1, 1, 0]", "span").replace("[0, 0, 0]", "[2, 0, 0]")
            + "\nglint amber = pin(span = [9223372036854775807, 1, 1])";
    checkFindings(
        overflow,
        fixtures.bind(overflow),
        List.of(
            "AE2004 wrong_type | 2 9223372036854775807 | 2 amber | 1 pin | 2 pin"
                + " | 1 box | 1 size | 1 $span | 1 2"));
  }

  /// An expanded field can come from a different file than the argument that inverts it.
  @Test
  void aForwardedCornerKeepsTheCallAndTheOtherOperandAcrossFiles() {
    String definition =
        "template glint pin(p) { box = { min = $p max = [0, 0, 0] } shade = \"minecraft:stone\" }";
    String design = "template glint stem(n) = pin(p = [0, $n, 0])\nglint amber = stem(n = 1)";
    var errors = refused(fixtures.bind(design, definition, "")).findings();
    assertEquals(1, errors.size());
    var finding = errors.getFirst();
    assertEquals("AE2004", finding.code().text());
    assertEquals("inverted_box", finding.cause().text());
    assertEquals(new Place.Position(PATH, 2, 24), finding.place());
    assertEquals(
        List.of("Box min", "Call", "Box max"),
        finding.marks().stream().map(mark -> mark.label()).toList());
    assertEquals(
        List.of(
            finding.place(),
            new Place.Position(PATH, 2, 15),
            new Place.Position("main/wash.ae", 1, definition.indexOf(", 0,") + 3)),
        finding.marks().stream().map(mark -> mark.range().start()).toList());
  }

  /// An explicit argument replaces the default before comparing the two corners.
  @Test
  void aCornerOverrideCanChangeTheOrderOnOneAxis() {
    String definition =
        "template glint pin(low, high = [0, 0, 0]) { box = { min = $low max = $high }"
            + " shade = \"minecraft:stone\" }";
    String calls =
        "glint amber = pin(low = [1, 0, 0], high = [1, 0, 0])\n"
            + "glint blue = pin(low = [1, 0, 0])";
    assertInstanceOf(
        Outcome.Done.class, fixtures.bind(calls.lines().findFirst().orElseThrow(), definition, ""));
    var errors = refused(fixtures.bind(calls, definition, "")).findings();
    assertEquals(1, errors.size());
    assertEquals(new Place.Position(PATH, 2, 25), errors.getFirst().place());
  }

  /// The last supply determines the primary site even when the other operand came from a call.
  @Test
  void aLaterDefaultPointsToTheCoordinateThatClosesTheComparison() {
    String source =
        "template glint pin(p, q) { box = { min = $p max = $q } shade = \"minecraft:stone\" }\n"
            + "template glint stem(n = 1) = pin(p = [$n, 0, 0], q = [0, 0, 0])";
    checkFindings(source, fixtures.bind(source), List.of("AE2004 inverted_box | 2 1 | 2 3 0"));
  }

  /// A definition can overflow through a default or an argument even without an instance.
  @Test
  void checksKnownSumsOnceInDefinitions() {
    String definition =
        "template glint pin(n = 2) { box = { at = [9223372036854775807, 0, 0]"
            + " size = [$n, 1, 1] } shade = \"minecraft:stone\" }";
    for (String source :
        List.of(definition, definition + "\nglint amber = pin\nglint blue = pin")) {
      checkFindings(source, fixtures.bind(source), List.of("AE2004 wrong_type | 1 2"));
    }
    String call = definition.replace("n = 2", "n") + "\ntemplate glint stem = pin(n = 2)";
    checkFindings(call, fixtures.bind(call), List.of("AE2004 wrong_type | 2 2 | 2 pin"));
  }

  /// An explicit corner can overflow with an otherwise valid default size.
  @Test
  void unusedCallPointsToTheExplicitCornerBeforeTheDefault() {
    String source =
        """
        template glint pin(at, n = 2) {
          box = { at = $at size = [$n, 1, 1] }
          shade = "minecraft:stone"
        }
        template glint stem = pin(at = [9223372036854775807, 0, 0])
        """;
    checkFindings(
        source,
        fixtures.bind(source),
        List.of("AE2004 wrong_type | 5 9223372036854775807 | 5 pin"));
  }

  /// Only the overflowing caller supplies the offending coordinate.
  @Test
  void overflowPointsToTheSuppliedCornerAndItsCall() {
    String source =
        """
        template glint pin(at) {
          box = { at = $at size = [2, 1, 1] }
          shade = "minecraft:stone"
        }
        glint amber = pin(at = [0, 0, 0])
        glint blue = pin(at = [9223372036854775807, 0, 0])
        """;
    checkFindings(
        source,
        fixtures.bind(source),
        List.of(
            "AE2004 wrong_type | 6 9223372036854775807 | 6 blue | 1 pin | 6 pin"
                + " | 2 box | 2 at | 2 $at | 2 2"));
  }

  /// A one-cell extent at the upper limit needs no intermediate addition of one.
  @Test
  void inclusiveArithmeticAllowsTheLastCoordinateAndRejectsOverflow() {
    String source =
        "glint amber { box = { at = [9223372036854775807, 0, 0] size = [1, 1, 1] } shade ="
            + " \"minecraft:stone\" }";
    assertInstanceOf(Outcome.Done.class, fixtures.bind(source));
    String overflow = source.replace("size = [1, 1, 1]", "size = [2, 1, 1]");
    checkFindings(overflow, fixtures.bind(overflow), List.of("AE2004 wrong_type | 1 2"));
  }

  /// Both the single-member and proposal paths receive two corners from the tool.
  @Test
  void editsKeepBothSpellingAndOrder() throws IOException {
    for (String form : List.of("written", "ordinary")) {
      String source = read("positions/" + form);
      var start = new Place.Position(PATH, source.lines().toList().indexOf("glint clear {") + 1, 1);
      var value = new JsonObject(Map.of("min", point(-1), "max", point(1)));
      var edit =
          MemberPrinter.edit(
              PATH,
              source.getBytes(UTF_8),
              start,
              MEMBERS,
              "box",
              value,
              List.of(),
              Map.of(),
              Map.of());
      String expected =
          form.equals("written")
              ? "box = { size = [3, 1, 1] at = [-1, 0, 0] }"
              : "box = { min = [-1, 0, 0] max = [1, 0, 0] }";
      assertTrue(assertInstanceOf(MemberEdit.Edited.class, edit).block().contains(expected));
      var proposal =
          MemberPrinter.proposal(
              PATH,
              source.getBytes(UTF_8),
              start,
              MEMBERS,
              Map.of("box", "{ min = [-1, 0, 0] max = [1, 0, 0] }"),
              List.of(),
              Map.of(),
              Map.of());
      assertTrue(assertInstanceOf(MemberEdit.Edited.class, proposal).block().contains(expected));
      if (form.equals("written")) {
        var large = new JsonObject(Map.of("min", point(-1), "max", point(Long.MAX_VALUE)));
        assertInstanceOf(
            MemberEdit.InvalidValue.class,
            MemberPrinter.edit(
                PATH,
                source.getBytes(UTF_8),
                start,
                MEMBERS,
                "box",
                large,
                List.of(),
                Map.of(),
                Map.of()));
      }
    }
  }

  private static JsonArray point(long x) {
    return new JsonArray(List.of(new JsonInteger(x), new JsonInteger(0), new JsonInteger(0)));
  }

  /// Reordering definitions leaves all inputs fresh. Changing the height affects just amber.
  @Test
  void bothFormsGiveTheSameSolverValuesAndPlannedCells() throws IOException {
    var written = read("positions/written");
    compare(written, read("positions/ordinary"), 12);
    var inputs = inputs(written);
    assertEquals(
        inputs,
        inputs(
            written.substring(written.indexOf("glint amber ="))
                + written.substring(0, written.indexOf("glint amber ="))));
    var changed = inputs(written.replace("height = 4", "height = 3"));
    assertEquals(inputs.subList(1, 4), changed.subList(1, 4));
    assertNotEquals(inputs.getFirst(), changed.getFirst());
    for (String form : List.of("written", "reversed")) {
      String ordinary = form.equals("written") ? "ordinary" : "reversed-ordinary";
      var cells = compare(read("overlap/" + form), read("overlap/" + ordinary), 3);
      var ordered = cells.stream().sorted(Comparator.comparingLong(cell -> cell.at().x())).toList();
      assertEquals(
          List.of(new Position(-2, 4, 6), new Position(-1, 4, 6), new Position(0, 4, 6)),
          ordered.stream().map(WriteCell::at).toList());
      assertEquals(
          List.of("amber", form.equals("written") ? "blue" : "amber", "blue"),
          ordered.stream().map(cell -> cell.owner().orElseThrow().element()).toList());
      assertEquals(
          List.of(
              "minecraft:stone",
              form.equals("written") ? "minecraft:glass" : "minecraft:stone",
              "minecraft:glass"),
          ordered.stream()
              .map(cell -> assertInstanceOf(Content.Plain.class, cell.to()).block())
              .toList());
    }
  }

  @Test
  void ordinaryTemplateKindKeepsItsCanonicalSourceAndSolverInputs() throws IOException {
    String ordinary = read("compatibility/ordinary");
    String written = read("compatibility/written");
    var parsed = fixtures.files(ordinary, "", "").getLast();
    assertEquals(
        "sha256:8c5c359d7af56b1cdbfdd5c3c88deb44779ead04321b408ac004165190d26d88",
        Fingerprint.of(Canonical.of(parsed.tree()).getBytes(UTF_8)).text());
    assertSolverInputs(ordinary, written);
  }

  /// The 0.6.0 digest covers the two written corners and the shade, in canonical member text.
  @Test
  void ordinaryCornerBoxKeepsItsSolverDigest() throws IOException {
    var digests = new Digests(site(read("overlap/ordinary")).extensions(), Map.of());
    assertEquals(
        "e357440051643bcf8bfdb113e9e4c6b330a94c0d3948582723e262e7ed92ae87",
        HexFormat.of().formatHex(digests.own("amber")));
  }

  @Test
  void aBoxInsideARecordIsNormalizedWithoutChangingOtherFields() {
    String rows =
        "chime bell { marks = [{ count = 1 area = { at = [0, 0, 0] size = [2, 1, 1] } }] }";
    String ordinary =
        rows.replace("at = [0, 0, 0] size = [2, 1, 1]", "min = [0, 0, 0] max = [1, 0, 0]");
    String instance =
        "template chime marked(at) { marks = [{ count = 1 area = { at = $at size = [2, 1, 1] } }] }\n"
            + "chime bell = marked(at = [0, 0, 0])";
    assertSolverInputs(ordinary, rows);
    assertSolverInputs(ordinary, instance);
    assertEquals(inputs(ordinary), inputs(rows));
    assertEquals(inputs(ordinary), inputs(instance));
    var parsed = fixtures.files(rows, "", "").getLast();
    var written = assertInstanceOf(Block.class, parsed.tree().items().getFirst());
    var expected = fixtures.files(ordinary, "", "").getLast();
    var corners = assertInstanceOf(Block.class, expected.tree().items().getFirst());
    assertEquals(
        Canonical.memberText(Shapes.members(corners.body()).getFirst()),
        Sites.digestTexts(written, name -> false, Map.of()).get("marks"));
  }

  /// The written design is part of plan identity, while the solver sees only the expanded members.
  private void assertSolverInputs(String ordinary, String written) {
    var original = site(ordinary);
    var expanded = site(written);
    assertNotEquals(original.files(), expanded.files());
    var names = original.extensions().stream().map(Site.Extension::name).toList();
    assertEquals(names, expanded.extensions().stream().map(Site.Extension::name).toList());
    var before = new Digests(original.extensions(), Map.of());
    var after = new Digests(expanded.extensions(), Map.of());
    for (String name : names) {
      assertArrayEquals(before.memberTexts(name), after.memberTexts(name), name);
      assertArrayEquals(before.own(name), after.own(name), name);
      assertArrayEquals(before.named(name), after.named(name), name);
    }
  }

  /// Compare every planned cell, including its owner, role and block.
  private List<WriteCell> compare(String written, String ordinary, int count) {
    assertSolverInputs(ordinary, written);
    assertEquals(inputs(ordinary), inputs(written));
    var cells = plan(written);
    assertEquals(plan(ordinary), cells);
    assertEquals(count, cells.size());
    return cells;
  }

  /// Project the values a solver sees without the corresponding source ranges.
  private List<JsonObject> inputs(String source) {
    var inspection = fixtures.inspect(source, "", "");
    return inspection.elements().orElseThrow().stream()
        .map(element -> {
          var members = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
          element.members().forEach((name, value) -> members.put(name, value.value()));
          return new JsonObject(members);
        })
        .toList();
  }

  private Site site(String source) {
    return Sites.of(
        assertInstanceOf(
            BoundSite.class, assertInstanceOf(Outcome.Done.class, fixtures.bind(source)).value()));
  }

  /// A synthetic snapshot of air covers the fixture assembly, including negative coordinates.
  private List<WriteCell> plan(String source) {
    var site = site(source);
    var blocks = new TreeMap<String, Registry.Family>();
    var none = new Registry.States(Map.of(), Map.of());
    for (String name : List.of("minecraft:air", "minecraft:stone", "minecraft:glass")) {
      blocks.put(name, RegistryFixtures.family(none));
    }
    var registry = new Registry("1.20.1", Map.of("minecraft", "1.20.1"), blocks);
    var chunks = new ArrayList<SnapshotChunk>();
    for (int z = -1; z <= 1; z++) {
      for (int x = -1; x <= 1; x++) {
        chunks.add(
            new SnapshotChunk.Ok(
                new ChunkPos(x, z),
                List.of(WriteCell.AIR),
                List.of(new SnapshotChunk.Run(0, 16L * 48 * 16))));
      }
    }
    var snapshot =
        new StoredSnapshot(
            "minecraft:overworld", 0, -16, 48, new Snapshot.Area(-1, -1, 3, 3), chunks);
    var lowered =
        Lowering.lower(
            List.of(glint()),
            new Lowering.Inputs(site, snapshot, registry, Map.of(), Map.of(), Map.of()));
    return CellPlanner.plan(
            new CellPlanner.SiteInput(site, lowered),
            new CellPlanner.Stored(snapshot, registry),
            FamilyDeclarations.NONE,
            new CellPlanner.Declared(Conditions.NONE, Rules.NONE, Reports.NONE))
        .cells();
  }

  private static Outcome.Refused<?> refused(Outcome<?> result) {
    return assertInstanceOf(Outcome.Refused.class, result);
  }

  /// Every glint uses the same role and fills its box with its shade.
  private static Registration glint() {
    var role = new Role(new RoleName("glint:body"), SpatialClass.BODY, Scope.UNSCOPED);
    var roles = new TreeMap<String, Role>(CodePointOrder.INSTANCE);
    roles.put(role.name().text(), role);
    var box = new Name("box");
    var shade = new Name("shade");
    var members =
        List.of(
            Member.required(box, Member.Type.BOX),
            Member.required(shade, Member.Type.RESOURCE_ID),
            Member.optional(new Name("points"), Member.Type.POSITIONS),
            Member.optional(Member.number(new Name("weight"))),
            Member.optional(Member.choice(new Name("tone"), "soft", "sharp")),
            Member.optional(new Name("echo"), Member.Type.ELEMENT));
    return new Registration(
        "glint",
        "fixture.glint",
        members,
        List.of(),
        List.of(),
        new Lowers.Forms(element ->
            List.of(
                new Form.Solid(
                    element.box(box),
                    Part.of(role, "a", new BlockState(element.resourceId(shade), Map.of()))))),
        roles);
  }
}
