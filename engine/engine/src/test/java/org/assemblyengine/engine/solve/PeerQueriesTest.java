package org.assemblyengine.engine.solve;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.junit.jupiter.api.Test;

/// Pins what a recorded peer query asks of the site besides its peers.
class PeerQueriesTest {
  @Test
  void aReviewReusesTheSameQuestionsAndChecksChangedCandidatesAndDigests() {
    var initial = binding(List.of("solver.comp"));
    var at = new Place.Position("site.ae", 1, 1);
    var one =
        new EditorResult.Element(
            "one", "tower", "solver.comp", at, at, at, at, Optional.empty(), Optional.empty());
    var two =
        new EditorResult.Element(
            "two", "tower", "solver.comp", at, at, at, at, Optional.empty(), Optional.empty());
    var reads = new AtomicInteger();
    var digest = new byte[32];
    var before =
        new EditorResult.SolvedBinding(
            initial.metadata(),
            initial.uses(),
            initial.constraints(),
            List.of(one),
            List.of(),
            name -> {
              reads.incrementAndGet();
              return digest;
            });
    var queries = new PeerQueries(before, "solver.comp", "main");
    queries.near("tower", new PeerAreaIntersections.Query(List.of()));
    queries.lookup("tower", "one");
    var fields = queries.selections();
    var saved = PeerSelections.read(fields, "", Set.of());
    var expected = new PeerSelections.Replay(true, 2);
    Engine.sharingPhysicalReplay(() -> {
      assertEquals(expected, saved.replay(before, "main"));
      reads.set(0);
      assertEquals(expected, PeerSelections.read(fields, "", Set.of()).replay(before, "main"));
      assertEquals(1, reads.get());
      var added =
          new EditorResult.SolvedBinding(
              initial.metadata(),
              initial.uses(),
              initial.constraints(),
              List.of(one, two),
              List.of(),
              name -> digest);
      assertFalse(saved.replay(added, "main").matches());
      assertFalse(saved.replay(before, "one").matches());
      digest[0] = 1;
      assertFalse(saved.replay(before, "main").matches());
      digest[0] = 0;
      return null;
    });
    reads.set(0);
    assertEquals(expected, saved.replay(before, "main"));
    assertEquals(2, reads.get());
  }

  @Test
  void aValidationPassSharesOneQuestionEvenAcrossManyProjectedSubjects() {
    var initial = binding(List.of("solver.comp"));
    var at = new Place.Position("site.ae", 1, 1);
    var candidates =
        List.of("one", "two").stream()
            .map(name ->
                new EditorResult.Element(
                    name,
                    "tower",
                    "solver.comp",
                    at,
                    at,
                    at,
                    at,
                    Optional.empty(),
                    Optional.empty()))
            .toList();
    var before =
        new EditorResult.SolvedBinding(
            initial.metadata(), initial.uses(), initial.constraints(), candidates, List.of());
    var origin = new PeerOrigin("peersNear", "tower", new JsonArray(List.of()));
    var first = new PeerOrigin.Replay(before, "solver.comp", "main");
    for (int i = 0; i < 100; i++) {
      assertTrue(first.returns(origin, "one"));
      assertTrue(first.returns(origin, "two"));
    }
    assertEquals(2, first.comparisons());
    var after = new PeerOrigin.Replay(initial, "solver.comp", "main");
    assertFalse(after.returns(origin, "one"));
    assertEquals(0, after.comparisons());
  }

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
