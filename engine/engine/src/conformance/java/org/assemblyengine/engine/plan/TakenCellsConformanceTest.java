package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.FindingCells;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.cells.CellPlanner;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.compose.WriteCell;
import org.assemblyengine.engine.plan.core.Conditions;
import org.assemblyengine.engine.plan.core.FamilyDeclarations;
import org.assemblyengine.engine.plan.core.Reports;
import org.assemblyengine.engine.plan.core.Rules;
import org.assemblyengine.engine.plan.lower.Lowering;
import org.assemblyengine.engine.registry.Lowers;
import org.assemblyengine.engine.registry.Registration;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Firmness;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Nbt;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.RegistryFixtures;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Runs every case under `engine/conformance/fixtures/taken-cells` through the real lowering and
/// cell planner, over a chunk of air. A case states the elements of a site and the forms each
/// element's lowerer returned, and `findings.txt` gives the findings of the codes the cases are
/// about, so the physical warnings of building in the air are not compared. A plan that does not
/// block is made again over the snapshot with its cells written, which must write nothing and have
/// the same findings. The cases are found by listing the directory, so a new case runs without a
/// change here and an empty directory fails.
class TakenCellsConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "taken-cells");
  private static final String OVERWORLD = "minecraft:overworld";
  private static final String COMPONENT = "fixture.taken";
  private static final int CHUNK = 16;
  private static final Set<Code> STATED =
      Set.of(Code.CONFLICT, Code.TAKEN_FROM_SOLVED, Code.PLAN_CELLS);
  private static final Content AIR = WriteCell.AIR;
  private static final String SIGN = "minecraft:oak_sign";
  // The default payload of a sign, whose one tag is an empty string.
  private static final Map<String, String> PAYLOADS =
      Map.of(
          SIGN,
          Nbt.encode(new Nbt.Compound(new TreeMap<>(Map.of("text", new Nbt.Raw(8, "\0\0"))))));
  private static final FamilyDeclarations FAMILIES =
      new FamilyDeclarations(
          PAYLOADS,
          Map.of(),
          Map.of(),
          Map.of(),
          Set.of(),
          Map.of(),
          Map.of(),
          Map.of(SIGN, List.of(List.of("text"))));

  /// One case: what a site holds and the lines of its `findings.txt`.
  private record Case(
      List<Site.Element> cells,
      List<Site.Extension> extensions,
      SortedMap<String, List<Form>> forms,
      List<String> findings) {}

  @TestFactory
  Stream<DynamicTest> everyCase() throws IOException {
    List<Path> directories;
    try (Stream<Path> entries = Files.list(FIXTURES)) {
      directories = entries.filter(Files::isDirectory).sorted().toList();
    }
    assertFalse(directories.isEmpty(), "the taken cells fixtures hold no case");

    return directories.stream()
        .map(directory ->
            dynamicTest(directory.getFileName().toString(), () -> run(read(directory))));
  }

  private static void run(Case each) {
    CellPlanner.Planned first = plan(each, snapshot(List.of()));
    check(each, first.findings());

    boolean blocked =
        first.findings().stream()
            .anyMatch(finding -> Finding.Standing.of(finding, Set.of()) == Finding.Standing.ERROR);
    if (!blocked) {
      CellPlanner.Planned again = plan(each, snapshot(first.cells()));
      assertEquals(List.of(), again.cells(), "the plan made again writes nothing");
      check(each, again.findings());
    }
  }

  private static CellPlanner.Planned plan(Case each, StoredSnapshot snapshot) {
    var site =
        new Site(
            OVERWORLD,
            new Box(new Position(0, 0, 0), new Position(CHUNK - 1, CHUNK - 1, CHUNK - 1)),
            each.cells(),
            each.extensions(),
            List.of(),
            List.of());
    Registry registry = registry();
    List<Lowered> lowered =
        Lowering.lower(
            List.of(registration(each, "solved", true), registration(each, "plain", false)),
            new Lowering.Inputs(site, snapshot, registry, Map.of(), PAYLOADS, Map.of()));

    return CellPlanner.plan(
        new CellPlanner.SiteInput(site, lowered),
        new CellPlanner.Stored(snapshot, registry),
        FAMILIES,
        new CellPlanner.Declared(Conditions.NONE, Rules.NONE, Reports.NONE));
  }

  // The findings of the stated codes, against `findings.txt`.
  private static void check(Case each, List<Finding> findings) {
    List<Finding.Named> stated =
        findings.stream()
            .filter(finding -> STATED.contains(finding.code()))
            .map(Finding.Named.class::cast)
            .toList();
    var headers = new ArrayList<String>();
    for (Finding.Named finding : stated) {
      var place = (Place.Position) finding.place();
      headers.add(
          finding.code().text()
              + " "
              + finding.cause().text()
              + " "
              + place.path()
              + " "
              + place.line()
              + ":"
              + place.column()
              + (finding.code() == Code.TAKEN_FROM_SOLVED ? "|" + finding.name() : ""));
    }

    var expected = new ArrayList<String>();
    for (String line : each.findings()) {
      String[] fields = line.split("\\|", -1);
      expected.add(fields.length == 1 ? line : fields[0] + "|" + fields[1]);
    }
    assertEquals(expected, headers, "findings.txt");

    for (int i = 0; i < stated.size(); i++) {
      String[] fields = each.findings().get(i).split("\\|", -1);
      if (fields.length > 1) {
        Finding.Named finding = stated.get(i);
        assertEquals(Finding.Standing.WARNING, Finding.Standing.of(finding, Set.of()), fields[0]);
        assertEquals(
            fields[1]
                + " shares cells with another element, and the solved one written first loses"
                + " them: "
                + fields[2],
            finding.message());
        assertEquals(listed(fields[3]), finding.cells(), each.findings().get(i));
      }
    }
  }

  // The cells a finding lists of those the field names.
  private static FindingCells listed(String field) {
    List<FindingCells.Cell> all =
        Stream.of(field.split(";", -1))
            .map(TakenCellsConformanceTest::position)
            .map(at -> new FindingCells.Cell(at.x(), at.y(), at.z()))
            .toList();
    int listed = Math.min(all.size(), FindingCells.CAP);

    return new FindingCells(all.subList(0, listed), all.size() - listed);
  }

  private static Registration registration(Case each, String kind, boolean solved) {
    var roles = new TreeMap<String, Role>(CodePointOrder.INSTANCE);
    for (String spatialClass : List.of("body", "surface", "overlay", "envelope", "earth")) {
      Role role = role(spatialClass);
      roles.put(role.name().text(), role);
    }
    // The kind with no solved data still names a data file, which alone does not make it solved.
    Member data =
        new Member(
            new Name(solved ? "answer" : "kit"),
            Member.Type.DATA_FILE,
            Member.Presence.OPTIONAL,
            List.of(),
            List.of(),
            solved ? Member.DataFileKind.SOLVED : Member.DataFileKind.KIT,
            false);
    Lowerer lowerer = element -> each.forms().getOrDefault(element.name().text(), List.of());

    return new Registration(
        kind, COMPONENT, List.of(data), List.of(), List.of(), new Lowers.Forms(lowerer), roles);
  }

  // The role of the parts of the class that a case writes.
  private static Role role(String spatialClass) {
    return new Role(
        new RoleName("taken:" + spatialClass),
        SpatialClass.valueOf(spatialClass.toUpperCase(Locale.ROOT)),
        Scope.UNSCOPED);
  }

  private static Registry registry() {
    var none = new Registry.States(Map.of(), Map.of());
    var blocks = new TreeMap<String, Registry.Family>();
    blocks.put("minecraft:air", RegistryFixtures.family(none));
    blocks.put("minecraft:dirt", RegistryFixtures.family(none));
    blocks.put("minecraft:stone", RegistryFixtures.family(none));
    blocks.put(
        "minecraft:log",
        RegistryFixtures.family(
            new Registry.States(Map.of("axis", List.of("x", "y", "z")), Map.of("axis", "y"))));
    blocks.put(SIGN, RegistryFixtures.family(none, RegistryFixtures.blockEntity()));

    return new Registry("1.20.1", Map.of("minecraft", "1.20.1"), blocks);
  }

  // The chunk at the origin, of air apart from the cells written.
  private static StoredSnapshot snapshot(List<WriteCell> written) {
    var held = new LinkedHashMap<Position, Content>();
    written.forEach(cell -> held.put(cell.at(), cell.to()));
    var palette = new ArrayList<Content>(List.of(AIR));
    var runs = new ArrayList<SnapshotChunk.Run>();
    int index = -1;
    int length = 0;
    for (int i = 0; i < CHUNK * CHUNK * CHUNK; i++) {
      var at = new Position(i % CHUNK, i / (CHUNK * CHUNK), i / CHUNK % CHUNK);
      Content content = held.getOrDefault(at, AIR);
      if (!palette.contains(content)) {
        palette.add(content);
      }
      int next = palette.indexOf(content);
      if (next != index && length > 0) {
        runs.add(new SnapshotChunk.Run(index, length));
        length = 0;
      }
      index = next;
      length++;
    }
    runs.add(new SnapshotChunk.Run(index, length));

    return new StoredSnapshot(
        OVERWORLD,
        0,
        0,
        CHUNK,
        new Snapshot.Area(0, 0, 1, 1),
        List.of(new SnapshotChunk.Ok(new ChunkPos(0, 0), palette, runs)));
  }

  private static Case read(Path directory) throws IOException {
    var places = new LinkedHashMap<String, Place.Position>();
    var kinds = new LinkedHashMap<String, String>();
    var named = new LinkedHashMap<String, List<String>>();
    var cells = new ArrayList<Site.Element>();
    var forms = new TreeMap<String, List<Form>>(CodePointOrder.INSTANCE);
    for (String line : Files.readAllLines(directory.resolve("site.txt"), StandardCharsets.UTF_8)) {
      String[] f = line.split("\\|", -1);
      switch (f[1]) {
        case "solved", "plain", "cells" -> {
          kinds.put(f[0], f[1]);
          named.put(f[0], f[2].equals("-") ? List.of() : List.of(f[2].split(",", -1)));
          String[] place = f[3].split(":", -1);
          places.put(
              f[0],
              new Place.Position(place[0], Integer.parseInt(place[1]), Integer.parseInt(place[2])));
        }
        case "box" ->
            cells.add(
                new Site.Element(
                    f[0], places.get(f[0]), box(f[3], f[4]), "minecraft:" + f[2], false));
        case "solid" ->
            forms
                .computeIfAbsent(f[0], _ -> new ArrayList<>())
                .add(new Form.Solid(box(f[3], f[4]), part(f)));
        default -> throw new IllegalArgumentException("a form is not " + f[1]);
      }
    }

    var extensions = new ArrayList<Site.Extension>();
    kinds.forEach((name, kind) -> {
      if (!kind.equals("cells")) {
        List<String> names = named.get(name);
        Map<String, Site.MemberValue> members =
            names.isEmpty() ? Map.of() : Map.of("names", new Site.MemberValue.ElementsValue(names));
        extensions.add(
            new Site.Extension(name, places.get(name), COMPONENT, kind, members, Map.of()));
      }
    });
    Path findings = directory.resolve("findings.txt");

    return new Case(
        cells,
        extensions,
        forms,
        Files.exists(findings) ? Files.readAllLines(findings, StandardCharsets.UTF_8) : List.of());
  }

  // The part of a `solid` line: its block, written as `log[axis=x]`, under the role of its class,
  // `body` when the line names none, with the payload text that follows the class.
  private static Part part(String[] line) {
    String written = line[2];
    String spatialClass = line.length > 5 ? line[5] : "body";
    int bracket = written.indexOf('[');
    String block = "minecraft:" + (bracket < 0 ? written : written.substring(0, bracket));
    var properties = new TreeMap<String, String>(CodePointOrder.INSTANCE);
    if (bracket >= 0) {
      String listed = written.substring(bracket + 1, written.length() - 1);
      for (String property : listed.split(",", -1)) {
        String[] pair = property.split("=", -1);
        properties.put(pair[0], pair[1]);
      }
    }
    var state = new BlockState(block, properties);
    if (line.length > 6) {
      return Part.withPayload(role(spatialClass), "a", state, line[6]);
    }

    return spatialClass.equals("earth")
        ? Part.earth(role(spatialClass), "a", state, Firmness.FIRM)
        : Part.of(role(spatialClass), "a", state);
  }

  private static Box box(String min, String max) {
    return new Box(position(min), position(max));
  }

  private static Position position(String text) {
    String[] f = text.split(",", -1);
    return new Position(Long.parseLong(f[0]), Long.parseLong(f[1]), Long.parseLong(f[2]));
  }
}
