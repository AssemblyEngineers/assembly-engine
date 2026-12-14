package org.assemblyengine.engine.plan.cells;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.plan.core.Conditions;
import org.assemblyengine.engine.plan.core.FamilyDeclarations;
import org.assemblyengine.engine.plan.core.Reports;
import org.assemblyengine.engine.plan.core.Rules;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.world.snapshot.StoredSnapshot;

/// Builds plans and partner traits for two-cell block physics tests.
final class TwoCellPhysicsFixtures {

  // The block id of the one family a registry of `withTall` adds.
  static final String TALL = "test:tall";

  // The plan against the registry, with the default payloads and no connection rule.
  static CellPlanner.Planned plan(
      Registry registry,
      Map<String, String> payloads,
      StoredSnapshot snapshot,
      Site.Element... elements) {
    return CellPlanner.plan(
        new CellPlanner.SiteInput(PlanData.site(elements), List.of()),
        new CellPlanner.Stored(snapshot, registry),
        new FamilyDeclarations(
            payloads, Map.of(), Map.of(), Map.of(), Set.of(), Map.of(), Map.of()),
        new CellPlanner.Declared(Conditions.NONE, Rules.NONE, Reports.NONE));
  }

  // A rule of a `partner` trait.
  static Registry.Rule partner(Registry.Direction direction, String half) {
    return new Registry.Rule(direction, Map.of("half", half));
  }
}
