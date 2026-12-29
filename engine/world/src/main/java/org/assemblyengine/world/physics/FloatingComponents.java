package org.assemblyengine.world.physics;

import java.math.BigInteger;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.extension.api.space.Side;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.world.Coordinates;
import org.assemblyengine.world.WorldFault;
import org.assemblyengine.world.snapshot.SnapshotView;

/// The unsupported-component rule: finds the components of blocks that a plan's writes leave with
/// no support, without reporting any that already floated before the plan.
///
/// A component is a maximal set of known, non-air cells joined face to face. It is supported when
/// one of its cells is on the snapshot's lowest layer, which is ground, or touches an unknown cell
/// that lies more than the margin from every cell the plan writes. Within the margin an unknown
/// cell supports nothing, and past it the rule reads on as evidence, so only what the plan newly
/// detaches is found. A component of the world after the plan floats newly when one of its cells
/// was not part of a floating component of the world before. The planner and the check both use the
/// components this finds.
public final class FloatingComponents {
  /// The rule's margin in face steps, a constant of the kernel.
  public static final int MARGIN = 16;

  // A tall column can have support just off its side. Limit the probe before the flood checks it.
  private static final int MAX_COLUMN_STEPS = 512;

  private static final Set<String> AIR =
      Set.of("minecraft:air", "minecraft:cave_air", "minecraft:void_air");

  // The six neighbors, the cell below last, so the flood pops it first and a component standing on
  // ground reaches it in the fewest steps.
  private static final List<Side> NEIGHBORS =
      List.of(Side.UP, Side.NORTH, Side.SOUTH, Side.WEST, Side.EAST, Side.DOWN);

  /// What the world holds in a cell.
  @FunctionalInterface
  public interface World {
    /// The content of the cell, or none when it is unknown, never air.
    Optional<Content> at(Position cell);
  }

  /// The chunk of a cell, which buckets the cells a plan writes.
  private record ChunkKey(long cx, long cz) {}

  /// The horizontal coordinates shared by every cell in a vertical support probe.
  private record Column(long x, long z) {}

  /// A live overlay. Only a rule run gets an index of the edits at its start.
  private record Overlay(
      SnapshotView snapshot, Map<Position, Content> cells, Optional<Map<Column, Long>> lowestWrites)
      implements World {
    @Override
    public Optional<Content> at(Position at) {
      Content content = cells.get(at);
      return content != null ? Optional.of(content) : snapshot.read(at);
    }

    /// Index the actual edits for this run only. The overlay can change between runs.
    private Overlay indexed() {
      var lowest = new LinkedHashMap<Column, Long>();
      for (Position at : cells.keySet()) {
        lowest.merge(new Column(at.x(), at.z()), at.y(), Math::min);
      }
      return new Overlay(snapshot, cells, Optional.of(lowest));
    }
  }

  private final World before;
  private final World after;
  private final long floorY;
  private final Set<Position> written;
  private final Map<ChunkKey, List<Position>> buckets = new LinkedHashMap<>();
  private final Map<Position, Boolean> farCache = new LinkedHashMap<>();
  private final Set<Position> supportedBefore = new LinkedHashSet<>();
  private final Set<Position> supportedAfter = new LinkedHashSet<>();

  /// A rule run over the two worlds, with the cells the plan writes bucketed by chunk for the
  /// margin.
  private FloatingComponents(World before, World after, long floorY, Collection<Position> written) {
    this.before = before;
    this.after = after instanceof Overlay overlay ? overlay.indexed() : after;
    this.floorY = floorY;
    this.written = new LinkedHashSet<>(written);

    for (Position at : this.written) {
      buckets
          .computeIfAbsent(
              new ChunkKey(
                  Math.floorDiv(at.x(), Coordinates.CHUNK_SIZE),
                  Math.floorDiv(at.z(), Coordinates.CHUNK_SIZE)),
              _ -> new ArrayList<>())
          .add(at);
    }
  }

  /// The components of the world after a plan that float and did not float before it, each as its
  /// cells from the bottom up, ordered by their lowest cell (y, then z, then x).
  ///
  /// @param before the world before the plan
  /// @param after the world once the plan is written
  /// @param floorY the y of the snapshot's lowest layer, whose known non-air cells are ground
  /// @param written the cells the plan writes, which are the only cells the two worlds can differ
  ///   in and the footprint the margin is measured from
  public static List<NavigableSet<Position>> newlyFloating(
      World before, World after, long floorY, Collection<Position> written) {
    return new FloatingComponents(before, after, floorY, written).find();
  }

  /// The cells, of those given, that hold a block the world before the plan held up: a known block
  /// that is not air, in a supported component. From the bottom up.
  ///
  /// @param before the world before the plan
  /// @param floorY the y of the snapshot's lowest layer
  /// @param written the cells the plan writes, the footprint the margin is measured from
  /// @param cells the cells to judge
  public static NavigableSet<Position> heldUp(
      World before, long floorY, Collection<Position> written, Collection<Position> cells) {
    return new FloatingComponents(before, before, floorY, written).heldUpAmong(cells);
  }

  /// The element a floating component's finding is placed at: the one that owns the component's
  /// lowest owned cell, and for a component with no owned cell the one that owns or sets the
  /// written cell touching it that comes first from the bottom up.
  ///
  /// @param component the component's cells
  /// @param owners the element that owns each cell the plan writes or confirms that has an owner
  /// @param setters the element that sets each cell the plan writes, whether or not it has an owner
  public static String attributedTo(
      NavigableSet<Position> component,
      Map<Position, String> owners,
      Map<Position, String> setters) {
    for (Position at : component) {
      String owner = owners.get(at);
      if (owner != null) {
        return owner;
      }
    }

    // A component with no written cell was cut from its support by a written cell it touches:
    // the path that held it up left it through a cell that is air now, and only a written cell
    // changed.
    var touching = new TreeSet<Position>(Coordinates.BOTTOM_UP);
    for (Position at : component) {
      for (Side side : NEIGHBORS) {
        PhysicsCoordinates.step(at, side).filter(setters::containsKey).ifPresent(touching::add);
      }
    }

    if (touching.isEmpty()) {
      throw new WorldFault(
          "floating-component-touches-a-write-cell", "the component at " + component.first());
    }

    Position nearest = touching.first();
    String owner = owners.get(nearest);
    return owner != null ? owner : Objects.requireNonNull(setters.get(nearest), "its setter");
  }

  /// A world that reads the cells given and, for any other cell, the snapshot.
  public static World overlay(SnapshotView snapshot, Map<Position, Content> cells) {
    return new Overlay(snapshot, cells, Optional.empty());
  }

  /// Floods the world after the plan from each solid cell the plan writes or touches, since a
  /// component that differs from the world before holds or touches a written cell.
  ///
  /// A floating component is reported only when it has a cell within the margin of the footprint.
  /// Every seed is a written cell or one of its six neighbors, so a component found from a seed
  /// holds a cell within one step of a written cell, and the condition holds for each component
  /// found without a test of its own.
  private List<NavigableSet<Position>> find() {
    var seeds = new TreeSet<Position>(Coordinates.BOTTOM_UP);
    for (Position at : written) {
      seeds.add(at);
      for (Side side : NEIGHBORS) {
        PhysicsCoordinates.step(at, side).ifPresent(seeds::add);
      }
    }

    // The cells of the floating components found so far; the supported ones are in
    // `supportedAfter`.
    var floated = new LinkedHashSet<Position>();
    var found = new ArrayList<NavigableSet<Position>>();
    for (Position seed : seeds) {
      if (floated.contains(seed)
          || supportedAfter.contains(seed)
          || after.at(seed).filter(content -> !air(content)).isEmpty()) {
        continue;
      }

      Optional<NavigableSet<Position>> floating = flood(after, supportedAfter, seed);
      if (floating.isEmpty()) {
        continue;
      }

      floated.addAll(floating.get());
      if (newly(floating.get())) {
        found.add(floating.get());
      }
    }

    found.sort(Comparator.comparing(NavigableSet::first, Coordinates.BOTTOM_UP));
    return Collections.unmodifiableList(found);
  }

  /// Whether a floating component of the world after was not floating, whole, before the plan.
  private boolean newly(NavigableSet<Position> component) {
    for (Position at : component) {
      if (before.at(at).filter(content -> !air(content)).isEmpty()) {
        return true;
      }
    }

    // Every cell was solid before, so the component lay inside one component of the world before.
    return flood(before, supportedBefore, component.first()).isEmpty();
  }

  /// Judges each cell once: the flood of one component answers for every cell it holds.
  private NavigableSet<Position> heldUpAmong(Collection<Position> cells) {
    var floated = new LinkedHashSet<Position>();
    var held = new TreeSet<Position>(Coordinates.BOTTOM_UP);
    for (Position at : cells) {
      if (floated.contains(at) || before.at(at).filter(content -> !air(content)).isEmpty()) {
        continue;
      }

      flood(before, supportedBefore, at).ifPresentOrElse(floated::addAll, () -> held.add(at));
    }

    return Collections.unmodifiableNavigableSet(held);
  }

  /// Floods the component of `start` in the world, and gives its cells when none of them is
  /// supported, and nothing when one is, in which case every cell the flood reached joins
  /// `supported`.
  private Optional<NavigableSet<Position>> flood(
      World world, Set<Position> supported, Position start) {
    if (groundedBelow(world, supported, start)) return Optional.empty();

    var reached = new LinkedHashSet<Position>();
    Deque<Position> stack = new ArrayDeque<>();
    reached.add(start);
    stack.push(start);

    while (!stack.isEmpty()) {
      Position at = stack.pop();
      if (at.y() == floorY || supported.contains(at)) {
        supported.addAll(reached);
        return Optional.empty();
      }

      for (Side side : NEIGHBORS) {
        Optional<Position> neighbor = PhysicsCoordinates.step(at, side);
        if (neighbor.isEmpty()) {
          if (farBeyond(at, side)) {
            supported.addAll(reached);
            return Optional.empty();
          }
          continue;
        }
        Position next = neighbor.orElseThrow();
        if (reached.contains(next)) {
          continue;
        }

        Optional<Content> content = world.at(next);
        if (content.isEmpty()) {
          if (far(next)) {
            supported.addAll(reached);
            return Optional.empty();
          }
        } else if (!air(content.get())) {
          reached.add(next);
          stack.push(next);
        }
      }
    }

    var cells = new TreeSet<Position>(Coordinates.BOTTOM_UP);
    cells.addAll(reached);
    return Optional.of(Collections.unmodifiableNavigableSet(cells));
  }

  /// A solid column reaching the floor or a proven cell suffices. A gap, unknown cell or coordinate
  /// limit leaves the full flood to decide, including support through other faces.
  private boolean groundedBelow(World world, Set<Position> supported, Position start) {
    if (world instanceof Overlay overlay && groundedInSnapshot(overlay, start)) {
      supported.add(start);
      return true;
    }
    Position at = start;
    int steps = 0;
    while (at.y() != floorY && !supported.contains(at)) {
      if (steps == MAX_COLUMN_STEPS || at.y() == Long.MIN_VALUE) return false;
      steps++;
      at = new Position(at.x(), at.y() - 1, at.z());
      var content = world.at(at);
      if (content.isEmpty() || air(content.get())) return false;
    }
    // The intermediate cells only prove support for the seed. Keep the seed so a higher
    // seed in the same column can stop here without retaining every cell down to the floor.
    supported.add(start);
    return true;
  }

  /// Only a complete, unedited column below the seed proves support here. The ordinary walk still
  /// handles cuts, gaps, earlier support and the limit on deep probes.
  private boolean groundedInSnapshot(Overlay overlay, Position start) {
    long depth = start.y() - floorY;
    if (overlay.lowestWrites().isEmpty()
        || overlay.snapshot().floorY() != floorY
        || start.y() <= floorY
        || depth <= 0
        || depth > MAX_COLUMN_STEPS) {
      return false;
    }
    var lowest = overlay.lowestWrites().orElseThrow().get(new Column(start.x(), start.z()));
    if (lowest != null && lowest < start.y()) return false;
    var below = new Position(start.x(), start.y() - 1, start.z());
    return overlay.snapshot().matchesColumnToFloor(below, content -> !air(content));
  }

  /// Whether the content is air, of the kinds of air the kernel knows, which the physical rules
  /// count alike.
  public static boolean air(Content content) {
    return air(content.block());
  }

  /// Whether a block is air, of the kinds of air the kernel knows.
  public static boolean air(String block) {
    return AIR.contains(block);
  }

  /// Whether the unknown cell lies more than the margin from every cell the plan writes, so that it
  /// supports what touches it.
  private boolean far(Position unknown) {
    return farCache.computeIfAbsent(unknown, this::computeFar);
  }

  /// Works out whether [#far] holds, by the cells the plan writes in the chunks around the cell.
  private boolean computeFar(Position unknown) {
    long cx = Math.floorDiv(unknown.x(), Coordinates.CHUNK_SIZE);
    long cz = Math.floorDiv(unknown.z(), Coordinates.CHUNK_SIZE);
    // A cell within the margin of another is at most one chunk from it on each horizontal axis.
    for (long dx = -1; dx <= 1; dx++) {
      for (long dz = -1; dz <= 1; dz++) {
        for (Position at : buckets.getOrDefault(new ChunkKey(cx + dx, cz + dz), List.of())) {
          if (withinMargin(at, unknown)) {
            return false;
          }
        }
      }
    }

    return true;
  }

  /// Tests a bounded Manhattan distance without overflowing between distant coordinates.
  private static boolean withinMargin(Position a, Position b) {
    return distance(a.x(), b.x()) + distance(a.y(), b.y()) + distance(a.z(), b.z()) <= MARGIN;
  }

  /// Caps the distance beyond the margin before subtracting the coordinates.
  private static long distance(long a, long b) {
    long low = Math.min(a, b);
    long high = Math.max(a, b);
    if (low <= Long.MAX_VALUE - MARGIN && high > low + MARGIN) return MARGIN + 1;
    return high - low;
  }

  /// Measures an unknown neighbor beyond the position domain without wrapping it.
  private boolean farBeyond(Position at, Side side) {
    long dx = side == Side.WEST ? -1 : side == Side.EAST ? 1 : 0;
    long dy = side == Side.DOWN ? -1 : side == Side.UP ? 1 : 0;
    long dz = side == Side.NORTH ? -1 : side == Side.SOUTH ? 1 : 0;
    BigInteger x = BigInteger.valueOf(at.x()).add(BigInteger.valueOf(dx));
    BigInteger y = BigInteger.valueOf(at.y()).add(BigInteger.valueOf(dy));
    BigInteger z = BigInteger.valueOf(at.z()).add(BigInteger.valueOf(dz));
    for (Position cell : written) {
      BigInteger distance =
          x.subtract(BigInteger.valueOf(cell.x()))
              .abs()
              .add(y.subtract(BigInteger.valueOf(cell.y())).abs())
              .add(z.subtract(BigInteger.valueOf(cell.z())).abs());
      if (distance.compareTo(BigInteger.valueOf(MARGIN)) <= 0) return false;
    }
    return true;
  }
}
