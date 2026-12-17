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
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.cells.CellPlanner;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.core.Conditions;
import org.assemblyengine.engine.plan.core.FamilyDeclarations;
import org.assemblyengine.engine.plan.core.Reports;
import org.assemblyengine.engine.plan.core.Rules;
import org.assemblyengine.engine.plan.lower.Lowering;
import org.assemblyengine.engine.registry.Lowers;
import org.assemblyengine.engine.registry.Registration;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.Part;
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
import org.junit.jupiter.api.TestFactory;

/// Runs every case under `engine/conformance/fixtures/data-only-kinds` through the real engine. A
/// case is one extension element in a world of air. Its kind is registered as the case's
/// declaration says: a data-only kind has no lowerer, and any other kind has one whose forms the
/// case's output gives, none for `none`, an air cell for `in_place`, which the world already holds,
/// and a stone cell for `written`. The element is lowered by `Lowering` and planned by the cell
/// planner, and the findings of `AE5007` it gets are compared with the case's finding. The cases
/// are found by reading `cases.txt`, so a new case runs without a change here and an empty file
/// fails.
class DataOnlyKindsConformanceTest {
  private static final Path CASES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "data-only-kinds", "cases.txt");
  private static final String OVERWORLD = "minecraft:overworld";
  private static final String COMPONENT = "fixture.data";
  private static final String KIND = "kind";
  private static final String AIR = "minecraft:air";
  private static final String STONE = "minecraft:stone";
  private static final String NONE = "-";
  private static final Position ORIGIN = new Position(0, 0, 0);
  private static final Box BOUNDS = new Box(ORIGIN, new Position(15, 15, 15));

  /// One case of `cases.txt`.
  ///
  /// @param name the case's name
  /// @param declaration `data_only` or `undeclared`
  /// @param output `none`, `in_place` or `written`
  /// @param finding `-`, or `AE5007` and its cause
  private record Case(String name, String declaration, String output, String finding) {
    static Case read(String line) {
      String[] fields = line.split("\\|", -1);
      assertEquals(5, fields.length, line);
      return new Case(fields[0], fields[2], fields[3], fields[4]);
    }
  }

  @TestFactory
  Stream<DynamicTest> everyCase() throws IOException {
    List<String> lines = Files.readAllLines(CASES, StandardCharsets.UTF_8);
    assertFalse(lines.isEmpty(), "the data-only kinds fixtures hold no case");

    return lines.stream().map(Case::read).map(each -> dynamicTest(each.name(), () -> run(each)));
  }

  private void run(Case each) {
    var extension =
        new Site.Extension(
            "element", new Place.Position("element.ae", 1, 1), COMPONENT, KIND, Map.of(), Map.of());
    var site = new Site(OVERWORLD, BOUNDS, List.of(), List.of(extension), List.of(), List.of());
    StoredSnapshot snapshot = snapshot();
    Registry registry = registry();

    List<Lowered> lowered =
        Lowering.lower(
            List.of(registration(each)),
            new Lowering.Inputs(site, snapshot, registry, Map.of(), Map.of(), Map.of()));
    CellPlanner.Planned planned =
        CellPlanner.plan(
            new CellPlanner.SiteInput(site, lowered),
            new CellPlanner.Stored(snapshot, registry),
            FamilyDeclarations.NONE,
            new CellPlanner.Declared(Conditions.NONE, Rules.NONE, Reports.NONE));

    assertEquals(List.of(each.finding()), unchangedFindings(planned), each.name());
  }

  // The finding of `AE5007` the element got, or a single `-` when it got none.
  private static List<String> unchangedFindings(CellPlanner.Planned planned) {
    var lines = new ArrayList<String>();
    for (Finding finding : planned.findings()) {
      var named = assertInstanceOf(Finding.Named.class, finding);
      if (named.code() == Code.PLAN_UNCHANGED) {
        lines.add(named.code().text() + " " + named.cause().text());
      }
    }

    return lines.isEmpty() ? List.of(NONE) : lines;
  }

  private static Registration registration(Case each) {
    var role = new Role(new RoleName("data:body"), SpatialClass.BODY, Scope.UNSCOPED);
    var roles = new TreeMap<String, Role>(CodePointOrder.INSTANCE);
    roles.put(role.name().text(), role);

    Lowers lowers =
        each.declaration().equals("data_only")
            ? new Lowers.DataOnly()
            : new Lowers.Forms(lowerer(role, each.output()));
    return new Registration(KIND, COMPONENT, List.of(), List.of(), List.of(), lowers, roles);
  }

  // A lowerer that gives no form, an air cell or a stone cell at the origin.
  private static Lowerer lowerer(Role role, String output) {
    return element ->
        switch (output) {
          case "none" -> List.of();
          case "in_place" -> List.of(cell(role, AIR));
          default -> List.of(cell(role, STONE));
        };
  }

  private static Form cell(Role role, String block) {
    Part part = Part.of(role, "a", new BlockState(block, Map.of()));
    return new Form.Cells(Map.of(ORIGIN, part));
  }

  private static Registry registry() {
    var blocks = new TreeMap<String, Registry.Family>();
    var none = new Registry.States(Map.of(), Map.of());
    for (String name : List.of(AIR, STONE)) {
      blocks.put(name, RegistryFixtures.family(none));
    }

    return new Registry("1.20.1", Map.of("minecraft", "1.20.1"), blocks);
  }

  // One chunk of air that covers the bounds.
  private static StoredSnapshot snapshot() {
    var palette = List.<Content>of(new Content.Plain(AIR, Map.<String, String>of()));
    var runs = List.of(new SnapshotChunk.Run(0, 16L * 16 * 16));
    var chunk = new SnapshotChunk.Ok(new ChunkPos(0, 0), palette, runs);

    return new StoredSnapshot(OVERWORLD, 0, 0, 16, new Snapshot.Area(0, 0, 1, 1), List.of(chunk));
  }
}
