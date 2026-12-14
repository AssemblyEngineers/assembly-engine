package org.assemblyengine.world.physics;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.extension.api.space.Side;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.world.Coordinates;
import org.assemblyengine.world.WorldFault;

/// The gravity rule and the leaf rule. Each gives the elements its counted cells are attributed to,
/// and the planner gives each such element one finding and keeps its cells.
///
/// A cell's role is the `physics` of the block pack family of the block it holds, and a cell the
/// snapshot does not give is unknown: it has no role, and a falling cell above it is unsupported.
/// Air is the kinds of air [FloatingComponents] counts.
public final class PhysicsRules {
  /// The blocks of fire and of the liquids, which the kernel counts free by their block, as it does
  /// air, so a dump that predates the replaceable trait finds a falling block over them too.
  private static final Set<String> FIRE_AND_LIQUIDS =
      Set.of(
          "minecraft:fire",
          "minecraft:soul_fire",
          "minecraft:water",
          "minecraft:lava",
          "minecraft:bubble_column");

  /// The most steps a path from a leaf to a log can have and keep the leaf: the game decays a leaf
  /// at a distance of 7.
  private static final int REACH = 6;

  /// The distance of a leaf with no path to a log of at most 6 steps, 7, at which it decays. It is
  /// what [#distance] gives such a leaf.
  public static final int LOST = REACH + 1;

  private static final List<Side> NEIGHBORS =
      List.of(Side.DOWN, Side.UP, Side.NORTH, Side.SOUTH, Side.WEST, Side.EAST);

  /// Each offset of at most `REACH` steps, as `{dx, dy, dz, steps}`, by its steps and then by y, z
  /// and x, the order in which the write cells around a cell are taken.
  private static final List<long[]> NEAREST = nearest();

  private PhysicsRules() {}

  /// Physics and attribution data shared by the gravity and leaf rules.
  ///
  /// @param physics the physics of each block that has one
  /// @param owners the element that owns each cell the plan writes or confirms that has an owner
  /// @param setters the element that sets each cell the plan writes, whether or not it has an owner
  public record Evaluation(
      Map<String, Physics> physics, Map<Position, String> owners, Map<Position, String> setters) {
    /// Copies the maps, keeping the order of the cells the caller gave.
    public Evaluation {
      physics = Map.copyOf(physics);
      owners = Collections.unmodifiableMap(new LinkedHashMap<>(owners));
      setters = Collections.unmodifiableMap(new LinkedHashMap<>(setters));
    }
  }

  /// The elements that an unsupported falling cell of the world after the plan is attributed to,
  /// each with the unsupported falling cells attributed to it, counting only the write cells and
  /// the cells that share a face with one.
  ///
  /// @param after the world once the plan is written
  /// @param registry the registry dump, which says which blocks are replaceable
  /// @param evaluation the physics and attribution data for the plan
  public static SortedMap<String, SortedSet<Position>> falling(
      FloatingComponents.World after, Registry registry, Evaluation evaluation) {
    var physics = evaluation.physics();
    var owners = evaluation.owners();
    var setters = evaluation.setters();

    var counted = new TreeSet<Position>(Coordinates.BOTTOM_UP);
    for (Position at : setters.keySet()) {
      counted.add(at);
      for (Side side : NEIGHBORS) {
        PhysicsCoordinates.step(at, side).ifPresent(counted::add);
      }
    }

    var found = new TreeMap<String, SortedSet<Position>>(CodePointOrder.INSTANCE);
    for (Position at : counted) {
      if (is(Physics.Role.FALLS, after, physics, at) && unsupported(after, registry, at)) {
        found.computeIfAbsent(attributed(at, 1, owners, setters), _ -> new TreeSet<>()).add(at);
      }
    }

    return found;
  }

  /// The elements that a leaf is attributed to that decays in the world after the plan and is a
  /// write cell or does not decay in the world before, each with the leaves attributed to it.
  ///
  /// A leaf the plan does not write and whose decay it changes had a path to a log before, and the
  /// path's first write cell is joined to the leaf by leaves the plan does not write, at most
  /// `REACH` steps along. So the leaves looked at are the write cells and those reached from one
  /// through such leaves, and no other leaf can be counted.
  ///
  /// @param before the world before the plan
  /// @param after the world once the plan is written
  /// @param evaluation the physics and attribution data for the plan
  public static SortedMap<String, SortedSet<Position>> decaying(
      FloatingComponents.World before, FloatingComponents.World after, Evaluation evaluation) {
    var physics = evaluation.physics();
    var owners = evaluation.owners();
    var setters = evaluation.setters();

    var looked = new TreeSet<Position>(Coordinates.BOTTOM_UP);
    var depth = new LinkedHashMap<Position, Integer>();
    Deque<Position> queue = new ArrayDeque<>();
    for (Position at : setters.keySet()) {
      looked.add(at);
      depth.put(at, 0);
      queue.add(at);
    }

    while (!queue.isEmpty()) {
      Position at = queue.poll();
      int steps = Objects.requireNonNull(depth.get(at), "the steps of a cell queued");

      if (steps == REACH) {
        continue;
      }

      for (Side side : NEIGHBORS) {
        Optional<Position> neighbor = PhysicsCoordinates.step(at, side);
        if (neighbor.isEmpty()) continue;
        Position next = neighbor.orElseThrow();
        if (!depth.containsKey(next) && is(Physics.Role.LEAF, after, physics, next)) {
          depth.put(next, steps + 1);
          looked.add(next);
          queue.add(next);
        }
      }
    }

    var found = new TreeMap<String, SortedSet<Position>>(CodePointOrder.INSTANCE);
    for (Position at : looked) {
      if (is(Physics.Role.LEAF, after, physics, at)
          && decays(after, physics, at)
          && (setters.containsKey(at) || !decays(before, physics, at))) {
        found.computeIfAbsent(attributed(at, REACH, owners, setters), _ -> new TreeSet<>()).add(at);
      }
    }

    return found;
  }

  /// Whether the leaf in the cell decays in the world: it is not kept, and no path of at most
  /// `REACH` steps through leaves leads from it to a log.
  private static boolean decays(
      FloatingComponents.World world, Map<String, Physics> physics, Position leaf) {
    Content content = world.at(leaf).orElseThrow();
    if (Objects.requireNonNull(physics.get(content.block()), "a leaf's physics").keeps(content)) {
      return false;
    }

    return distance(world, physics, leaf) == LOST;
  }

  /// The distance of the leaf in the cell in the world: the steps of the shortest path from it
  /// through leaves to a log, or `LOST` when no path has fewer than `LOST` steps. It counts the
  /// roles around the leaf and never reads a `distance` property.
  public static int distance(
      FloatingComponents.World world, Map<String, Physics> physics, Position leaf) {
    var depth = new LinkedHashMap<Position, Integer>();
    Deque<Position> queue = new ArrayDeque<>();
    depth.put(leaf, 0);
    queue.add(leaf);

    while (!queue.isEmpty()) {
      Position at = queue.poll();
      int steps = Objects.requireNonNull(depth.get(at), "the steps of a cell queued");

      for (Side side : NEIGHBORS) {
        Optional<Position> neighbor = PhysicsCoordinates.step(at, side);
        if (neighbor.isEmpty()) continue;
        Position next = neighbor.orElseThrow();
        if (depth.containsKey(next)) {
          continue;
        }

        // The queue holds the cells by their steps, so the first log met is the nearest.
        if (is(Physics.Role.LOG, world, physics, next)) {
          return steps + 1;
        }

        // A leaf reached in `REACH` steps has no log left within reach.
        if (steps + 1 < REACH && is(Physics.Role.LEAF, world, physics, next)) {
          depth.put(next, steps + 1);
          queue.add(next);
        }
      }
    }

    return LOST;
  }

  /// Whether the cell below the falling cell is free or unknown.
  private static boolean unsupported(
      FloatingComponents.World world, Registry registry, Position at) {
    Optional<Content> below = PhysicsCoordinates.step(at, Side.DOWN).flatMap(world::at);

    return below.filter(content -> !free(registry, content)).isEmpty();
  }

  /// Whether a falling block can fall into a cell that holds the content: air, fire or a liquid, or
  /// a block the registry dump gives as replaceable. The post rule reads it too, as a block with no
  /// shape.
  public static boolean free(Registry registry, Content content) {
    Registry.Family family = registry.blocks().get(content.block());

    return FloatingComponents.air(content)
        || FIRE_AND_LIQUIDS.contains(content.block())
        || (family != null && family.traits().replaceable());
  }

  /// Whether the cell is known in the world and its block has the role.
  private static boolean is(
      Physics.Role role,
      FloatingComponents.World world,
      Map<String, Physics> physics,
      Position at) {
    return world
        .at(at)
        .map(content -> physics.get(content.block()))
        .filter(held -> held.role() == role)
        .isPresent();
  }

  /// The element a counted cell is attributed to: the owner the plan gives it, or the owner, or
  /// else the setter, of the write cell fewest steps from it, taken by y, z and x among several.
  ///
  /// @param reach the most steps a counted cell of the rule can be from a write cell
  private static String attributed(
      Position at, int reach, Map<Position, String> owners, Map<Position, String> setters) {
    String owner = owners.get(at);
    if (owner != null) {
      return owner;
    }

    for (long[] offset : NEAREST) {
      if (offset[3] > reach) {
        break;
      }

      Optional<Position> neighbor = PhysicsCoordinates.offset(at, offset[0], offset[1], offset[2]);
      if (neighbor.isEmpty()) continue;
      Position near = neighbor.orElseThrow();
      String setter = setters.get(near);
      if (setter != null) {
        String nearOwner = owners.get(near);

        return nearOwner != null ? nearOwner : setter;
      }
    }

    throw new WorldFault("physical-rule-cell-near-a-write-cell", "the cell at " + at);
  }

  /// The offsets of [#NEAREST], each with its steps.
  private static List<long[]> nearest() {
    var offsets = new ArrayList<long[]>();
    for (long dx = -REACH; dx <= REACH; dx++) {
      for (long dy = -REACH; dy <= REACH; dy++) {
        for (long dz = -REACH; dz <= REACH; dz++) {
          long steps = Math.abs(dx) + Math.abs(dy) + Math.abs(dz);
          if (steps <= REACH) {
            offsets.add(new long[] {dx, dy, dz, steps});
          }
        }
      }
    }

    offsets.sort(
        Comparator.<long[]>comparingLong(o -> o[3])
            .thenComparingLong(o -> o[1])
            .thenComparingLong(o -> o[2])
            .thenComparingLong(o -> o[0]));

    return List.copyOf(offsets);
  }
}
