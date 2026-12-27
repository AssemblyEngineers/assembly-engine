package org.assemblyengine.engine.solve;

import static org.assemblyengine.engine.plan.SolverInputSites.parse;
import static org.assemblyengine.engine.solve.PeerPlaceSites.COMPONENT;
import static org.assemblyengine.engine.solve.PeerPlaceSites.binding;
import static org.assemblyengine.engine.solve.PeerPlaceSites.element;
import static org.assemblyengine.engine.solve.PeerPlaceSites.kind;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.plan.element.SolvedData;
import org.assemblyengine.engine.solve.PeerAreaIntersections.Query;
import org.junit.jupiter.api.Test;

/// Checks canonical questions and answers independently of worker dispatch and design parsing.
class PeerSelectionConformanceTest {
  private static final String A = "a".repeat(64);
  private static final String B = "b".repeat(64);
  private static final EditorResult.Box P = new EditorResult.Box(0, 0, 0, 0, 0, 0);
  private static final EditorResult.Box Q = new EditorResult.Box(1, 0, 0, 1, 0, 0);
  private static final EditorResult.Box R = new EditorResult.Box(0, 1, 0, 0, 1, 0);

  /// The subject and two candidate traces occupy distinct points outside one another's reach.
  private static EditorResult.SolvedBinding site() {
    var kind = kind(Map.of(), "trace");
    var origin = parse("{\"path\":[[0,0,0]]}").members();
    var other = parse("{\"path\":[[1,0,0]]}").members();
    var elements =
        List.of(
            element(kind, "b", origin),
            element(kind, "current", origin),
            element(kind, "a", other));
    var base = binding(Map.of(), List.of(kind), elements);
    return new EditorResult.SolvedBinding(
        base.metadata(),
        base.uses(),
        base.constraints(),
        elements,
        List.of(),
        name -> java.util.HexFormat.of().parseHex(name.equals("a") ? A : B));
  }

  @Test
  void eachDistinctQuestionCountsEveryCandidateOnceAtCaptureAndReplay() {
    var site = site();
    var queries = new PeerQueries(site, COMPONENT, "current");
    queries.near("trace", new Query(List.of(R, Q, P, Q)));
    queries.near("trace", new Query(List.of(P)));
    queries.near("trace", new Query(List.of()));
    queries.near("trace", new Query(List.of(P, Q, R)));
    assertEquals(6, queries.comparisons());
    var expected =
        parse(
            """
            {"peersNear":["fixture.near",[["trace",[],[]],
            ["trace",[[[0,0,0],[0,0,0]]],[["b","%s"]]],
            ["trace",[[[0,0,0],[0,0,0]],[[1,0,0],[1,0,0]],[[0,1,0],[0,1,0]]],
            [["a","%s"],["b","%s"]]]]]}
            """
                .formatted(B, A, B));
    assertEquals(expected.members(), queries.selections());
    var saved = PeerSelections.read(queries.selections(), COMPONENT);
    assertEquals(new PeerSelections.Replay(true, 6), saved.replay(site, "current"));
    assertFalse(saved.replay(site, "a").matches());
    assertEquals(Set.of("a", "b"), saved.viewNames());
  }

  @Test
  void membershipAndMissesCarryNoViewsOrDigests() {
    var site = site();
    var queries = new PeerQueries(site, COMPONENT, "current");
    assertEquals(List.of("a", "b"), queries.names("trace"));
    queries.names("trace");
    assertTrue(queries.lookup("trace", "lost").isEmpty());
    assertTrue(queries.viewNames().isEmpty());
    assertEquals(3, queries.comparisons());
    var saved = PeerSelections.read(queries.selections(), "");
    assertTrue(saved.viewNames().isEmpty());
    assertEquals(new PeerSelections.Replay(true, 3), saved.replay(site, "current"));
    assertTrue(saved.asked(COMPONENT, "trace"));
    assertFalse(saved.asked("fixture.other", "trace"));
  }

  @Test
  void malformedQuestionsAreInvalidBeforeReplay() {
    for (String fields :
        List.of(
            "\"peersNear\":[\"fixture.near\",[]]",
            "\"peersNear\":[\"fixture.near\",[[\"trace\",[],[]],[\"trace\",[],[]]]]",
            "\"peersNear\":[\"fixture.near\",[[\"trace\",[[[1,0,0],[0,0,0]]],[]]]]",
            "\"peersNear\":[\"fixture.near\",[[\"trace\",[[[0,0,0],[0,0,0]],[[0,0,0],[0,0,0]]],[]]]]",
            "\"peersNear\":[\"fixture.near\",[[\"trace\",[],[[\"a\",\"bad\"]]]]]",
            "\"peerByName\":[\"fixture.near\",[[\"trace\",\"a\",null],[\"trace\",\"a\",null]]]",
            "\"peerByName\":[\"fixture.near\",[[\"trace\",\"a\",\"\"]]]",
            "\"peerNames\":[\"fixture.near\",[[\"trace\",[\"z\",\"a\"]]]]",
            "\"peerNames\":[\"fixture.near\",[[\"trace\",[\"a\",\"a\"]]]]",
            "\"peerNames\":[\"fixture.near\",[[\"trace\",[[\"a\",\"bad\"]]]]]",
            "\"peerNames\":[\"Bad\",[[\"trace\",[]]]]",
            "\"peerNames\":[\"fixture.near\",[[\"trace\",[]]]],\"peers\":[\"fixture.other\",[[\"trace\",[]]]]")) {
      var context =
          parse("{\"bounds\":[[0,0,0],[1,1,1]],\"groups\":[],\"member\":\"route\"," + fields + "}");
      assertTrue(
          SolvedData.read(SolvedData.write(CanonicalJson.write(context), new byte[0])).isEmpty(),
          fields);
    }
  }
}
