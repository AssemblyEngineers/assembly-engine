package org.assemblyengine.engine.apply;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Equality;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.TransactionRequest;

/// A world of stairs, as the sync mod writes it and the 1.20.1 game settles it. A run checks every
/// cell's `expect` under the request's masks before it writes, and each unit's again when it writes
/// it. A cell that already equals its `write` is left alone, and any other is written with the
/// masked properties it had. A write leaves the written stair's shape as it is and reworks the
/// shape of every stair beside it, as `StairBlock` does, and each one that changes does the same. A
/// failed run is restored.
final class StairGame {
  private static final Content AIR = new Content.Plain("minecraft:air", Map.of());
  // In the order that turns each side a quarter counterclockwise, seen from above, into the next.
  private static final List<String> SIDES = List.of("north", "west", "south", "east");

  private Map<Position, Content> world = new LinkedHashMap<>();

  StairGame(Map<Position, Content> held) {
    world.putAll(held);
  }

  static Content.Plain stair(String kind, String facing, String half, String shape) {
    return new Content.Plain(
        "minecraft:" + kind + "_stairs",
        Map.of("facing", facing, "half", half, "shape", shape, "waterlogged", "false"));
  }

  /// The cells that are not air, in the order they were first filled.
  Map<Position, Content> world() {
    return Collections.unmodifiableMap(new LinkedHashMap<>(world));
  }

  void place(Position at, Content content) {
    put(at, content);
  }

  /// Reworks every stair until none changes, as the stairs of a world that has stood are.
  StairGame settle() {
    boolean changed = true;
    while (changed) {
      changed = false;
      for (Position at : List.copyOf(world.keySet())) {
        Content held = at(at);
        if (isStair(held) && !held.equals(reworked(at, held))) {
          put(at, reworked(at, held));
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
        if (!equality.equal(at(cell.at()), cell.expect())) {
          return Optional.of(cell.at());
        }
      }
    }

    var before = new LinkedHashMap<>(world);
    for (List<Cell> unit : request.units()) {
      for (Cell cell : unit) {
        if (!equality.equal(at(cell.at()), cell.expect())) {
          world = before;
          return Optional.of(cell.at());
        }
      }
      for (Cell cell : unit) {
        Content now = at(cell.at());
        if (!equality.equal(now, cell.write())) {
          write(cell.at(), equality.carriedForward(now, cell.write()));
        }
      }
    }

    return Optional.empty();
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
      if (isStair(neighbor) && !neighbor.equals(reworked(beside, neighbor))) {
        write(beside, reworked(beside, neighbor));
      }
    }
  }

  private Content reworked(Position position, Content stair) {
    var properties = new TreeMap<>(stair.properties());
    properties.put("shape", shape(position, stair));

    return new Content.Plain(stair.block(), properties);
  }

  private static boolean isStair(Content content) {
    return content.block().endsWith("_stairs");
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
