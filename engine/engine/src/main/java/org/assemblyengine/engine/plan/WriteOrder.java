package org.assemblyengine.engine.plan;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Function;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.plan.compose.WriteCell;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.world.Coordinates;
import org.assemblyengine.world.physics.PhysicsRules;

/// The order a plan writes its cells in, as units of cells that change together in one tick.
///
/// Two cells share a unit when the `from` or the `to` of one has the other as its partner, the cell
/// of the other half of its block. A unit goes from the bottom up when the state its lowest cell
/// replaces has a partner in the unit, so a door is removed lower half first and the game turns the
/// upper half to air, which drops nothing. It goes from the top down otherwise, so that rollback,
/// which sends each unit's cells in reverse, removes it that way too.
///
/// A unit holds back another when it holds the support of the `to` of one of the other's cells, or
/// when one of its own cells has the support of its `from` in the other: a block is placed after
/// the block it is placed against and removed before it, so a door is removed before the floor its
/// lower half stands on. Holds around a cycle are not counted, since no order puts each unit of the
/// cycle after the others.
///
/// A unit is late when it writes a liquid and holds back no other unit. A liquid written beside a
/// cell that a later unit writes can flow into it before that unit lands, so a late unit goes
/// behind every unit that is not late. A liquid that holds another unit back goes with the solid
/// units instead, since a block that pops leaves no cell to restore it from. Each unit is then the
/// one that is not late before a late one and, within either group, whose lowest cell comes first
/// from the bottom up, among those not yet written that nothing unwritten holds back.
///
/// A liquid unit also holds back the unit of a falling block planned directly above one of its
/// cells. A falling block written before the cell under it lands falls through the cell as it was,
/// and a waterlogged block under sand is no cell the sand falls into once it is written, so the
/// block is written first and the sand after it.
///
/// An original falling block must be replaced before a different unit opens the cell below it. That
/// precedence does not promote a late liquid and cannot be ignored on a hold cycle.
final class WriteOrder {
  // The blocks that are a liquid themselves. Kelp and seagrass stand in water but hold none.
  private static final Set<String> LIQUIDS =
      Set.of("minecraft:water", "minecraft:lava", "minecraft:bubble_column");
  private static final int NO_REPLACEMENT = -1;

  /// The captured dimension's highest cell and a lookup of its original contents.
  record Capture(long topY, Function<Position, Optional<Content>> read) {}

  /// A complete order or the first original falling block that prevents one.
  sealed interface Result {
    /// Units in the order they are written, with the writes in order inside each unit.
    record Ordered(List<List<WriteCell>> units) implements Result {}

    /// A refusal identifying the write that would remove an original falling block's support.
    record Refused(Cause cause, WriteCell support) implements Result {}
  }

  /// The write removing support and the units that replace the falling block and its support.
  private record Gravity(WriteCell write, int replacement, int support) {}

  private WriteOrder() {}

  /// The units in the order they are written, each with its cells in the order they are written.
  /// `cells` are from the bottom up.
  ///
  /// @param falling the blocks that fall when the cell below is free: those whose block pack family
  ///   declares the physics role `falls`, which the gravity rule reads
  static Result of(List<WriteCell> cells, Registry registry, Set<String> falling, Capture capture) {
    int count = cells.size();
    var index = new LinkedHashMap<Position, Integer>();
    for (int i = 0; i < count; i++) {
      index.put(cells.get(i).at(), i);
    }

    int[] unitOf = units(cells, registry, index);
    int units = count == 0 ? 0 : Arrays.stream(unitOf).max().getAsInt() + 1;
    var members = new ArrayList<List<WriteCell>>(units);
    for (int u = 0; u < units; u++) {
      members.add(new ArrayList<>());
    }

    for (int i = 0; i < count; i++) {
      members.get(unitOf[i]).add(cells.get(i));
    }

    for (List<WriteCell> unit : members) {
      WriteCell lowest = unit.getFirst();
      if (neighbor(lowest.at(), lowest.from(), registry, Registry.Traits::partnerOf, index)
          .isEmpty()) {
        unit.sort((a, b) -> Long.compare(b.at().y(), a.at().y()));
      }
    }

    return holdOrder(cells, registry, falling, capture, index, unitOf, members);
  }

  /// Each cell's unit. Units are numbered in the order of their lowest cells from the bottom up: a
  /// partner is above or below, so the cells of one unit share a column, and the first of them from
  /// the bottom up is the lowest.
  private static int[] units(
      List<WriteCell> cells, Registry registry, Map<Position, Integer> index) {
    int count = cells.size();
    int[] parent = new int[count];
    for (int i = 0; i < count; i++) {
      parent[i] = i;
    }

    for (int i = 0; i < count; i++) {
      WriteCell cell = cells.get(i);
      for (Content content : List.of(cell.from(), cell.to())) {
        Optional<Integer> other =
            neighbor(cell.at(), content, registry, Registry.Traits::partnerOf, index);
        if (other.isPresent()) {
          int a = root(parent, i);
          int b = root(parent, other.get());
          parent[Math.max(a, b)] = Math.min(a, b);
        }
      }
    }

    int[] unitOf = new int[count];
    int[] unitOfRoot = new int[count];
    Arrays.fill(unitOfRoot, -1);
    int units = 0;
    for (int i = 0; i < count; i++) {
      int r = root(parent, i);
      if (unitOfRoot[r] < 0) {
        unitOfRoot[r] = units++;
      }
      unitOf[i] = unitOfRoot[r];
    }

    return unitOf;
  }

  /// The cell a set of joined cells is known by, shortening the path to it on the way.
  private static int root(int[] parent, int cell) {
    int r = cell;
    while (parent[r] != r) {
      r = parent[r];
    }

    int at = cell;
    while (parent[at] != r) {
      int next = parent[at];
      parent[at] = r;
      at = next;
    }

    return r;
  }

  /// The units in the order that ordinary holds and original gravity allow, or a located refusal.
  private static Result holdOrder(
      List<WriteCell> cells,
      Registry registry,
      Set<String> falling,
      Capture capture,
      Map<Position, Integer> index,
      int[] unitOf,
      List<List<WriteCell>> members) {
    int units = members.size();
    boolean[] liquid = liquid(cells, unitOf, units);

    // The units each unit holds back, and the units that hold it back.
    var after = new ArrayList<List<Integer>>(units);
    var before = new ArrayList<List<Integer>>(units);
    for (int u = 0; u < units; u++) {
      after.add(new ArrayList<>());
      before.add(new ArrayList<>());
    }

    for (int i = 0; i < cells.size(); i++) {
      WriteCell cell = cells.get(i);
      Optional<Integer> placedOn =
          neighbor(cell.at(), cell.to(), registry, Registry.Traits::supportOf, index);
      if (placedOn.isPresent()) {
        hold(after, before, unitOf[placedOn.get()], unitOf[i]);
      }

      Optional<Integer> removedFrom =
          neighbor(cell.at(), cell.from(), registry, Registry.Traits::supportOf, index);
      if (removedFrom.isPresent()) {
        hold(after, before, unitOf[i], unitOf[removedFrom.get()]);
      }

      // Sand has no support trait, so the cell under a falling block is found by position.
      Integer under = index.get(Coordinates.offset(cell.at(), 0, -1, 0));
      if (falling.contains(cell.to().block())
          && under != null
          && unitOf[under] != unitOf[i]
          && liquid[unitOf[under]]) {
        hold(after, before, unitOf[under], unitOf[i]);
      }
    }

    boolean[] late = late(liquid, after);

    List<Gravity> gravity = gravity(cells, registry, falling, capture, index, unitOf);
    for (Gravity edge : gravity) {
      if (edge.replacement() != NO_REPLACEMENT) {
        hold(after, before, edge.replacement(), edge.support());
      }
    }

    int[] component = components(after, before);
    for (Gravity edge : gravity) {
      if (edge.replacement() == NO_REPLACEMENT) {
        return new Result.Refused(Cause.FALLING_REMAINS, edge.write());
      }
      if (component[edge.replacement()] == component[edge.support()]) {
        return new Result.Refused(Cause.ORDER_CYCLE, edge.write());
      }
    }

    Comparator<Integer> priority =
        Comparator.comparing((Integer unit) -> late[unit]).thenComparingInt(unit -> unit);
    var order = new ArrayList<List<WriteCell>>(units);
    for (int unit : sequence(after, component, priority)) {
      order.add(members.get(unit));
    }
    return new Result.Ordered(order);
  }

  /// Finds newly exposed original falling blocks, in order of the supports the plan removes.
  private static List<Gravity> gravity(
      List<WriteCell> cells,
      Registry registry,
      Set<String> falling,
      Capture capture,
      Map<Position, Integer> index,
      int[] unitOf) {
    if (falling.isEmpty()) return List.of();

    var gravity = new ArrayList<Gravity>();
    for (int i = 0; i < cells.size(); i++) {
      WriteCell support = cells.get(i);
      if (support.at().y() == capture.topY()
          || !PhysicsRules.free(registry, support.to())
          || PhysicsRules.free(registry, support.from())) {
        continue;
      }

      Position at = Coordinates.offset(support.at(), 0, 1, 0);
      Integer upper = index.get(at);
      Content original =
          upper == null
              ? capture
                  .read()
                  .apply(at)
                  .orElseThrow(
                      () -> new EngineFault("snapshot-has-column", "No captured cell at " + at))
              : cells.get(upper).from();
      if (!falling.contains(original.block())) continue;

      if (upper == null || falling.contains(cells.get(upper).to().block())) {
        gravity.add(new Gravity(support, NO_REPLACEMENT, unitOf[i]));
      } else if (unitOf[upper] != unitOf[i]) {
        gravity.add(new Gravity(support, unitOf[upper], unitOf[i]));
      }
    }
    return gravity;
  }

  /// The nodes of a graph of holds in the order the holds allow: each is the first by `priority` of
  /// those that no node not yet listed holds back, except a node on a hold cycle with it. A node
  /// that holds only itself back waits for no one. `after` lists the nodes each node holds back,
  /// and `before` the nodes that hold each node back.
  static List<Integer> sequence(
      List<List<Integer>> after, List<List<Integer>> before, Comparator<Integer> priority) {
    return sequence(after, components(after, before), priority);
  }

  /// Chooses the sequence after the hold cycles have been identified.
  private static List<Integer> sequence(
      List<List<Integer>> after, int[] component, Comparator<Integer> priority) {
    int nodes = after.size();
    int[] waitingFor = new int[nodes];
    for (int u = 0; u < nodes; u++) {
      for (int held : after.get(u)) {
        if (component[held] != component[u]) {
          waitingFor[held]++;
        }
      }
    }

    var ready = new PriorityQueue<Integer>(priority);
    for (int u = 0; u < nodes; u++) {
      if (waitingFor[u] == 0) {
        ready.add(u);
      }
    }

    var order = new ArrayList<Integer>(nodes);
    while (!ready.isEmpty()) {
      int next = ready.poll();
      order.add(next);
      for (int held : after.get(next)) {
        if (component[held] != component[next] && --waitingFor[held] == 0) {
          ready.add(held);
        }
      }
    }

    return order;
  }

  /// Which units are liquid units: those with a cell whose planned content holds a liquid.
  private static boolean[] liquid(List<WriteCell> cells, int[] unitOf, int units) {
    boolean[] liquid = new boolean[units];
    for (int i = 0; i < cells.size(); i++) {
      liquid[unitOf[i]] |= holdsLiquid(cells.get(i).to());
    }

    return liquid;
  }

  /// Which units are late: the liquid units that hold back no unit but themselves.
  private static boolean[] late(boolean[] liquid, List<List<Integer>> after) {
    boolean[] late = liquid.clone();
    for (int u = 0; u < late.length; u++) {
      final int unit = u;
      late[u] &= after.get(u).stream().allMatch(held -> held == unit);
    }

    return late;
  }

  /// Whether a content is a liquid or a block waterlogged with one.
  static boolean holdsLiquid(Content content) {
    return LIQUIDS.contains(content.block())
        || "true".equals(content.properties().get("waterlogged"));
  }

  /// Records that one unit holds back another.
  static void hold(List<List<Integer>> after, List<List<Integer>> before, int first, int then) {
    after.get(first).add(then);
    before.get(then).add(first);
  }

  /// Each unit's strongly connected component of the holds, so that two units share one exactly
  /// when holds lead from each to the other, and a unit that holds itself back shares one with
  /// itself. Kosaraju's two walks, with explicit stacks so that a long chain of holds cannot
  /// overflow the call stack.
  private static int[] components(List<List<Integer>> after, List<List<Integer>> before) {
    int units = after.size();
    // The units in the order a walk along the holds finishes them.
    int[] finished = new int[units];
    int done = 0;
    boolean[] seen = new boolean[units];
    int[] path = new int[units];
    int[] nextHold = new int[units];
    for (int start = 0; start < units; start++) {
      if (seen[start]) {
        continue;
      }

      seen[start] = true;
      int depth = 0;
      path[0] = start;
      nextHold[0] = 0;
      while (depth >= 0) {
        int unit = path[depth];
        List<Integer> held = after.get(unit);
        if (nextHold[depth] < held.size()) {
          int next = held.get(nextHold[depth]++);
          if (!seen[next]) {
            seen[next] = true;
            depth++;
            path[depth] = next;
            nextHold[depth] = 0;
          }
        } else {
          finished[done++] = unit;
          depth--;
        }
      }
    }

    // A walk backward along the holds from each unclaimed unit, in the reverse of that order,
    // claims one component.
    int[] component = new int[units];
    Arrays.fill(component, -1);
    int components = 0;
    int[] stack = new int[units];
    for (int k = units - 1; k >= 0; k--) {
      int start = finished[k];
      if (component[start] >= 0) {
        continue;
      }

      component[start] = components;
      int size = 0;
      stack[size++] = start;
      while (size > 0) {
        int unit = stack[--size];
        for (int holder : before.get(unit)) {
          if (component[holder] < 0) {
            component[holder] = components;
            stack[size++] = holder;
          }
        }
      }
      components++;
    }

    return component;
  }

  /// The index of the cell of the plan next to a cell in the direction a trait gives a content of
  /// it, when its family and trait give a direction and that cell is a cell of the plan.
  private static Optional<Integer> neighbor(
      Position at,
      Content content,
      Registry registry,
      BiFunction<Registry.Traits, Map<String, String>, Optional<Registry.Direction>> trait,
      Map<Position, Integer> index) {
    Registry.Family family = registry.blocks().get(content.block());
    if (family == null) {
      return Optional.empty();
    }

    return trait
        .apply(family.traits(), content.properties())
        .flatMap(direction ->
            Optional.ofNullable(
                index.get(Coordinates.offset(at, direction.dx(), direction.dy(), direction.dz()))));
  }
}
