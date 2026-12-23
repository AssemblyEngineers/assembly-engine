package org.assemblyengine.engine.plan.cells;

import static org.assemblyengine.engine.plan.cells.CellPrediction.opposite;
import static org.assemblyengine.engine.plan.cells.CellPrediction.step;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.function.Predicate;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.plan.core.Corner;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Registry;
import org.jspecify.annotations.Nullable;

/// The corner rule, which tells how a block whose family has a `corner`, such as a stair, turns one
/// from the blocks in front of it, in back of it and beside it, as the game's
/// `StairBlock.getStairsShape` does in 1.20.1.
///
/// It reads which way the other blocks face and which half they are in, never how they turn, so the
/// order in which cells are planned does not matter.
final class CornerRule {
  private final Registry registry;
  private final Map<String, Corner> corners;
  private final Function<Position, Optional<Content>> stated;

  private final Predicate<Content> untold;

  /// A rule over the registry dump and the `corner` of each family that declares one.
  ///
  /// @param stated what the design sets a cell to, before any prediction, else what the snapshot
  ///   holds there, or none when neither tells
  /// @param untold whether a content may turn a block beside it though no family says how
  CornerRule(
      Registry registry,
      Map<String, Corner> corners,
      Function<Position, Optional<Content>> stated,
      Predicate<Content> untold) {
    this.registry = registry;
    this.corners = corners;
    this.stated = stated;
    this.untold = untold;
  }

  /// The content of a set cell with its corner predicted. It is `set` itself when its block has no
  /// corner, the dump does not give the block the property and its five values, the block faces
  /// none of the four sides or a cell the rule has to read has no content.
  Content cornered(Position at, Content set) {
    Corner corner = corners.get(set.block());
    if (corner == null) {
      return set;
    }

    Optional<String> shape = told(at, set, corner, stated);
    if (shape.isEmpty()) {
      return set;
    }

    SortedMap<String, String> properties = new TreeMap<>(CodePointOrder.INSTANCE);
    properties.putAll(set.properties());
    properties.put(corner.property(), shape.get());
    return set.optionalPayload()
        .<Content>map(payload -> new Content.WithPayload(set.block(), properties, payload))
        .orElseGet(() -> new Content.Plain(set.block(), properties));
  }

  /// Whether a block that no element sets stays as it is: the properties `named`, which its faces
  /// follow, are all its corner's, and the rule over what the plan leaves beside it gives the value
  /// it holds. A cell whose content may turn the block in a way no family tells counts as unknown.
  boolean keeps(Position at, Content held, Set<String> named) {
    Corner corner = corners.get(held.block());
    return corner != null
        && List.of(corner.property(), corner.facing(), corner.half()).containsAll(named)
        && told(at, held, corner, next -> stated.apply(next).filter(untold.negate()))
            .filter(value -> value.equals(held.properties().get(corner.property())))
            .isPresent();
  }

  /// The value the rule gives a content with this corner, or none when the dump does not give the
  /// block the property and its five values, the block faces none of the four sides or a cell the
  /// rule has to read has no content.
  private Optional<String> told(
      Position at, Content content, Corner corner, Function<Position, Optional<Content>> cells) {
    if (!shaped(content.block(), corner)) {
      return Optional.empty();
    }

    return side(content.properties().get(corner.facing()))
        .flatMap(front -> shape(at, content, corner, front, cells));
  }

  /// A pack's corner can be predicted only when the dump gives the block every value it writes.
  private boolean shaped(String block, Corner corner) {
    Registry.Family listed = registry.blocks().get(block);
    if (listed == null) {
      return false;
    }

    List<String> values = listed.states().properties().get(corner.property());
    return values != null
        && values.containsAll(
            List.of(
                corner.straight(),
                corner.innerLeft(),
                corner.innerRight(),
                corner.outerLeft(),
                corner.outerRight()));
  }

  /// The value for a block that faces `front`: outer from the cell in front, else inner from the
  /// cell in back, else straight, or none when a cell that decides it has no content.
  private Optional<String> shape(
      Position at,
      Content set,
      Corner corner,
      Registry.Direction front,
      Function<Position, Optional<Content>> cells) {
    Registry.Direction left = left(front);
    Optional<Content> ahead = cells.apply(step(at, front));
    if (ahead.isEmpty()) {
      return Optional.empty();
    }

    Optional<Registry.Direction> outer = turn(ahead.get(), set, corner, front);
    if (outer.isPresent()) {
      // A run that goes straight on beside the block keeps the block out of the corner.
      Optional<Content> beside = cells.apply(step(at, opposite(outer.get())));
      if (beside.isEmpty()) {
        return Optional.empty();
      }
      if (!continues(beside.get(), set, corner, front)) {
        return Optional.of(outer.get() == left ? corner.outerLeft() : corner.outerRight());
      }
    }

    Optional<Content> behind = cells.apply(step(at, opposite(front)));
    if (behind.isEmpty()) {
      return Optional.empty();
    }

    Optional<Registry.Direction> inner = turn(behind.get(), set, corner, front);
    if (inner.isPresent()) {
      Optional<Content> beside = cells.apply(step(at, inner.get()));
      if (beside.isEmpty()) {
        return Optional.empty();
      }
      if (!continues(beside.get(), set, corner, front)) {
        return Optional.of(inner.get() == left ? corner.innerLeft() : corner.innerRight());
      }
    }

    return Optional.of(corner.straight());
  }

  /// The side a partner faces when it turns from the run of a block that faces `front`.
  private Optional<Registry.Direction> turn(
      Content neighbor, Content set, Corner corner, Registry.Direction front) {
    return partnerFacing(neighbor, set, corner)
        .filter(facing -> facing != front && facing != opposite(front));
  }

  /// Whether a neighbor is a partner that faces the way a block that faces `front` does.
  private boolean continues(
      Content neighbor, Content set, Corner corner, Registry.Direction front) {
    return partnerFacing(neighbor, set, corner).filter(facing -> facing == front).isPresent();
  }

  /// The side a neighbor faces when it is a partner: its block has a corner and it is in the same
  /// half, each read from the property its own family names.
  private Optional<Registry.Direction> partnerFacing(Content neighbor, Content set, Corner corner) {
    Corner other = corners.get(neighbor.block());
    String half = set.properties().get(corner.half());
    if (other == null || half == null || !half.equals(neighbor.properties().get(other.half()))) {
      return Optional.empty();
    }

    return side(neighbor.properties().get(other.facing()));
  }

  /// The side a property's value names, when it names one.
  private static Optional<Registry.Direction> side(@Nullable String value) {
    return CellPrediction.SIDES.stream()
        .filter(side -> side.name().toLowerCase(Locale.ROOT).equals(value))
        .findFirst();
  }

  /// The side a quarter turn counterclockwise from a side, seen from above.
  private static Registry.Direction left(Registry.Direction front) {
    return switch (front) {
      case NORTH -> Registry.Direction.WEST;
      case WEST -> Registry.Direction.SOUTH;
      case SOUTH -> Registry.Direction.EAST;
      case EAST -> Registry.Direction.NORTH;
      case UP, DOWN -> throw new EngineFault("front-is-a-side", front.name());
    };
  }
}
