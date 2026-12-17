package org.assemblyengine.engine.plan.lower;

import java.util.List;
import java.util.Map;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.registry.Registration;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.world.snapshot.StoredSnapshot;

/// Lowers a site for the tests of lowering, over the one entry lowering has, [Lowering#lower], for
/// a site whose members name no data file and whose block packs declare no payload or merge rule.
final class TestLowering {
  private TestLowering() {}

  /// What each extension element of the site lowers to, in code point order of their names.
  static List<Lowered> lower(
      Site site, List<Registration> registrations, StoredSnapshot snapshot, Registry registry) {
    return Lowering.lower(
        registrations, new Lowering.Inputs(site, snapshot, registry, Map.of(), Map.of(), Map.of()));
  }
}
