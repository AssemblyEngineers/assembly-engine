package org.assemblyengine.engine.plan.core;

import java.util.Set;
import java.util.function.BooleanSupplier;
import org.assemblyengine.engine.plan.compose.PlanCell.Air;
import org.assemblyengine.engine.plan.compose.WriteCell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Equality;
import org.assemblyengine.sync.protocol.Nbt;

/// How the engine compares content, wherever it asks whether a cell holds what is wanted there: the
/// planner deciding which cells are in place, the cells of an edited design, the re-read of
/// `confirm` cells, the check, fidelity sampling, the live rollback and the index diff. A server's
/// answer is only checked as base64, and [Equality] takes a payload that does not parse to be a
/// broken invariant, so a payload that is not NBT equals no payload here.
public final class ContentEquality {
  private static final Set<String> TURNING_SOILS =
      Set.of("minecraft:dirt", "minecraft:grass_block", "minecraft:mycelium");

  private ContentEquality() {}

  /// A change the game can make between a snapshot and a later read.
  public enum GameChange {
    NONE,
    LEAVES,
    SOIL
  }

  /// Compare the original states before masks hide properties. Identical content has no change.
  public static GameChange gameChange(Content found, Content wanted) {
    if (found.equals(wanted)) return GameChange.NONE;
    if (admitsTurnedSoil(found, wanted)) return GameChange.SOIL;
    if (!found.block().equals(wanted.block())
        || !hasLeafDistance(found)
        || !hasLeafDistance(wanted)) {
      return GameChange.NONE;
    }
    var properties = found.properties();
    var expected = wanted.properties();
    if (properties.size() != expected.size()) return GameChange.NONE;
    for (var property : properties.entrySet()) {
      if (!property.getKey().equals("distance")
          && !property.getValue().equals(expected.get(property.getKey()))) {
        return GameChange.NONE;
      }
    }
    return GameChange.LEAVES;
  }

  /// Only these states need a fresh read to detect a change the game can make.
  public static boolean canChange(Content content) {
    return isTurningSoil(content) || hasLeafDistance(content);
  }

  /// The built-in rule covers plain vanilla leaves with a distance property.
  private static boolean hasLeafDistance(Content content) {
    return content.optionalPayload().isEmpty()
        && content.block().startsWith("minecraft:")
        && content.block().endsWith("_leaves")
        && content.properties().containsKey("distance");
  }

  /// Compare under the masks and the game's changes, counting a payload that is not NBT as none.
  public static boolean equal(Equality equality, Content a, Content b) {
    return gameChange(a, b) != GameChange.NONE || matchesMasks(equality, a, b);
  }

  /// The mod compares only under the request masks. A rollback needs a fresh expectation when the
  /// engine accepts a change that this comparison would reject.
  public static boolean matchesMasks(Equality equality, Content a, Content b) {
    return equality.matches(formed(a), formed(b));
  }

  /// Whether the found content holds what the primary owner set. The exception is directional: an
  /// air write can admit water, but a water write still needs its own state.
  public static boolean holds(Equality equality, Content found, Content wanted, Air air) {
    return holds(equality, found, wanted, () -> air == Air.RUNNING_WATER);
  }

  /// Resolve a composed role only for an otherwise unequal pair that can admit running water.
  public static boolean holds(
      Equality equality, Content found, Content wanted, BooleanSupplier runningWater) {
    return equal(equality, found, wanted)
        || (admitsWater(found, wanted) && runningWater.getAsBoolean());
  }

  /// The only substitution a rollback may make for a marked air write.
  public static boolean admitsWater(Content found, Content wanted) {
    if (!wanted.block().equals("minecraft:air") || !found.block().equals("minecraft:water")) {
      return false;
    }
    String level = found.properties().get("level");
    return level != null && !level.equals("0");
  }

  /// The game turns these blocks into one another by its own ticks.
  public static boolean admitsTurnedSoil(Content found, Content wanted) {
    return isTurningSoil(found) && isTurningSoil(wanted);
  }

  /// Whether the content is grass, mycelium or dirt as the game itself leaves them. `snowy` follows
  /// the snow above, so no other property can be there to differ.
  public static boolean isTurningSoil(Content content) {
    return content.optionalPayload().isEmpty()
        && TURNING_SOILS.contains(content.block())
        && content.properties().keySet().stream().allMatch("snowy"::equals);
  }

  /// A confirmation records the observed state. Under an opt-in role a running level is evidence of
  /// the air it adopts, even after the level changes or the cell dries.
  public static Content adopted(Content observed, Air air) {
    return air == Air.RUNNING_WATER && admitsWater(observed, WriteCell.AIR)
        ? WriteCell.AIR
        : observed;
  }

  /// The content, without its payload when the payload is not NBT.
  private static Content formed(Content content) {
    boolean malformed =
        content.optionalPayload().filter(payload -> Nbt.parse(payload).isEmpty()).isPresent();

    return malformed ? new Content.Plain(content.block(), content.properties()) : content;
  }
}
