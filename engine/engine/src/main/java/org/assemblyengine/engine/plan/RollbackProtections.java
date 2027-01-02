package org.assemblyengine.engine.plan;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.plan.cells.ClaimDesign.Refusal;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.PlanRow;
import org.assemblyengine.engine.store.FileDurability;
import org.assemblyengine.world.Coordinates;

/// Check published protections without consulting a design or requiring the original header.
public final class RollbackProtections {
  private RollbackProtections() {}

  /// The caller holds the world lock. Only actual request cells can write to the server.
  public static void check(
      OpenedWorld world, String assembly, String dimension, List<PlanRow> inverse)
      throws IOException {
    var published = new SharedPublication(world, FileDurability.SYSTEM).readCommitted();
    var local = published.shares().get(assembly);
    // A removed assembly's share can have been dropped from the checked publication.
    for (var row : inverse) {
      var at = Coordinates.toSync(row.at());
      var conflicts = published.conflicts(assembly, dimension, at, Map.of());
      if (!conflicts.isEmpty()) throw new Refusal("AE4407 " + String.join(" ", conflicts));
      if (local != null && local.blocksWrite(dimension, row)) {
        throw new Refusal("AE4407 " + assembly + " protects " + at + " in " + dimension + ".");
      }
    }
  }
}
