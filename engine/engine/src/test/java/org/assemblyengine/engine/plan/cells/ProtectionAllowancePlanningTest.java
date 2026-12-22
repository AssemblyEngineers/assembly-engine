package org.assemblyengine.engine.plan.cells;

import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.composed;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.described;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.owned;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// Pins that a protection's `allows` holds for an element an extension composes, which is judged
/// for its protections apart from a `cells` element.
class ProtectionAllowancePlanningTest {
  @Test
  void onlyTheExtensionElementAProtectionAllowsIsPlannedInsideIt() {
    var bore = block("bore", new Position(0, 1, 0));
    var other = block("other", new Position(1, 1, 0));
    var guard = new Box(new Position(0, 1, 0), new Position(1, 1, 0));

    var site =
        new Site(
            "site",
            "minecraft:overworld",
            PlanData.BOUNDS,
            List.of(),
            List.of(bore.element(), other.element()),
            List.of(guard),
            List.of(),
            Map.of(),
            List.of(),
            List.of(),
            Map.of(),
            Map.of("guard", guard),
            Map.of("guard", Set.of("bore")));
    var planned =
        CellPlannerFixtures.plan(
            site, SupportedFloor.snapshot(), PlanData.supported(), Map.of(), List.of(bore, other));

    assertEquals(List.of("AE5001 protected other"), described(planned));
    assertEquals(
        List.of(new Position(0, 1, 0)), planned.cells().stream().map(cell -> cell.at()).toList());
  }

  private static Lowered.Composed block(String name, Position at) {
    return composed(name, Map.of(at, owned(name, "minecraft:stone", Map.of())));
  }
}
