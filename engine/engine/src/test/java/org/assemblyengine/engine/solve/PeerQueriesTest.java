package org.assemblyengine.engine.solve;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.engine.editor.EditorResult;
import org.junit.jupiter.api.Test;

/// Pins what a recorded peer query asks of the site besides its peers.
class PeerQueriesTest {
  /// The conformance sites cannot separate this from the settings groups, which change too when a
  /// component that declares one stops being used.
  @Test
  void aComponentTheSiteNoLongerUsesDoesNotMatchThoughItStillRegistersTheKind() {
    var kinds = new TreeMap<String, List<PeerQueries.Peer>>();
    kinds.put("tower", List.of());
    var saved = new PeerQueries.Saved("solver.comp", kinds);

    assertTrue(saved.matches(binding(List.of("solver.comp")), "main"));
    assertFalse(saved.matches(binding(List.of()), "main"));
  }

  /// A binding with no element, whose one component registers the kind `tower`.
  private static EditorResult.SolvedBinding binding(List<String> uses) {
    var tower =
        new EditorResult.Kind(
            "solver.comp",
            "tower",
            Map.of(),
            List.of(),
            List.of(),
            Optional.empty(),
            Set.of(),
            Map.of(),
            Map.of());
    var constraints =
        new EditorResult.SiteConstraints(new EditorResult.Box(0, 0, 0, 1, 1, 1), Map.of());
    return new EditorResult.SolvedBinding(
        new EditorResult.Metadata(List.of(tower), Map.of(), List.of(), List.of()),
        uses,
        constraints,
        List.of(),
        List.of());
  }
}
