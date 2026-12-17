package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.DesignCells;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.cells.CellPlanner;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.compose.WriteCell;
import org.assemblyengine.engine.plan.core.Conditions;
import org.assemblyengine.engine.plan.core.FamilyDeclarations;
import org.assemblyengine.engine.plan.core.Reports;
import org.assemblyengine.engine.plan.core.Rules;
import org.assemblyengine.engine.plan.element.ElementData;
import org.assemblyengine.engine.plan.element.GroupSettings;
import org.assemblyengine.engine.plan.lower.Lowering;
import org.assemblyengine.engine.registry.Family;
import org.assemblyengine.engine.registry.Lowers;
import org.assemblyengine.engine.registry.Registration;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Anchor;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.lowering.PartLowerer;
import org.assemblyengine.extension.api.lowering.Section;
import org.assemblyengine.extension.api.lowering.Slot;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.extension.api.space.Side;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Nbt;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.RegistryFixtures;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.junit.jupiter.api.Test;

/// Pins the clauses of the block entity fields contract that its fixture cases cannot state: the
/// forms other than the three the cases model, the order of the causes of invalid output, the
/// limits of a payload text that no case file should hold, and the bound on the planned payload. It
/// also pins that a design cell of a block entity is in place exactly when the world holds its
/// planned content, the payload compared as the plan compares it: the masked tags of the family
/// ignored and every other tag held to the planned one.
class BlockEntityFieldsPlanTest {
  private static final String COMPONENT = "fixture.marks";
  private static final String MARKER = "roadmarks:marker";
  private static final String LARGE = "roadmarks:large";
  private static final String HEAVY = "roadmarks:heavy";
  private static final String PLAIN = "roadmarks:plain";
  private static final String BARE = "roadmarks:bare";
  private static final String UNLISTED = "roadmarks:unlisted";

  private static final Role BODY =
      new Role(new RoleName("marks:body"), SpatialClass.BODY, Scope.UNSCOPED);
  private static final Role ENVELOPE =
      new Role(new RoleName("marks:envelope"), SpatialClass.ENVELOPE, Scope.UNSCOPED);
  private static final Role FOREIGN =
      new Role(new RoleName("marks:foreign"), SpatialClass.BODY, Scope.UNSCOPED);
  private static final Box BOUNDS = new Box(new Position(0, 0, 0), new Position(15, 7, 15));

  // The bound on a planned payload and the charge of the structure around the tags the large
  // family's texts give: a root, a list of ints, a byte and a string, with entry names of one
  // character. The list's elements and the string's characters make up the rest.
  private static final long BOUND = 2_031_616;
  private static final long STRUCTURE = 328;
  private static final int FITTING_INTS = 126_955;

  private static final List<List<String>> MARKER_PATHS =
      List.of(List.of("lanes"), List.of("meta", "tint"), List.of("style"));

  // {Owner: "", lanes: [1, 2], meta: {note: "n", tint: 7}, style: "solid", width: 3b}
  private static final String MARKER_DEFAULT =
      "CgAACAAFT3duZXIAAAkABWxhbmVzAwAAAAIAAAABAAAAAgoABG1ldGEIAARub3RlAAFuAwAEdGludAAAAAcACAAFc3R5bGUA"
          + "BXNvbGlkAQAFd2lkdGgDAA==";

  private static Role[] roles() {
    return new Role[] {BODY, ENVELOPE};
  }

  private static Registry.States facing() {
    return new Registry.States(
        Map.of("facing", List.of("north", "east", "south", "west")), Map.of("facing", "north"));
  }

  private static Registry registry() {
    var none = new Registry.States(Map.of(), Map.of());
    var blocks = new LinkedHashMap<>(PlanData.registry().blocks());
    blocks.put(MARKER, RegistryFixtures.family(facing(), RegistryFixtures.blockEntity()));
    blocks.put(LARGE, RegistryFixtures.family(none, RegistryFixtures.blockEntity()));
    blocks.put(HEAVY, RegistryFixtures.family(none, RegistryFixtures.blockEntity()));
    blocks.put(PLAIN, RegistryFixtures.family(none, RegistryFixtures.blockEntity()));
    blocks.put(BARE, RegistryFixtures.family(none, RegistryFixtures.blockEntity()));

    return new Registry("1.20.1", Map.of("minecraft", "1.20.1"), blocks);
  }

  // ---- tags the tests build

  private static String latin(byte[] bytes) {
    return new String(bytes, StandardCharsets.ISO_8859_1);
  }

  private static Nbt.Raw string(String value) {
    var bytes = new ByteArrayOutputStream();
    try (var out = new DataOutputStream(bytes)) {
      out.writeUTF(value);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return new Nbt.Raw(8, latin(bytes.toByteArray()));
  }

  private static Nbt.Raw integer(int value) {
    return new Nbt.Raw(3, latin(new byte[] {0, 0, 0, (byte) value}));
  }

  private static Nbt.Raw bite(int value) {
    return new Nbt.Raw(1, latin(new byte[] {(byte) value}));
  }

  private static Nbt.Listed ints(int count) {
    var elements = new ArrayList<Nbt.Tag>();
    for (int i = 0; i < count; i++) {
      elements.add(integer(1));
    }
    return new Nbt.Listed(3, elements);
  }

  private static Nbt.Compound compound(Map<String, Nbt.Tag> entries) {
    return new Nbt.Compound(new TreeMap<>(entries));
  }

  // ---- the site the tests plan

  private static Site.Extension extension(String name, String kind) {
    return new Site.Extension(
        name, new Place.Position(name + ".ae", 1, 7), COMPONENT, kind, Map.of(), Map.of());
  }

  private static Site.Extension stud(String name, String host, String slot) {
    return new Site.Extension(
        name,
        new Place.Position(name + ".ae", 1, 7),
        COMPONENT,
        "stud",
        Map.of(
            Lowers.Parts.HOST,
            new Site.MemberValue.ElementValue(host),
            Lowers.Parts.SLOT,
            new Site.MemberValue.SlotValue(slot)),
        Map.of());
  }

  private static SortedMap<String, Role> registered() {
    var roles = new TreeMap<String, Role>();
    for (Role role : roles()) {
      roles.put(role.name().text(), role);
    }
    return roles;
  }

  private static List<Registration> kinds(Map<String, List<Form>> forms, PartLowerer studs) {
    var mark =
        new Registration(
            "mark",
            COMPONENT,
            List.of(),
            List.of(),
            List.of(),
            new Lowers.Forms(element -> forms.get(element.name().text())),
            registered());
    var stud =
        new Registration(
            "stud",
            COMPONENT,
            List.of(),
            List.of(),
            List.of(),
            new Lowers.Parts(studs),
            registered());

    return List.of(mark, stud);
  }

  // The families of the pack: the marker with three design-set tags and the owner masked, the large
  // family whose tags make room for a payload as large as the bound, the heavy family whose default
  // payload is charged more than the bound and which has no design set, and a plain family that
  // declares a default payload and no design set.
  private static FamilyDeclarations families() {
    var payloads = new TreeMap<String, String>();
    var designSets = new TreeMap<String, List<List<String>>>();
    var masks = new TreeMap<String, Mask>();

    payloads.put(MARKER, MARKER_DEFAULT);
    designSets.put(MARKER, MARKER_PATHS);
    masks.put(MARKER, new Mask(List.of(), List.of(List.of("Owner")), List.of()));

    var large = new LinkedHashMap<String, Nbt.Tag>();
    large.put("a", new Nbt.Listed(3, List.of(integer(1))));
    large.put("b", bite(0));
    large.put("s", string(""));
    payloads.put(LARGE, Nbt.encode(compound(large)));
    designSets.put(LARGE, List.of(List.of("a"), List.of("b"), List.of("s")));

    payloads.put(HEAVY, Nbt.encode(compound(Map.of("list", ints(130_000)))));
    payloads.put(PLAIN, Nbt.encode(compound(Map.of("label", string("x")))));

    return new FamilyDeclarations(
        payloads, Map.of(), Map.of(), Map.of(), Set.of(), Map.of(), masks, designSets);
  }

  private static Lowering.Inputs inputs(Site site, StoredSnapshot world) {
    FamilyDeclarations families = families();
    return new Lowering.Inputs(
        site,
        world,
        registry(),
        ElementData.raw(Map.of()),
        families.payloads(),
        Map.of(),
        GroupSettings.NONE,
        families.designSets());
  }

  // The world every test plans against: a stone floor at y 0 and air above it, so a cell at y 1
  // rests on something and raises no finding of the physical rules.
  private static StoredSnapshot world() {
    var chunk =
        new SnapshotChunk.Ok(
            new ChunkPos(0, 0),
            List.of(PlanData.STONE, PlanData.AIR),
            List.of(new SnapshotChunk.Run(0, 256), new SnapshotChunk.Run(1, 256 * 15)));
    return PlanData.snapshot(0, 0, 1, 1, List.of(chunk));
  }

  /// What lowering and planning gave.
  private record Planned(List<Lowered> lowered, CellPlanner.Planned planned) {
    List<String> findings() {
      return planned.findings().stream()
          .map(finding -> {
            var named = (Finding.Named) finding;
            return named.code().text() + " " + named.cause().text() + " " + named.name();
          })
          .toList();
    }

    // The findings but the warning of the host of a part element, a sweep that sets no cell.
    List<String> findingsOfTheParts() {
      return findings().stream().filter(line -> !line.equals("AE5007 sets_no_cells e")).toList();
    }

    List<WriteCell> cells() {
      return planned.cells();
    }

    // The payload of the one cell the plan writes, decoded.
    Nbt.Compound written() {
      assertEquals(1, cells().size(), () -> cells() + " " + findings());
      return Nbt.parse(cells().getFirst().to().optionalPayload().orElseThrow()).orElseThrow();
    }
  }

  private static Planned plan(
      StoredSnapshot world, Map<String, List<Form>> forms, Site.Extension... elements) {
    return plan(world, forms, _ -> Map.of(), elements);
  }

  private static Planned plan(
      StoredSnapshot world,
      Map<String, List<Form>> forms,
      PartLowerer studs,
      Site.Extension... elements) {
    var sorted = new TreeMap<String, Site.Extension>(CodePointOrder.INSTANCE);
    for (Site.Extension element : elements) {
      sorted.put(element.name(), element);
    }

    var site =
        new Site(
            "minecraft:overworld",
            BOUNDS,
            List.of(),
            List.copyOf(sorted.values()),
            List.of(),
            List.of());
    List<Lowered> lowered = Lowering.lower(kinds(forms, studs), inputs(site, world));
    FamilyDeclarations families = families();
    CellPlanner.Planned planned =
        CellPlanner.plan(
            new CellPlanner.SiteInput(site, lowered),
            new CellPlanner.Stored(world, registry()),
            families,
            new CellPlanner.Declared(Conditions.NONE, Rules.NONE, Reports.NONE));

    return new Planned(lowered, planned);
  }

  // ---- parts and forms

  private static Part marker(Role role, String text) {
    return Part.withPayload(role, "t", new BlockState(MARKER, Map.of("facing", "north")), text);
  }

  private static Part of(Role role, String block, String text) {
    return Part.withPayload(role, "t", new BlockState(block, Map.of()), text);
  }

  private static Form cell(Part part) {
    return new Form.Cells(Map.of(new Position(1, 1, 1), part));
  }

  private static Anchor at(long x, long y, long z) {
    return new Anchor.At(new Position(x, y, z));
  }

  private static Slot slot(String name) {
    return new Slot(new Name(name), 0, 0, 6);
  }

  private static Map<String, List<Form>> forms(Form... forms) {
    return Map.of("e", List.of(forms));
  }

  private static Planned one(String text) {
    return plan(world(), forms(cell(marker(BODY, text))), extension("e", "mark"));
  }

  // The causes of one element, written as the findings.
  private static List<String> causes(Map<String, List<Form>> forms) {
    return plan(world(), forms, extension("e", "mark")).findings();
  }

  // ---- the text

  @Test
  void aTextIsPlannedIntoTheDefaultPayloadWithItsDesignSetTagsReplaced() {
    Nbt.Compound written = one("{\"lanes\":[4],\"style\":\"dashed\"}").written();

    var expected = new TreeMap<String, Nbt.Tag>(CodePointOrder.INSTANCE);
    var base = Nbt.parse(MARKER_DEFAULT).orElseThrow();
    expected.putAll(base.entries());
    expected.put("lanes", new Nbt.Listed(3, List.of(integer(4))));
    expected.put("style", string("dashed"));

    assertEquals(compound(expected), written);
  }

  @Test
  void aPartWithNoTextIsPlannedWithTheDefaultPayloadAsDeclared() {
    var part = Part.of(BODY, "t", new BlockState(MARKER, Map.of("facing", "north")));

    Planned planned = plan(world(), forms(cell(part)), extension("e", "mark"));

    assertEquals(Optional.of(MARKER_DEFAULT), planned.cells().getFirst().to().optionalPayload());
  }

  @Test
  void aStringAndAnEntryNameOf65535BytesAreValidAndOneByteMoreIsNot() {
    // One byte, two bytes and three bytes to the character, each at exactly the limit and one byte
    // over it.
    String oneByte = "a";
    String twoBytes = "é";
    String threeBytes = "€";
    var lengths = new LinkedHashMap<String, Integer>();
    lengths.put(oneByte, 1);
    lengths.put(twoBytes, 2);
    lengths.put(threeBytes, 3);

    for (var kind : lengths.entrySet()) {
      int each = kind.getValue();
      String fitting = kind.getKey().repeat(65_535 / each) + "a".repeat(65_535 % each);
      String over = fitting + "a";

      assertEquals(
          List.of(),
          one("{\"style\":\"" + fitting + "\"}").findings(),
          "a string of 65535 bytes with " + each + " to the character");
      assertEquals(
          List.of("AE3003 invalid_payload e"),
          one("{\"style\":\"" + over + "\"}").findings(),
          "a string of 65536 bytes with " + each + " to the character");

      // A name of that length is valid text, and names no tag the family lets a design set.
      assertEquals(
          List.of("AE5001 undeclared_field e"),
          one("{\"" + fitting + "\":1}").findings(),
          "an entry name of 65535 bytes with " + each + " to the character");
      assertEquals(
          List.of("AE3003 invalid_payload e"),
          one("{\"" + over + "\":1}").findings(),
          "an entry name of 65536 bytes with " + each + " to the character");
    }
  }

  @Test
  void aSurrogateWithNoPartnerIsInvalidAndAPairIsNot() {
    String invalid = "AE3003 invalid_payload e";

    // A high surrogate alone, a low one alone, a low one before a high one, each in a string, in a
    // name and outside both.
    for (String lone : List.of("\ud800", "\udc00", "\udc00\ud800", "x\ud800", "\ud800x")) {
      assertEquals(List.of(invalid), one("{\"style\":\"" + lone + "\"}").findings(), lone);
      assertEquals(List.of(invalid), one("{\"" + lone + "\":1}").findings(), lone);
      assertEquals(List.of(invalid), one("{\"style\":\"x\"}" + lone).findings(), lone);
    }

    // A pair is one code point, and the planned payload holds it.
    Planned pair = one("{\"style\":\"😀\"}");
    assertEquals(List.of(), pair.findings());
    assertEquals(string("😀"), pair.written().entries().get("style"));
  }

  // ---- the forms and the part lowerer

  @Test
  void eachFormGivesInvalidPayloadAndTheCausesOfAPlanAsACellsFormDoes() {
    Box box = new Box(new Position(1, 1, 1), new Position(1, 1, 1));
    List<Anchor> path = List.of(at(1, 1, 1), at(3, 1, 1));
    // A text with a bad number is invalid in every form.
    String invalid = "{\"style\":\"a\",\"lanes\":[1,\"x\"]}";
    assertEquals(
        List.of("AE3003 invalid_payload e"),
        causes(forms(new Form.Solid(box, marker(BODY, invalid)))));
    assertEquals(
        List.of("AE3003 invalid_payload e"),
        causes(
            forms(
                new Form.Stamp(
                    at(1, 1, 1), 0, Map.of(new Position(0, 0, 0), marker(BODY, invalid))))));
    assertEquals(
        List.of("AE3003 invalid_payload e"),
        causes(
            forms(
                new Form.Sweep(
                    path, List.of(new Section(0, 0, marker(BODY, invalid))), List.of()))));
    assertEquals(
        List.of("AE3003 invalid_payload e"),
        causes(forms(new Form.Columns(box, marker(BODY, invalid), List.of()))));

    // A text that is a payload text for a block with no block entity is no_block_entity in every
    // form, and the one for a block with no family at all is block_entity.
    Part stone = of(BODY, "minecraft:stone", "{}");
    assertEquals(List.of("AE5001 no_block_entity e"), causes(forms(new Form.Solid(box, stone))));
    assertEquals(
        List.of("AE5001 no_block_entity e"),
        causes(forms(new Form.Stamp(at(1, 1, 1), 0, Map.of(new Position(0, 0, 0), stone)))));
    assertEquals(
        List.of("AE5001 no_block_entity e"),
        causes(forms(new Form.Sweep(path, List.of(new Section(0, 0, stone)), List.of()))));
    assertEquals(List.of(), causes(forms(new Form.Solid(box, of(BODY, MARKER, "{}")))));
  }

  @Test
  void aColumnsFormGivesTheCausesOfAPart() {
    Box box = new Box(new Position(1, 1, 1), new Position(1, 1, 1));

    Planned columns =
        plan(
            world(),
            forms(
                new Form.Columns(
                    box, of(BODY, "minecraft:stone", "{}"), List.of("minecraft:stone"))),
            extension("e", "mark"));

    assertEquals(List.of("AE5001 no_block_entity e"), columns.findings());
  }

  @Test
  void aPartLowerersMapGetsInvalidPayloadAndTheCausesOfAPlan() {
    var path = List.of(at(2, 1, 8), at(8, 1, 8));
    Map<String, List<Form>> sweep =
        Map.of("e", List.of(new Form.Sweep(path, List.of(), List.of(slot("posts")))));
    Site.Extension host = extension("e", "mark");

    Planned invalid =
        plan(
            world(),
            sweep,
            _ -> Map.of(new Position(0, 0, 0), marker(BODY, "{\"style\":01}")),
            host,
            stud("s", "e", "posts"));
    Planned noEntity =
        plan(
            world(),
            sweep,
            _ -> Map.of(new Position(0, 0, 0), of(BODY, "minecraft:stone", "{}")),
            host,
            stud("s", "e", "posts"));

    assertEquals(List.of("AE3003 invalid_payload s"), invalid.findingsOfTheParts());
    assertEquals(List.of("AE5001 no_block_entity s"), noEntity.findingsOfTheParts());
  }

  @Test
  void aFormWithSeveralBrokenRulesGivesTheCauseOfTheEarliestFormAndFormsRankTheirRules() {
    String bad = "{\"style\":01}";
    Part foreignPart = Part.of(FOREIGN, "t", new BlockState("minecraft:stone", Map.of()));
    Box box = new Box(new Position(1, 1, 1), new Position(1, 1, 1));
    Slot posts = slot("posts");

    // Within one form a role no component registered is judged before a payload text.
    Form both =
        new Form.Cells(
            Map.of(new Position(1, 1, 1), marker(BODY, bad), new Position(2, 1, 1), foreignPart));
    assertEquals(List.of("AE3003 foreign_role e"), causes(forms(both)));

    // A slot given twice is judged before a payload text, and after a role.
    var path = List.of(at(1, 1, 1), at(3, 1, 1));
    Form twice =
        new Form.Sweep(path, List.of(new Section(0, 0, marker(BODY, bad))), List.of(posts, posts));
    assertEquals(List.of("AE3003 duplicate_slot e"), causes(forms(twice)));
    Form foreignAndTwice =
        new Form.Sweep(
            path,
            List.of(new Section(0, 0, foreignPart), new Section(1, 0, marker(BODY, bad))),
            List.of(posts, posts));
    assertEquals(List.of("AE3003 foreign_role e"), causes(forms(foreignAndTwice)));

    // The earliest form decides.
    Form badSolid = new Form.Solid(box, marker(BODY, bad));
    Form foreignSolid = new Form.Solid(box, foreignPart);
    assertEquals(List.of("AE3003 invalid_payload e"), causes(forms(badSolid, foreignSolid)));
    assertEquals(List.of("AE3003 foreign_role e"), causes(forms(foreignSolid, badSolid)));

    // A terminal that faces into the element's cells is judged after the forms' parts.
    Form inward = new Form.Terminal(new Position(1, 1, 1), Side.EAST);
    Form neighbor =
        new Form.Solid(
            new Box(new Position(2, 1, 1), new Position(2, 1, 1)), of(BODY, MARKER, "{}"));
    assertEquals(
        List.of("AE3003 invalid_payload e"),
        causes(forms(new Form.Solid(box, marker(BODY, bad)), neighbor, inward)));
  }

  // ---- a part element on a slot

  // A track of the direction given: from the first cell to the second, with a slot every six cells.
  private static Map<String, List<Form>> track(Anchor from, Anchor to) {
    return Map.of(
        "e", List.of(new Form.Sweep(List.of(from, to), List.of(), List.of(slot("posts")))));
  }

  @Test
  void aPartElementWithATextOnASlotThatFacesAnyWayButEastIsUndeclaredDirection() {
    var east = track(at(2, 1, 8), at(8, 1, 8));
    var south = track(at(5, 1, 2), at(5, 1, 8));
    var west = track(at(8, 1, 5), at(2, 1, 5));
    var north = track(at(5, 1, 8), at(5, 1, 2));
    PartLowerer parts = _ -> Map.of(new Position(0, 0, 0), marker(BODY, "{\"style\":\"a\"}"));
    Site.Extension host = extension("e", "mark");
    Site.Extension stud = stud("s", "e", "posts");

    assertEquals(List.of(), plan(world(), east, parts, host, stud).findingsOfTheParts());
    for (var turned : List.of(south, west, north)) {
      assertEquals(
          List.of("AE3003 undeclared_direction s"),
          plan(world(), turned, parts, host, stud).findingsOfTheParts());
    }
  }

  @Test
  void aPartElementWithNoTextOnASlotThatFacesSouthIsPlannedWithTheBlockTurnedOnce() {
    var south = track(at(5, 1, 2), at(5, 1, 8));
    PartLowerer parts =
        _ ->
            Map.of(
                new Position(0, 0, 0),
                Part.of(BODY, "t", new BlockState(MARKER, Map.of("facing", "north"))));

    Planned planned = plan(world(), south, parts, extension("e", "mark"), stud("s", "e", "posts"));

    assertEquals(List.of(), planned.findingsOfTheParts());
    assertEquals(2, planned.cells().size());
    for (WriteCell cell : planned.cells()) {
      assertEquals(Map.of("facing", "east"), cell.to().properties());
      assertEquals(Optional.of(MARKER_DEFAULT), cell.to().optionalPayload());
    }
  }

  @Test
  void aTurnedStampWithATextIsRefusedWhateverBlockItsPartHas() {
    Part unlisted = of(BODY, UNLISTED, "{}");
    var turned = new Form.Stamp(at(1, 1, 1), 1, Map.of(new Position(0, 0, 0), unlisted));
    var straight = new Form.Stamp(at(1, 1, 1), 0, Map.of(new Position(0, 0, 0), unlisted));

    assertEquals(List.of("AE3003 undeclared_direction e"), causes(forms(turned)));
    assertEquals(List.of("AE5001 unlisted_block e"), causes(forms(straight)));
  }

  // ---- the causes of a part

  @Test
  void aTextForAnUnlistedBlockIsUnlistedBlockAndNoCauseOfThePayload() {
    String text = "{\"style\":\"a\"}";

    assertEquals(List.of("AE5001 unlisted_block e"), causes(forms(cell(of(BODY, UNLISTED, text)))));
    assertEquals(List.of("AE5001 unlisted_block e"), causes(forms(cell(of(BODY, UNLISTED, "{}")))));
  }

  @Test
  void aPartTheBlockDoesNotTakeGivesTheFirstCauseThatHoldsAndOnlyOne() {
    Part unknown = of(BODY, MARKER, "{\"nowhere\":1,\"style\":1}");
    Part noFamily = of(BODY, BARE, "{\"style\":1}");
    Part noDesign = of(BODY, PLAIN, "{\"label\":\"y\"}");
    Part typed = of(BODY, MARKER, "{\"style\":1}");
    Part plainStone = of(BODY, "minecraft:stone", "{\"nowhere\":1}");

    // Not at a design-set path: undeclared_field, before the type of the tag at style.
    assertEquals(List.of("AE5001 undeclared_field e"), causes(forms(cell(unknown))));
    assertEquals(List.of("AE5001 block_entity e"), causes(forms(cell(noFamily))));
    assertEquals(List.of("AE5001 undeclared_field e"), causes(forms(cell(noDesign))));
    assertEquals(List.of("AE5001 field_type e"), causes(forms(cell(typed))));
    assertEquals(List.of("AE5001 no_block_entity e"), causes(forms(cell(plainStone))));

    // A block entity with no family is block_entity with a text and without.
    assertEquals(
        List.of("AE5001 block_entity e"),
        causes(forms(cell(Part.of(BODY, "t", new BlockState(BARE, Map.of()))))));
  }

  @Test
  void anElementThatLosesTheCellItsPayloadPartSetsStillGetsTheCause() {
    var winner = extension("a", "mark");
    var loser = extension("b", "mark");
    Map<String, List<Form>> forms =
        Map.of(
            "a", List.of(cell(Part.of(BODY, "t", new BlockState("minecraft:stone", Map.of())))),
            "b", List.of(cell(of(ENVELOPE, "minecraft:stone", "{}"))));

    Planned planned = plan(world(), forms, winner, loser);

    assertEquals(List.of("AE5001 no_block_entity b"), planned.findings());
  }

  @Test
  void anElementOutsideTheBoundsGetsNoCauseOfThePayload() {
    Form outside = new Form.Cells(Map.of(new Position(1, 9, 1), of(BODY, "minecraft:stone", "{}")));

    assertEquals(List.of("AE5001 outside_bounds e"), causes(forms(outside)));
  }

  // ---- the bound on the planned payload

  // The text of the large family's tags: a list of ints, a byte and a string of the length given.
  private static String large(int ints, int characters) {
    return "{\"a\":["
        + "1,".repeat(ints - 1)
        + "1],\"b\":1b,\"s\":\""
        + "x".repeat(characters)
        + "\"}";
  }

  private static Planned largePart(String text) {
    return plan(world(), forms(cell(of(BODY, LARGE, text))), extension("e", "mark"));
  }

  @Test
  void aPlannedPayloadChargedExactlyTheBoundIsPlannedAndTwoMoreIsInvalid() {
    // The charge is 328 + 16 for each int + 2 for each character, worked out by hand.
    long charged = STRUCTURE + 16L * FITTING_INTS + 2L * 4;
    assertEquals(BOUND, charged);

    assertEquals(List.of(), largePart(large(FITTING_INTS, 4)).findings());
    assertEquals(List.of("AE3003 invalid_payload e"), largePart(large(FITTING_INTS, 5)).findings());
  }

  @Test
  void aPlannedPayloadChargedBetweenTheBoundAndTheQuotaIsInvalid() {
    // 328 + 16 * 128000 + 2 * 836 is 2,050,000 and 2,097,152 is the quota.
    assertEquals(2_050_000L, STRUCTURE + 16L * 128_000 + 2L * 836);

    assertEquals(List.of("AE3003 invalid_payload e"), largePart(large(128_000, 836)).findings());
  }

  @Test
  void aListOfManyIntsIsInvalidWhateverElseIsWrongWithTheText() {
    String invalid = "AE3003 invalid_payload e";
    String list = "\"a\":[" + "1,".repeat(139_999) + "1]";

    assertEquals(List.of(invalid), largePart("{" + list + "}").findings());
    // Not undeclared_field, though the tag zzz is no design-set tag, and not field_type, though b
    // is not a byte.
    assertEquals(List.of(invalid), largePart("{" + list + ",\"zzz\":1}").findings());
    assertEquals(List.of(invalid), largePart("{" + list + ",\"b\":\"x\"}").findings());
  }

  @Test
  void aTextOnAFamilyWithNoDesignSetWhoseDefaultIsOverTheBoundIsInvalidNotUndeclared() {
    Planned heavy = plan(world(), forms(cell(of(BODY, HEAVY, "{}"))), extension("e", "mark"));

    assertEquals(List.of("AE3003 invalid_payload e"), heavy.findings());
  }

  @Test
  void aPartWithNoTextAndADefaultOverTheBoundIsPlanned() {
    var part = Part.of(BODY, "t", new BlockState(HEAVY, Map.of()));

    Planned planned = plan(world(), forms(cell(part)), extension("e", "mark"));

    assertEquals(List.of(), planned.findings());
    assertEquals(1, planned.cells().size());
  }

  @Test
  void theChargeIsJudgedOnlyForABlockWithABlockEntityAndADefaultPayload() {
    String list = "\"a\":[" + "1,".repeat(139_999) + "1]";

    // A block with no block entity gets no_block_entity, and one with no family block_entity: the
    // size of the text is no matter for either.
    assertEquals(
        List.of("AE5001 no_block_entity e"),
        causes(forms(cell(of(BODY, "minecraft:stone", "{" + list + "}")))));
    assertEquals(
        List.of("AE5001 block_entity e"), causes(forms(cell(of(BODY, BARE, "{" + list + "}")))));
  }

  @Test
  void aSweepGivesTheCauseOfAnyPartOfItsProfile() {
    Form.Sweep sweep =
        new Form.Sweep(
            List.of(at(1, 1, 1), at(3, 1, 1)),
            List.of(
                new Section(0, 0, Part.of(BODY, "a", new BlockState("minecraft:stone", Map.of()))),
                new Section(1, 0, marker(BODY, "{\"style\":01}"))),
            List.of());

    assertEquals(List.of("AE3003 invalid_payload e"), causes(forms(sweep)));
  }

  // The large family as a load gives it: a default payload and a design set.
  private static Family largeFamily() {
    var tags = new LinkedHashMap<String, Nbt.Tag>();
    tags.put("a", new Nbt.Listed(3, List.of(integer(1))));
    tags.put("b", bite(0));
    tags.put("s", string(""));
    var origin = new Family.Origin(COMPONENT, "pack.jar");
    var declared = new Family.Declared("{}", "sha256:" + "0".repeat(64));
    var writes =
        new Family.Writes(
            Optional.of(Nbt.encode(compound(tags))),
            new Mask(List.of(), List.of(), List.of()),
            List.of(),
            List.of(List.of("a"), List.of("b"), List.of("s")));
    var behavior = new Family.Behavior(new TreeMap<>(), Optional.empty(), Optional.empty(), false);
    return new Family(LARGE, origin, declared, writes, behavior);
  }

  @Test
  void theInputsThePlannerGivesLoweringHoldTheDesignSetsOfTheFamilies() {
    FamilyDeclarations declared = Planner.declarationsOf(List.of(largeFamily()));
    var element = extension("e", "mark");
    var site =
        new Site("minecraft:overworld", BOUNDS, List.of(), List.of(element), List.of(), List.of());

    Lowering.Inputs inputs =
        Planner.loweringInputs(
            site, world(), registry(), ElementData.raw(Map.of()), declared, GroupSettings.NONE);
    List<Lowered> lowered =
        Lowering.lower(
            kinds(
                forms(cell(of(BODY, LARGE, "{\"a\":[" + "1,".repeat(139_999) + "1]}"))),
                _ -> Map.of()),
            inputs);

    // The text sets only the tag a, which is over the bound once it replaces the default's tag, and
    // that is so only when lowering holds the design sets.
    assertEquals(Map.of(LARGE, declared.payloads().get(LARGE)), inputs.payloads());
    assertEquals(declared.designSets(), inputs.designSets());
    assertEquals(Set.of(Cause.INVALID_PAYLOAD), ((Lowered.Unresolved) lowered.getFirst()).causes());
  }

  // ---- the design cells of a block entity

  private static final String DESIGN_TEXT = "{\"lanes\":[4],\"style\":\"dashed\"}";

  // A world whose cell at (1, 1, 1), where the marker part goes, holds the marker with a payload.
  private static StoredSnapshot holding(String payload) {
    var marker = new Content.WithPayload(MARKER, Map.of("facing", "north"), payload);
    var chunk =
        new SnapshotChunk.Ok(
            new ChunkPos(0, 0),
            List.of(PlanData.STONE, PlanData.AIR, marker),
            List.of(
                new SnapshotChunk.Run(0, 256),
                new SnapshotChunk.Run(1, 17),
                new SnapshotChunk.Run(2, 1),
                new SnapshotChunk.Run(1, 4096 - 256 - 18)));
    return PlanData.snapshot(0, 0, 1, 1, List.of(chunk));
  }

  // The payload the plan gives the marker of the design text.
  private static String plannedPayload() {
    return one(DESIGN_TEXT).cells().getFirst().to().optionalPayload().orElseThrow();
  }

  private static String with(String payload, String name, Nbt.Tag tag) {
    var entries = new TreeMap<String, Nbt.Tag>(CodePointOrder.INSTANCE);
    entries.putAll(Nbt.parse(payload).orElseThrow().entries());
    entries.put(name, tag);
    return Nbt.encode(compound(entries));
  }

  /// The one design run of the design text planned against a world, and the count of cells the plan
  /// writes.
  private record DesignRun(DesignCells.Owned run, int writes) {}

  // Plans the design text against the world with its design cells, and holds its one run to the
  // marker the text sets, not held.
  private static DesignRun designRun(StoredSnapshot world) {
    var site =
        new Site(
            "minecraft:overworld",
            BOUNDS,
            List.of(),
            List.of(extension("e", "mark")),
            List.of(),
            List.of());
    List<Lowered> lowered =
        Lowering.lower(
            kinds(forms(cell(marker(BODY, DESIGN_TEXT))), _ -> Map.of()), inputs(site, world));
    CellPlanner.Designed designed =
        CellPlanner.planWithDesign(
            new CellPlanner.SiteInput(site, lowered),
            new CellPlanner.Stored(world, registry()),
            families(),
            new CellPlanner.Declared(Conditions.NONE, Rules.NONE, Reports.NONE));

    List<DesignCells.Run> runs = designed.design().get().runs();
    assertEquals(1, runs.size(), runs::toString);
    var run = (DesignCells.Owned) runs.getFirst();
    assertEquals(MARKER, run.block());
    assertEquals(Map.of("facing", "north"), run.properties());
    assertFalse(run.held());
    return new DesignRun(run, designed.planned().cells().size());
  }

  // A run in place, whose cell the plan leaves out.
  private static void assertInPlace(StoredSnapshot world) {
    DesignRun found = designRun(world);

    assertTrue(found.run().inPlace(), found::toString);
    assertEquals(0, found.writes());
  }

  // A run not in place, whose cell the plan writes.
  private static void assertNotInPlace(StoredSnapshot world) {
    DesignRun found = designRun(world);

    assertFalse(found.run().inPlace(), found::toString);
    assertEquals(1, found.writes());
  }

  @Test
  void aDesignCellOverAirIsNotInPlace() {
    assertNotInPlace(world());
  }

  @Test
  void aDesignCellWhoseWorldHoldsThePlannedPayloadIsInPlace() {
    assertInPlace(holding(plannedPayload()));
  }

  @Test
  void aDesignCellWhoseWorldDiffersOnlyInAMaskedTagIsInPlace() {
    assertInPlace(holding(with(plannedPayload(), "Owner", string("someone"))));
  }

  @Test
  void aDesignCellWhoseWorldDiffersInADesignSetTagIsNotInPlace() {
    assertNotInPlace(holding(with(plannedPayload(), "style", string("solid"))));
  }

  @Test
  void aDesignCellWhoseWorldDiffersInAFixedTagIsNotInPlace() {
    assertNotInPlace(holding(with(plannedPayload(), "width", bite(4))));
  }

  @Test
  void aDesignCellWhoseWorldHoldsTheDefaultPayloadIsNotInPlace() {
    assertNotInPlace(holding(MARKER_DEFAULT));
  }
}
