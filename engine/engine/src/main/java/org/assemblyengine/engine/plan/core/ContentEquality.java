package org.assemblyengine.engine.plan.core;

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
  private ContentEquality() {}

  /// Whether the two contents are equal under the masks of `equality`, a payload that is not NBT
  /// counting as none.
  public static boolean equal(Equality equality, Content a, Content b) {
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
