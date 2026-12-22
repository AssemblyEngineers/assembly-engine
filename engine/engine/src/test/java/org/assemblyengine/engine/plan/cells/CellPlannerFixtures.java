package org.assemblyengine.engine.plan.cells;

import static org.assemblyengine.engine.plan.PlanData.AIR;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.plan.compose.ConfirmCell;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.compose.PlanCell;
import org.assemblyengine.engine.plan.compose.WriteCell;
import org.assemblyengine.engine.plan.core.Conditions;
import org.assemblyengine.engine.plan.core.Connection;
import org.assemblyengine.engine.plan.core.Corner;
import org.assemblyengine.engine.plan.core.FamilyDeclarations;
import org.assemblyengine.engine.plan.core.Post;
import org.assemblyengine.engine.plan.core.Reports;
import org.assemblyengine.engine.plan.core.Rules;
import org.assemblyengine.engine.registry.Family;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.RegistryFixtures;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.world.Coordinates;
import org.assemblyengine.world.physics.Physics;
import org.assemblyengine.world.snapshot.StoredSnapshot;

/// Builds registries, snapshots and declared plans shared by cell and wall-post tests.
final class CellPlannerFixtures {
  static final String FENCE = "minecraft:oak_fence";
  static final String BARS = "minecraft:iron_bars";
  static final String SLAB = "minecraft:oak_slab";

  static CellPlanner.Planned plan(StoredSnapshot snapshot, Site.Element... elements) {
    return plan(PlanData.site(elements), snapshot, PlanData.registry(), Map.of(), List.of());
  }

  static CellPlanner.Planned plan(
      Map<String, Family> families, StoredSnapshot snapshot, Site.Element... elements) {
    return plan(PlanData.site(elements), snapshot, PlanData.registry(), families, List.of());
  }

  static CellPlanner.Planned plan(
      StoredSnapshot snapshot,
      List<Box> protections,
      List<Lowered> lowered,
      Site.Element... elements) {
    var site =
        new Site(
            "minecraft:overworld",
            PlanData.BOUNDS,
            List.of(elements),
            lowered.stream().map(Lowered::element).toList(),
            protections,
            List.of());

    return plan(site, snapshot, PlanData.supported(), Map.of(), lowered);
  }

  // The plan with the default payloads and connection rules of the families, as the planner gives
  // them from the families a load gives.
  static CellPlanner.Planned plan(
      Site site,
      StoredSnapshot snapshot,
      Registry registry,
      Map<String, Family> families,
      List<Lowered> lowered) {
    return CellPlanner.plan(
        new CellPlanner.SiteInput(site, lowered),
        new CellPlanner.Stored(snapshot, registry),
        declarations(families),
        new CellPlanner.Declared(Conditions.NONE, Rules.NONE, Reports.NONE));
  }

  // The same plan with the design cells beside it.
  static CellPlanner.Designed designed(
      Site site,
      StoredSnapshot snapshot,
      Registry registry,
      Map<String, Family> families,
      List<Lowered> lowered) {
    return CellPlanner.planWithDesign(
        new CellPlanner.SiteInput(site, lowered),
        new CellPlanner.Stored(snapshot, registry),
        declarations(families),
        new CellPlanner.Declared(Conditions.NONE, Rules.NONE, Reports.NONE));
  }

  // What the families declare, as the planner gets it from the families a load gives.
  private static FamilyDeclarations declarations(Map<String, Family> families) {
    var payloads = new TreeMap<String, String>();
    var connections = new TreeMap<String, SortedMap<String, Connection>>();
    var physics = new TreeMap<String, Physics>();
    var posts = new TreeMap<String, Post>();
    var raisers = new TreeSet<String>();
    var merges = new TreeMap<String, List<String>>();
    var masks = new TreeMap<String, Mask>();
    var corners = new TreeMap<String, Corner>();

    families.forEach((block, family) -> {
      family.corner().ifPresent(declared -> corners.put(block, declared));
      family.defaultPayload().ifPresent(payload -> payloads.put(block, payload));
      masks.put(block, family.mask());

      if (!family.merge().isEmpty()) {
        merges.put(block, family.merge());
      }

      connections.put(block, family.connections());
      family.physics().ifPresent(declared -> physics.put(block, declared));
      family.post().ifPresent(declared -> posts.put(block, declared));

      if (family.raisesPost()) {
        raisers.add(block);
      }
    });

    return new FamilyDeclarations(
        payloads, connections, physics, posts, raisers, merges, masks, Map.of(), corners);
  }

  static Family family(String block, Family.Writes writes, Family.Behavior behavior) {
    var origin = new Family.Origin("fixture.pack", "fixture.pack.jar");
    var declared = new Family.Declared("{}", "sha256:" + "0".repeat(64));

    return new Family(block, origin, declared, writes, behavior);
  }

  static final Lowered.SetCell UNOWNED_AIR =
      new Lowered.SetCell(
          "minecraft:air", Map.of(), Optional.empty(), Lowered.Standing.AIR, Optional.empty());

  // A block pack family of the block, of the pack `fixture.pack`, with the default payload and the
  // connection rules, whose mask names each property a rule predicts.
  static Family family(String block, Map<String, Connection> rules) {
    return family(
        block,
        new Family.Writes(Optional.empty(), mask(rules), List.of(), List.of()),
        new Family.Behavior(new TreeMap<>(rules), Optional.empty(), Optional.empty(), false));
  }

  // A block pack family of the block with the connection rules and a mask that names nothing, so
  // a cell is in place only when it holds exactly the content planned for it.
  static Family unmasked(String block, Map<String, Connection> rules) {
    return family(
        block,
        new Family.Writes(
            Optional.empty(), new Mask(List.of(), List.of(), List.of()), List.of(), List.of()),
        new Family.Behavior(new TreeMap<>(rules), Optional.empty(), Optional.empty(), false));
  }

  static Family family(String block, String payload, Map<String, Connection> rules) {
    return family(
        block,
        new Family.Writes(Optional.of(payload), mask(rules), List.of(), List.of()),
        new Family.Behavior(new TreeMap<>(rules), Optional.empty(), Optional.empty(), false));
  }

  static Family family(String block, Map<String, Connection> rules, Physics physics) {
    return family(
        block,
        new Family.Writes(Optional.empty(), mask(rules), List.of(), List.of()),
        new Family.Behavior(new TreeMap<>(rules), Optional.of(physics), Optional.empty(), false));
  }

  private static Mask mask(Map<String, Connection> rules) {
    return new Mask(List.copyOf(new TreeSet<>(rules.keySet())), List.of(), List.of());
  }

  // An extension element of `fixture.shapes` at line 2 of its file.
  static Site.Extension extension(String name) {
    return new Site.Extension(
        name, new Place.Position(name + ".ae", 2, 7), "fixture.shapes", "slab", Map.of(), Map.of());
  }

  // A set cell owned by the element under a `body` role of the fixture component.
  static Lowered.SetCell owned(String element, String block, Map<String, String> state) {
    return new Lowered.SetCell(
        block,
        state,
        Optional.of(owner(element, "body")),
        Lowered.Standing.STRUCTURE,
        Optional.empty());
  }

  static Lowered.SetCell set(
      String element, String spatialClass, String block, Lowered.Standing standing) {
    return new Lowered.SetCell(
        block, Map.of(), Optional.of(owner(element, spatialClass)), standing, Optional.empty());
  }

  // The element as the owner of a cell under the fixture component's role of the class given,
  // which the role is named after.
  static PlanCell.Owner owner(String element, String spatialClass) {
    return new PlanCell.Owner(
        element, new PlanCell.Role("fixture.shapes:" + spatialClass, spatialClass, false));
  }

  // An extension element that composed to the cells, with none outside the bounds.
  static Lowered.Composed composed(String name, Map<Position, Lowered.SetCell> cells) {
    return composed(name, cells, false);
  }

  // An extension element that composed to the cells inside the bounds, and to a cell outside them
  // when `outside` is true.
  static Lowered.Composed composed(
      String name, Map<Position, Lowered.SetCell> cells, boolean outside) {
    var sorted = new TreeMap<Position, Lowered.SetCell>(Coordinates.BOTTOM_UP);
    sorted.putAll(cells);

    return PlanData.composed(extension(name), sorted, outside);
  }

  // A confirm cell that the element of the name adopts under `core:base`.
  static ConfirmCell confirm(Position at, Content from, String element) {
    return new ConfirmCell(at, from, new PlanCell.Owner(element, PlanCell.Role.BASE));
  }

  // A finding as its code, its cause and the element it names.
  static List<String> described(CellPlanner.Planned planned) {
    return planned.findings().stream()
        .map(finding -> {
          var named = assertInstanceOf(Finding.Named.class, finding);

          return named.code().text() + " " + named.cause().text() + " " + named.name();
        })
        .toList();
  }

  // The cells of a plan that has no finding but the physical rule's. The tests that use this set
  // blocks in a chunk of air to pin their cells, and a block set in the air floats, so the rule
  // raises its finding for them; `FloatingComponentsTest` pins that behavior.
  static List<WriteCell> cells(CellPlanner.Planned planned) {
    assertEquals(
        List.of(),
        planned.findings().stream()
            .filter(finding -> finding.code() != Code.PHYSICAL_COMPONENT)
            .toList());

    return planned.cells();
  }

  // A chunk of 16 layers from y 0, of air but for the cells given, which are inside it.
  static SnapshotChunk.Ok chunk(int cx, int cz, Map<Position, Content> cells) {
    var contents = new ArrayList<Content>();

    for (int i = 0; i < 16 * 256; i++) {
      contents.add(AIR);
    }

    cells.forEach((at, content) ->
        contents.set(
            Math.toIntExact(
                (at.y() * 16 + Math.floorMod(at.z(), 16)) * 16 + Math.floorMod(at.x(), 16)),
            content));

    var palette = new ArrayList<Content>();
    var runs = new ArrayList<SnapshotChunk.Run>();

    for (Content content : contents) {
      int index = palette.indexOf(content);

      if (index < 0) {
        index = palette.size();
        palette.add(content);
      }

      if (!runs.isEmpty() && runs.getLast().paletteIndex() == index) {
        runs.set(runs.size() - 1, new SnapshotChunk.Run(index, runs.getLast().count() + 1));
      } else {
        runs.add(new SnapshotChunk.Run(index, 1));
      }
    }

    return new SnapshotChunk.Ok(new ChunkPos(cx, cz), palette, runs);
  }

  // A snapshot of the one chunk at the origin that `chunk` gives for the cells.
  static StoredSnapshot holding(Map<Position, Content> cells) {
    return PlanData.snapshot(0, 0, 1, 1, List.of(chunk(0, 0, cells)));
  }

  // A snapshot of the chunk at the origin with a run of stone in the cell order (y, z, x).
  static StoredSnapshot stoneAt(int stoneStart, int stoneLength) {
    boolean stoneFirst = stoneStart == 0;
    int air = stoneFirst ? 1 : 0;
    int stone = stoneFirst ? 0 : 1;
    var runs = new ArrayList<SnapshotChunk.Run>();

    if (!stoneFirst) {
      runs.add(new SnapshotChunk.Run(air, stoneStart));
    }

    runs.add(new SnapshotChunk.Run(stone, stoneLength));
    runs.add(new SnapshotChunk.Run(air, 4096 - stoneStart - stoneLength));

    List<Content> palette =
        stoneFirst ? List.of(PlanData.STONE, AIR) : List.of(AIR, PlanData.STONE);

    return PlanData.snapshot(
        0, 0, 1, 1, List.of(new SnapshotChunk.Ok(new ChunkPos(0, 0), palette, runs)));
  }

  // The blocks of `PlanData.supported()` with a fence whose `east` and `west` are each true or
  // false, bars that have a property for each direction, and a chest that has an `east` too. The
  // fence's default state has `east` true and `west` false, so a prediction of either value shows
  // against what the design sets.
  static Registry fenced() {
    var blocks = new LinkedHashMap<>(PlanData.supported().blocks());
    List<String> values = List.of("true", "false");
    var sides = new TreeMap<String, List<String>>();
    var unconnected = new TreeMap<String, String>();

    for (Registry.Direction direction : Registry.Direction.values()) {
      sides.put(side(direction), values);
      unconnected.put(side(direction), "false");
    }

    blocks.put(BARS, RegistryFixtures.family(new Registry.States(sides, unconnected)));
    blocks.put(
        FENCE,
        RegistryFixtures.family(
            new Registry.States(
                Map.of("east", values, "west", values), Map.of("east", "true", "west", "false"))));
    blocks.put(
        "minecraft:chest",
        RegistryFixtures.family(
            new Registry.States(Map.of("east", values), Map.of("east", "false")),
            RegistryFixtures.blockEntity()));

    return new Registry("1.20.1", Map.of("minecraft", "1.20.1"), blocks);
  }

  // The name of the property of a side, which is the name of its direction.
  static String side(Registry.Direction direction) {
    return direction.name().toLowerCase(Locale.ROOT);
  }

  // An entry that matches the block in any state.
  static Connection.Neighbor any(String block) {
    return new Connection.Neighbor.Block(block, Map.of());
  }

  static CellPlanner.Planned predicted(
      Registry registry,
      Map<String, Family> families,
      StoredSnapshot snapshot,
      List<Lowered> lowered,
      Site.Element... elements) {
    var site =
        new Site(
            "minecraft:overworld",
            PlanData.BOUNDS,
            List.of(elements),
            lowered.stream().map(Lowered::element).toList(),
            List.of(),
            List.of());

    return plan(site, snapshot, registry, families, lowered);
  }

  static CellPlanner.Planned predicted(
      Map<String, Family> families,
      StoredSnapshot snapshot,
      List<Lowered> lowered,
      Site.Element... elements) {
    return predicted(fenced(), families, snapshot, lowered, elements);
  }

  static WriteCell write(
      Position at, Content from, Content to, String element, String spatialClass) {
    return new WriteCell(at, from, to, Optional.of(owner(element, spatialClass)), List.of());
  }

  static Content slab(String type) {
    return new Content.Plain(SLAB, Map.of("type", type));
  }

  // The fenced registry with stone whose six faces are sturdy, and a slab whose sturdy faces follow
  // its `type`, as a dump reports them.
  static Registry sturdy() {
    var blocks = new LinkedHashMap<>(fenced().blocks());
    List<Registry.Direction> all = List.of(Registry.Direction.values());

    blocks.put(
        "minecraft:stone",
        RegistryFixtures.family(
            new Registry.States(Map.of(), Map.of()),
            new Registry.Traits(
                false,
                List.of(),
                List.of(),
                List.of(new Registry.FaceRule(all, Map.of())),
                false,
                false)));
    blocks.put(
        SLAB,
        RegistryFixtures.family(
            new Registry.States(
                Map.of("type", List.of("top", "bottom", "double")), Map.of("type", "bottom")),
            new Registry.Traits(
                false,
                List.of(),
                List.of(),
                List.of(
                    new Registry.FaceRule(List.of(Registry.Direction.UP), Map.of("type", "top")),
                    new Registry.FaceRule(
                        List.of(Registry.Direction.DOWN), Map.of("type", "bottom")),
                    new Registry.FaceRule(all, Map.of("type", "double"))),
                false,
                false)));

    return new Registry("1.20.1", Map.of("minecraft", "1.20.1"), blocks);
  }

  private CellPlannerFixtures() {}
}
