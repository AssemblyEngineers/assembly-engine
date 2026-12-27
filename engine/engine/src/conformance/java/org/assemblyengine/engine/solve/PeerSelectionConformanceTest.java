package org.assemblyengine.engine.solve;

import static org.assemblyengine.engine.plan.SolverInputSites.parse;
import static org.assemblyengine.engine.solve.PeerPlaceSites.COMPONENT;
import static org.assemblyengine.engine.solve.PeerPlaceSites.binding;
import static org.assemblyengine.engine.solve.PeerPlaceSites.element;
import static org.assemblyengine.engine.solve.PeerPlaceSites.kind;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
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
    return withDigests(base);
  }

  /// Assign the fixture digests independently of the place calculation.
  private static EditorResult.SolvedBinding withDigests(EditorResult.SolvedBinding base) {
    return new EditorResult.SolvedBinding(
        base.metadata(),
        base.uses(),
        base.constraints(),
        base.elements(),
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
    var saved = PeerSelections.read(queries.selections(), "", Set.of());
    assertEquals(new PeerSelections.Replay(true, 6), saved.replay(site, "current"));
    assertFalse(saved.replay(site, "a").matches());
    assertEquals(Set.of("a", "b"), saved.viewNames());

    queries.ask("trace");
    var fields = new LinkedHashMap<>(queries.selections());
    fields.put("peers", queries.observation().orElseThrow());
    fields.putAll(
        parse("{\"bounds\":[[0,0,0],[1,1,1]],\"groups\":[],\"member\":\"answer\"}").members());
    var file = SolvedData.write(CanonicalJson.write(new JsonObject(fields)), new byte[0]);
    var envelope = SolvedData.read(file).orElseThrow();
    assertEquals(new PeerSelections.Replay(true, 6), envelope.replayPeers(site, "current"));
    var changed =
        new EditorResult.SolvedBinding(
            site.metadata(),
            site.uses(),
            site.constraints(),
            site.elements(),
            site.settings(),
            name -> java.util.HexFormat.of().parseHex(B));
    assertFalse(envelope.peers().orElseThrow().matches(changed, "current"));
    assertEquals(new PeerSelections.Replay(false, 6), envelope.replayPeers(changed, "current"));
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
    var saved = PeerSelections.read(queries.selections(), "", Set.of());
    assertTrue(saved.viewNames().isEmpty());
    assertEquals(new PeerSelections.Replay(true, 3), saved.replay(site, "current"));
    assertTrue(saved.asked(COMPONENT, "trace"));
    assertFalse(saved.asked("fixture.other", "trace"));
  }

  @Test
  void anUnknownSubjectRecordsNullAndARepeatedNeighborhoodCostsNothing() {
    var kind = kind(Map.of(), "trace");
    var subject = element(kind, "a", parse("{\"path\":[]}").members());
    var current = element(kind, "current", parse("{\"path\":[[0,0,0]]}").members());
    var peer = element(kind, "b", parse("{\"path\":[[50,0,0]]}").members());
    var site = withDigests(binding(Map.of(), List.of(kind), List.of(subject, current, peer)));
    var queries = new PeerQueries(site, COMPONENT, "current");
    queries.lookup("trace", "a");
    assertEquals(List.of(peer, current), queries.around("a", "trace"));
    queries.around("a", "trace");
    assertEquals(3, queries.comparisons());
    var fields = queries.selections();
    var saved = PeerSelections.read(fields, "", Set.of());
    assertEquals(new PeerSelections.Replay(true, 3), saved.replay(site, "current"));
    assertTrue(saved.asked(COMPONENT, "trace"));
    var row = ((JsonArray) fields.get("peerNeighborhoods")).elements();
    var questions = ((JsonArray) row.getLast()).elements();
    assertEquals(JsonNull.NULL, ((JsonArray) questions.getFirst()).elements().get(2));
  }

  @Test
  void replayRebuildsTheWholeSubjectEvenWhenItsDigestAndNeighborsStayEqual() {
    var site = site();
    var queries = new PeerQueries(site, COMPONENT, "current");
    queries.lookup("trace", "a");
    queries.around("a", "trace");
    var saved = PeerSelections.read(queries.selections(), "", Set.of());
    assertEquals(new PeerSelections.Replay(true, 3), saved.replay(site, "current"));
    var kind = site.metadata().kinds().getFirst();
    var moved = element(kind, "a", parse("{\"path\":[[2,0,0]]}").members());
    var elements = List.of(site.elements().getFirst(), site.elements().get(1), moved);
    var changed = withDigests(binding(Map.of(), List.of(kind), elements));
    assertEquals(new PeerSelections.Replay(false, 3), saved.replay(changed, "current"));
  }

  @Test
  void aMissingSubjectDoesNotStopTheRemainingQuestions() {
    var site = site();
    var queries = new PeerQueries(site, COMPONENT, "current");
    queries.lookup("trace", "a");
    queries.lookup("trace", "b");
    queries.around("a", "trace");
    queries.around("b", "trace");
    var saved = PeerSelections.read(queries.selections(), "", Set.of());
    assertEquals(new PeerSelections.Replay(true, 6), saved.replay(site, "current"));
    var remaining = site.elements().subList(0, 2);
    var after = withDigests(binding(Map.of(), site.metadata().kinds(), remaining));
    assertEquals(new PeerSelections.Replay(false, 3), saved.replay(after, "current"));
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
            "\"peerNeighborhoods\":[\"fixture.near\",[[\"a\",\"trace\",null,[]]]]",
            "\"peerNames\":[\"fixture.near\",[[\"trace\",[\"a\"]]]],\"peerNeighborhoods\":[\"fixture.near\",[[\"a\",\"trace\",null,[]]]]",
            "\"peerByName\":[\"fixture.near\",[[\"trace\",\"a\",null]]],\"peerNeighborhoods\":[\"fixture.near\",[[\"a\",\"trace\",null,[]]]]",
            "\"peerByName\":[\"fixture.near\",[[\"trace\",\"a\",\""
                + A
                + "\"]]],\"peerNeighborhoods\":[\"fixture.near\",[[\"a\",\"trace\",null,[]],[\"a\",\"trace\",null,[]]]]",
            "\"peerNeighborhoods\":[\"fixture.near\",[[\"a\",\"trace\",null,[[\"b\",\""
                + B
                + "\"]]],[\"b\",\"trace\",null,[[\"a\",\""
                + A
                + "\"]]]]]",
            "\"peerNames\":[\"fixture.near\",[[\"trace\",[]]]],\"peers\":[\"fixture.other\",[[\"trace\",[]]]]")) {
      var context =
          parse("{\"bounds\":[[0,0,0],[1,1,1]],\"groups\":[],\"member\":\"route\"," + fields + "}");
      assertTrue(
          SolvedData.read(SolvedData.write(CanonicalJson.write(context), new byte[0])).isEmpty(),
          fields);
    }
  }
}
