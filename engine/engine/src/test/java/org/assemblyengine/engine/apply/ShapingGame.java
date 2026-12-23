package org.assemblyengine.engine.apply;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Equality;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.TransactionRequest;

/// A world of stairs, walls and stone, as the sync mod writes it and the 1.20.1 game settles it. A
/// run checks every cell's `expect` under the request's masks before it writes, and each unit's
/// again when it writes it. A cell that needs no write is left alone, and any other is written with
/// the game-owned properties it had. A write leaves the written block as it is and reworks the
/// stairs and walls beside it and the wall below it, as `StairBlock` and `WallBlock` do, and each
/// one that changes does the same. A run that fails is restored as the mod restores it, last write
/// first: a cell that matches what was written is put back, and one that matches neither that nor
/// what it held is skipped.
final class ShapingGame {
  private static final Content AIR = new Content.Plain("minecraft:air", Map.of());
  private static final String STONE = "minecraft:stone";
  // In the order that turns each side a quarter counterclockwise, seen from above, into the next.
  private static final List<String> SIDES = List.of("north", "west", "south", "east");

  private final Map<Position, Content> world = new LinkedHashMap<>();
  private final List<Position> skipped = new ArrayList<>();

  /// One cell a run changed: what it held before the run and what it was left holding.
  private record Written(Position at, Content before, Content after) {}

  /// The cells of one run: the world it began with and the cells its units wrote.
  private record Batch(Map<Position, Content> start, List<Written> written, Equality equality) {}

  ShapingGame(Map<Position, Content> held) {
    world.putAll(held);
  }

  static Content.Plain stair(String kind, String facing, String half, String shape) {
    return new Content.Plain(
        "minecraft:" + kind + "_stairs",
        Map.of("facing", facing, "half", half, "shape", shape, "waterlogged", "false"));
  }

  /// A wall of the kind that reaches toward the sides named, none of them under a block.
  static Content.Plain wall(String kind, boolean up, String... sides) {
    var properties = new TreeMap<String, String>();
    SIDES.forEach(side -> properties.put(side, "none"));
    for (String side : sides) {
      properties.put(side, "low");
    }
    properties.put("up", String.valueOf(up));
    properties.put("waterlogged", "false");

    return new Content.Plain("minecraft:" + kind + "_wall", properties);
  }

  /// Runs the request over the world `held` once for each of its units, with a fault after that
  /// many, and asserts that the restore skips nothing and brings the world back.
  static void restoresAFaultAfterAnyUnit(Map<Position, Content> held, TransactionRequest request) {
    for (int units = 0; units <= request.units().size(); units++) {
      var game = new ShapingGame(held);
      game.failAfter(request, units);

      assertEquals(List.of(), game.skipped(), "skipped after " + units);
      assertEquals(held, game.world(), "restored after " + units);
    }
  }

  /// The cells that are not air, in the order they were first filled.
  Map<Position, Content> world() {
    return Collections.unmodifiableMap(new LinkedHashMap<>(world));
  }

  void place(Position at, Content content) {
    put(at, content);
  }

  /// Reworks every block until none changes, as the blocks of a world that has stood are.
  ShapingGame settle() {
    boolean changed = true;
    while (changed) {
      changed = false;
      for (Position at : List.copyOf(world.keySet())) {
        Content held = at(at);
        Content settled = held;
        if (isStair(held)) {
          settled = reshaped(at, held);
        } else if (isWall(held)) {
          settled = reworkedWall(at, held, SIDES);
        }
        if (!held.equals(settled)) {
          put(at, settled);
          changed = true;
        }
      }
    }

    return this;
  }

  /// The position of the cell whose expectation failed, or none when every cell was written.
  Optional<Position> run(TransactionRequest request) {
    var equality = new Equality(request.masks());
    for (List<Cell> unit : request.units()) {
      for (Cell cell : unit) {
        if (!equality.matches(at(cell.at()), cell.expect())) {
          return Optional.of(cell.at());
        }
      }
    }

    var batch = new Batch(new LinkedHashMap<>(world), new ArrayList<>(), equality);
    for (List<Cell> unit : request.units()) {
      Optional<Position> failed = writeUnit(unit, batch);
      if (failed.isPresent()) {
        restore(batch);
        return failed;
      }
    }

    return Optional.empty();
  }

  /// Writes the first `units` units of the request and then restores them, as a fault after them
  /// does.
  void failAfter(TransactionRequest request, int units) {
    var batch =
        new Batch(new LinkedHashMap<>(world), new ArrayList<>(), new Equality(request.masks()));
    for (List<Cell> unit : request.units().subList(0, units)) {
      writeUnit(unit, batch);
    }
    restore(batch);
  }

  /// The cells a restore left as they were, over every run so far.
  List<Position> skipped() {
    return List.copyOf(skipped);
  }

  /// Writes one unit, or gives the first of its cells that no longer holds its `expect`.
  private Optional<Position> writeUnit(List<Cell> unit, Batch batch) {
    for (Cell cell : unit) {
      if (!batch.equality().matches(at(cell.at()), cell.expect())) {
        return Optional.of(cell.at());
      }
    }
    for (Cell cell : unit) {
      Content now = at(cell.at());
      if (batch.equality().needsWrite(now, cell.write())) {
        Content after = batch.equality().carriedForward(now, cell.write());
        Content before = batch.start().getOrDefault(cell.at(), AIR);
        batch.written().add(new Written(cell.at(), before, after));
        write(cell.at(), after);
      }
    }

    return Optional.empty();
  }

  /// Puts back the cells the units wrote, and then those the game changed beside them that no
  /// longer match what they held, each with what it held before the first write.
  private void restore(Batch batch) {
    var collateral = new ArrayList<Written>();
    var cells = new LinkedHashSet<>(batch.start().keySet());
    cells.addAll(world.keySet());
    batch.written().forEach(change -> cells.remove(change.at()));
    for (Position at : cells) {
      Content before = batch.start().getOrDefault(at, AIR);
      if (!batch.equality().matches(before, at(at))) {
        collateral.add(new Written(at, before, at(at)));
      }
    }

    batch.written().reversed().forEach(change -> putBack(change, batch.equality()));
    collateral.forEach(change -> putBack(change, batch.equality()));
  }

  private void putBack(Written change, Equality equality) {
    Content now = at(change.at());
    if (equality.matches(now, change.after())) {
      write(change.at(), change.before());
    } else if (!equality.matches(now, change.before())) {
      skipped.add(change.at());
    }
  }

  private Content at(Position position) {
    return world.getOrDefault(position, AIR);
  }

  private void put(Position position, Content content) {
    if (content.equals(AIR)) {
      world.remove(position);
    } else {
      world.put(position, content);
    }
  }

  private void write(Position position, Content content) {
    put(position, content);

    for (String side : SIDES) {
      Position beside = beside(position, side);
      Content neighbor = at(beside);
      if (isStair(neighbor)) {
        rewrite(beside, neighbor, reshaped(beside, neighbor));
      } else if (isWall(neighbor)) {
        rewrite(beside, neighbor, reworkedWall(beside, neighbor, List.of(opposite(side))));
      }
    }

    var below = new Position(position.x(), position.y() - 1, position.z());
    if (isWall(at(below))) {
      rewrite(below, at(below), reworkedWall(below, at(below), List.of()));
    }
  }

  private void rewrite(Position position, Content held, Content reworked) {
    if (!held.equals(reworked)) {
      write(position, reworked);
    }
  }

  private Content reshaped(Position position, Content stair) {
    var properties = new TreeMap<>(stair.properties());
    properties.put("shape", shape(position, stair));

    return new Content.Plain(stair.block(), properties);
  }

  // `WallBlock.updateShape`: the sides named are read from the cells there, the others stay as
  // connected as they were, and a full block above makes each connected side tall.
  private Content reworkedWall(Position position, Content wall, List<String> read) {
    Content above = at(new Position(position.x(), position.y() + 1, position.z()));
    boolean covered = above.block().equals(STONE);
    var properties = new TreeMap<>(wall.properties());
    for (String side : SIDES) {
      boolean connected =
          read.contains(side)
              ? connectsTo(at(beside(position, side)))
              : !properties.get(side).equals("none");
      String height = covered ? "tall" : "low";
      properties.put(side, connected ? height : "none");
    }
    properties.put("up", String.valueOf(raisesPost(properties, above, covered)));

    return new Content.Plain(wall.block(), properties);
  }

  // `WallBlock.shouldRaisePost`, with no block above but air, stone, a torch or a wall.
  private static boolean raisesPost(Map<String, String> sides, Content above, boolean covered) {
    if (isWall(above) && above.properties().get("up").equals("true")) {
      return true;
    }
    boolean north = sides.get("north").equals("none");
    boolean south = sides.get("south").equals("none");
    boolean east = sides.get("east").equals("none");
    boolean west = sides.get("west").equals("none");
    boolean alone = north && south && east && west;
    if (alone || north != south || east != west) {
      return true;
    }
    boolean tallNorthSouth = sides.get("north").equals("tall") && sides.get("south").equals("tall");
    boolean tallEastWest = sides.get("east").equals("tall") && sides.get("west").equals("tall");
    boolean tallPair = tallNorthSouth || tallEastWest;

    // A torch is a block that raises the post under it by its tag alone.
    return !tallPair && (covered || above.block().equals("minecraft:torch"));
  }

  private static boolean connectsTo(Content other) {
    return isWall(other) || other.block().equals(STONE);
  }

  private static boolean isStair(Content content) {
    return content.block().endsWith("_stairs");
  }

  private static boolean isWall(Content content) {
    return content.block().endsWith("_wall");
  }

  private static Position beside(Position position, String side) {
    return switch (side) {
      case "north" -> new Position(position.x(), position.y(), position.z() - 1);
      case "south" -> new Position(position.x(), position.y(), position.z() + 1);
      case "east" -> new Position(position.x() + 1, position.y(), position.z());
      default -> new Position(position.x() - 1, position.y(), position.z());
    };
  }

  private static String opposite(String side) {
    return SIDES.get((SIDES.indexOf(side) + 2) % 4);
  }

  // `StairBlock.getStairsShape`.
  private String shape(Position position, Content stair) {
    String facing = stair.properties().get("facing");
    String leftward = SIDES.get((SIDES.indexOf(facing) + 1) % 4);

    Content front = at(beside(position, facing));
    if (isPartner(stair, front)) {
      String turned = front.properties().get("facing");
      if (isAcross(turned, facing) && canTake(position, stair, opposite(turned))) {
        return turned.equals(leftward) ? "outer_left" : "outer_right";
      }
    }
    Content back = at(beside(position, opposite(facing)));
    if (isPartner(stair, back)) {
      String turned = back.properties().get("facing");
      if (isAcross(turned, facing) && canTake(position, stair, turned)) {
        return turned.equals(leftward) ? "inner_left" : "inner_right";
      }
    }

    return "straight";
  }

  private static boolean isPartner(Content stair, Content other) {
    return isStair(other) && other.properties().get("half").equals(stair.properties().get("half"));
  }

  private static boolean isAcross(String turned, String facing) {
    return !turned.equals(facing) && !turned.equals(opposite(facing));
  }

  private boolean canTake(Position position, Content stair, String side) {
    Content other = at(beside(position, side));
    return !isPartner(stair, other)
        || !other.properties().get("facing").equals(stair.properties().get("facing"));
  }
}
