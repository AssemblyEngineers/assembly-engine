package org.assemblyengine.engine.plan;

import static org.assemblyengine.sync.protocol.RegistryFixtures.blockEntity;
import static org.assemblyengine.sync.protocol.RegistryFixtures.family;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.SortedMap;
import java.util.TreeSet;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.compose.PlanCell;
import org.assemblyengine.engine.plan.compose.WriteCell;
import org.assemblyengine.engine.plan.core.Conditions;
import org.assemblyengine.engine.plan.core.Rules;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.ChunkStatus;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.world.Coordinates;
import org.assemblyengine.world.snapshot.StoredSnapshot;

/// Small registries, snapshots and sites for the tests of planning, built from the wire models so a
/// test states only what it is about.
public final class PlanData {
  public static final Content AIR = new Content.Plain("minecraft:air", Map.of());
  public static final Content STONE = new Content.Plain("minecraft:stone", Map.of());
  public static final Content DIRT = new Content.Plain("minecraft:dirt", Map.of());
  public static final Content GRASS =
      new Content.Plain("minecraft:grass_block", Map.of("snowy", "false"));

  /// Bounds that hold every cell the tests' elements set.
  public static final Box BOUNDS = new Box(new Position(-64, -64, -64), new Position(63, 319, 63));

  /// A registry of air, stone, dirt, a grass block whose default state sets `snowy` to false, and a
  /// chest, which has a block entity.
  public static Registry registry() {
    var none = new Registry.States(Map.of(), Map.of());

    var snowy =
        new Registry.States(Map.of("snowy", List.of("true", "false")), Map.of("snowy", "false"));

    return new Registry(
        "1.20.1",
        Map.of("minecraft", "1.20.1"),
        Map.of(
            "minecraft:air", family(none),
            "minecraft:stone", family(none),
            "minecraft:dirt", family(none),
            "minecraft:grass_block", family(snowy),
            "minecraft:chest", family(none, blockEntity())));
  }

  /// The blocks of [#registry] with a lever, a lantern, short grass and tall grass, whose `support`
  /// traits give the cell each of their states hangs on or stands on and whose `partner` traits
  /// give the cell of the other half of tall grass, as the game declares them.
  public static Registry supported() {
    var blocks = new LinkedHashMap<>(registry().blocks());

    var lever = new ArrayList<Registry.Rule>();
    List<String> faces = List.of("floor", "wall", "ceiling");
    List<String> facings = List.of("north", "south", "west", "east");
    List<Registry.Direction> walls =
        List.of(
            Registry.Direction.SOUTH,
            Registry.Direction.NORTH,
            Registry.Direction.EAST,
            Registry.Direction.WEST);

    for (String face : faces) {
      for (int i = 0; i < facings.size(); i++) {
        Registry.Direction direction =
            switch (face) {
              case "floor" -> Registry.Direction.DOWN;
              case "ceiling" -> Registry.Direction.UP;
              default -> walls.get(i);
            };

        lever.add(new Registry.Rule(direction, Map.of("face", face, "facing", facings.get(i))));
      }
    }

    blocks.put(
        "minecraft:lever",
        family(
            new Registry.States(
                Map.of(
                    "face", faces,
                    "facing", facings,
                    "powered", List.of("true", "false")),
                Map.of("face", "wall", "facing", "north", "powered", "false")),
            new Registry.Traits(false, lever, List.of(), List.of(), false, false)));

    blocks.put(
        "minecraft:lantern",
        family(
            new Registry.States(
                Map.of(
                    "hanging", List.of("true", "false"), "waterlogged", List.of("true", "false")),
                Map.of("hanging", "false", "waterlogged", "false")),
            new Registry.Traits(
                false,
                List.of(
                    new Registry.Rule(Registry.Direction.UP, Map.of("hanging", "true")),
                    new Registry.Rule(Registry.Direction.DOWN, Map.of("hanging", "false"))),
                List.of(),
                List.of(),
                false,
                false)));

    blocks.put(
        "minecraft:grass",
        family(
            new Registry.States(Map.of(), Map.of()),
            new Registry.Traits(
                false,
                List.of(new Registry.Rule(Registry.Direction.DOWN, Map.of())),
                List.of(),
                List.of(),
                false,
                false)));

    // The lower half stands on the block below it. The upper half stands only on the lower half,
    // its partner, so it has no support.
    var upper = Map.of("half", "upper");
    var lower = Map.of("half", "lower");
    blocks.put(
        "minecraft:tall_grass",
        family(
            new Registry.States(Map.of("half", List.of("upper", "lower")), lower),
            new Registry.Traits(
                false,
                List.of(new Registry.Rule(Registry.Direction.DOWN, lower)),
                List.of(
                    new Registry.Rule(Registry.Direction.DOWN, upper),
                    new Registry.Rule(Registry.Direction.UP, lower)),
                List.of(),
                false,
                false)));

    return new Registry("1.20.1", Map.of("minecraft", "1.20.1"), blocks);
  }

  /// One half of tall grass, whose other half is the cell below the upper half and above the lower.
  public static Content tallGrass(String half) {
    return new Content.Plain("minecraft:tall_grass", Map.of("half", half));
  }

  /// Short grass, which stands on the cell below it.
  public static Content grass() {
    return new Content.Plain("minecraft:grass", Map.of());
  }

  /// A lever in the state the properties name, held in place by the cell its `support` gives.
  public static Content lever(String face, String facing) {
    return new Content.Plain(
        "minecraft:lever", Map.of("face", face, "facing", facing, "powered", "false"));
  }

  /// A lantern, hanging from the cell above or standing on the cell below.
  public static Content lantern(boolean hanging) {
    return new Content.Plain(
        "minecraft:lantern", Map.of("hanging", String.valueOf(hanging), "waterlogged", "false"));
  }

  /// A chunk of the given height made only of air.
  public static SnapshotChunk air(int cx, int cz, long height) {
    return new SnapshotChunk.Ok(
        new ChunkPos(cx, cz), List.of(AIR), List.of(new SnapshotChunk.Run(0, 256 * height)));
  }

  /// A chunk that holds no cells.
  public static SnapshotChunk unsafe(int cx, int cz) {
    return new SnapshotChunk.Missing(new ChunkPos(cx, cz), ChunkStatus.UNSAFE);
  }

  /// A snapshot of 16 layers from y 0 over the chunks of the box, which are given in order.
  public static StoredSnapshot snapshot(
      int cx, int cz, int countX, int countZ, List<SnapshotChunk> chunks) {
    return new StoredSnapshot(
        "minecraft:overworld", 0, 0, 16, new Snapshot.Area(cx, cz, countX, countZ), chunks);
  }

  /// A snapshot of one chunk at the origin that is all air.
  public static StoredSnapshot airChunk() {
    return snapshot(0, 0, 1, 1, List.of(air(0, 0, 16)));
  }

  /// An element at line 1 of a file, whose box runs from one corner to the other and which adopts
  /// no cell.
  public static Site.Element element(String name, String block, Position min, Position max) {
    return element(name, block, min, max, false);
  }

  /// An element at line 1 of a file, whose box runs from one corner to the other and which adopts
  /// its cells in place when `adopts` is true.
  public static Site.Element element(
      String name, String block, Position min, Position max, boolean adopts) {
    Place.Position place = new Place.Position(name + ".ae", 1, 7);
    return new Site.Element(name, place, new Box(min, max), block, adopts);
  }

  /// A write cell that the element of the name owns under `core:base`, as a `cells` element owns
  /// each cell it sets.
  public static WriteCell write(Position at, Content from, Content to, String element) {
    return new WriteCell(
        at, from, to, Optional.of(new PlanCell.Owner(element, PlanCell.Role.BASE)), List.of());
  }

  /// The `rule_margin` the conditions give.
  public static OptionalInt margin(Conditions conditions) {
    return conditions.margin();
  }

  /// The `rule_margin` the rules and the conditions give.
  public static OptionalInt margin(Rules rules, Conditions conditions) {
    return rules.margin(conditions);
  }

  /// Whether the cell files hold the cell as a `clear` cell.
  public static boolean clears(WriteCell cell) {
    return cell.clears();
  }

  /// An element with no sweep, so no seam cell.
  public static Lowered.Composed composed(
      Site.Extension element, SortedMap<Position, Lowered.SetCell> cells, boolean outside) {
    return new Lowered.Composed(
        element,
        cells,
        outside,
        new TreeSet<>(Coordinates.BOTTOM_UP),
        false,
        Lowered.GuardedFill.NONE,
        false,
        false,
        Lowered.Carrying.NONE);
  }

  /// An element of a kind declared data-only, which sets no cell.
  public static Lowered.Composed dataOnly(Site.Extension element) {
    return new Lowered.Composed(
        element,
        Collections.emptySortedMap(),
        false,
        new TreeSet<>(Coordinates.BOTTOM_UP),
        false,
        Lowered.GuardedFill.NONE,
        true,
        false,
        Lowered.Carrying.NONE);
  }

  /// A site in the overworld with the elements, no extension element, no protection and no files.
  public static Site site(Site.Element... elements) {
    return new Site(
        "minecraft:overworld", BOUNDS, List.of(elements), List.of(), List.of(), List.of());
  }

  private PlanData() {}
}
