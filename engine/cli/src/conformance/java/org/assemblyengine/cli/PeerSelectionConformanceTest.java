package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.authoring.api.DesignEdit;
import org.assemblyengine.authoring.api.DesignLink;
import org.assemblyengine.authoring.api.DesignValue;
import org.assemblyengine.authoring.api.Edit;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.EditorResult.SolveState;
import org.assemblyengine.engine.plan.element.SolvedData;
import org.assemblyengine.engine.solve.DesignRewrite;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

/// Captures the three direct questions through a real worker and replays their saved bytes.
class PeerSelectionConformanceTest {
  private static final String COMPONENT = "fixture.peers";
  private static final Name PIER = new Name("pier");
  private static final Name ANSWER = new Name("answer");
  private static final Name NORTH = new Name("north");
  private static final Name INLAND = new Name("inland");
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Box AT = new Box(new Position(2, 1, 2), new Position(2, 1, 2));
  @TempDir Path root;

  private static QuerySite site() throws Exception {
    return QuerySite.base(QuerySite.PEERS).changed(JSON.readTree("{\"entry\":\"Located\"}"));
  }

  /// Opens the captured binding through the same selection path as a standalone solver.
  private WorkerSolve solve(QuerySite site) throws Exception {
    site.lay(root);
    var checkpoint = WorkerListFixtures.checkpoint(root, QuerySite.inputs());
    var selected = WorkerSolve.select(checkpoint, COMPONENT, new Name("deck"), "main");
    return assertInstanceOf(WorkerSolve.Selection.Ready.class, selected).solve();
  }

  private static byte[] saved(WorkerProblem problem) {
    var digest = problem.element().digest();
    var payload = new byte[digest.remaining()];
    digest.get(payload);
    return Engine.solvedEnvelope(problem.context(ANSWER), payload);
  }

  /// Checks the editor's verdict using the independently captured answer.
  private SolveState state(QuerySite site, byte[] answer) throws Exception {
    site.solved("main", answer).lay(root);
    var result = new Engine(root).compileForEditor(QuerySite.inputs(), Map.of());
    return result.bound().orElseThrow().elements().stream()
        .filter(element -> element.name().equals("main"))
        .findFirst()
        .orElseThrow()
        .solved()
        .get("answer");
  }

  @Test
  void onlyReturnedViewsContributeDigestsAndMemberReads() throws Exception {
    var problem = solve(site()).problem();
    var peers = problem.peersNear(PIER, List.of(AT, AT));
    assertEquals(List.of(NORTH), peers.stream().map(Element::name).toList());
    assertThrows(UnsupportedOperationException.class, peers::clear);
    assertEquals(List.of(INLAND, NORTH, new Name("south")), problem.peerNames(PIER));
    assertTrue(problem.peer(PIER, new Name("remote")).isEmpty());
    assertTrue(problem.peer(new Name("deck"), new Name("main")).isEmpty());
    var distant = problem.peer(PIER, INLAND).orElseThrow();
    assertThrows(IllegalStateException.class, () -> peers.getFirst().digestOf(new Name("arm")));
    assertThrows(IllegalStateException.class, () -> peers.getFirst().dataFile(new Name("notes")));
    assertThrows(IllegalStateException.class, () -> peers.getFirst().kit(new Name("gauge")));
    assertEquals(INLAND, distant.name());
    problem.peersNear(PIER, List.of(AT));
    problem.peerNames(PIER);
    problem.peer(PIER, INLAND);
    assertEquals(9, problem.peerComparisons());
    var envelope = SolvedData.read(saved(problem)).orElseThrow();
    assertEquals(Set.of("north", "inland"), envelope.peerViewNames());
    assertTrue(envelope.peers().isEmpty());
    assertEquals(SolveState.CURRENT, state(site(), saved(problem)));
  }

  @Test
  void projectionsKeepTheirExactViewEvenWhenAnotherQueryReturnsTheSamePeer() throws Exception {
    var problem = solve(site()).problem();
    var direct = problem.named(NORTH);
    var nearby = problem.peersNear(PIER, List.of(AT)).getFirst();
    var lookup = problem.peer(PIER, NORTH).orElseThrow();
    var nearLink = projection(nearby);
    assertThrows(IllegalArgumentException.class, () -> problem.requireOutgoing(nearLink));
    var rows = problem.outgoing(nearLink);
    assertEquals(new Name("south"), rows.getFirst().name());
    assertTrue(rows.getFirst().written().isEmpty());
    assertEquals(rows, problem.outgoing(projection(lookup)));
    assertEquals(rows, problem.outgoing(nearLink));
    assertThrows(IllegalArgumentException.class, () -> problem.outgoing(projection(direct)));
    var invented =
        (Element)
            java.lang.reflect.Proxy.newProxyInstance(
                Element.class.getClassLoader(),
                new Class<?>[] {Element.class},
                (_, method, _) -> method.getName().equals("name") ? NORTH : true);
    assertThrows(IllegalArgumentException.class, () -> problem.outgoing(projection(invented)));
    var foreign = solve(site()).problem().peersNear(PIER, List.of(AT)).getFirst();
    assertThrows(IllegalArgumentException.class, () -> problem.outgoing(projection(foreign)));
    for (var member : List.of("notes", "gauge", "answer", "digest")) {
      var invalid =
          new DesignLink(nearby, COMPONENT, PIER, new Name("next"), List.of(new Name(member)));
      assertThrows(IllegalArgumentException.class, () -> problem.outgoing(invalid));
    }
    var target =
        new DesignLink(
            problem.element(), COMPONENT, PIER, new Name("on"), List.of(new Name("height")));
    assertEquals(
        new DesignValue.IntegerValue(7),
        problem.outgoing(target).getFirst().written().get(new Name("height")));
    problem.prepareLinks(List.of());
    assertFalse(problem.linkEvidence().isPresent());
    var envelope = SolvedData.read(saved(problem)).orElseThrow();
    assertEquals(Set.of("north"), envelope.peerViewNames());
    assertEquals(SolveState.CURRENT, state(site(), saved(problem)));
    var wire = JSON.readTree(problem.context(ANSWER)).path("links").get(1);
    assertEquals(3, wire.size());
    assertEquals("peerByName", wire.get(1).get(2).get(0).asString());
    assertEquals("peersNear", wire.get(2).get(2).get(0).asString());
  }

  @Test
  void aReturnedTargetKeepsEachNeighborhoodAsItsOwnOrigin() throws Exception {
    var problem = solve(site()).problem();
    var deck = new Name("deck");
    var north = problem.peer(PIER, NORTH).orElseThrow();
    var south = problem.peer(PIER, new Name("south")).orElseThrow();
    var first = problem.peersNear(north, deck).getFirst();
    var second = problem.peersNear(south, deck).getFirst();
    assertNotSame(first, second);
    assertNotSame(first, problem.element());
    for (var subject : List.of(first, second, problem.element())) {
      var outgoing = new DesignLink(subject, COMPONENT, PIER, new Name("on"), List.of());
      var incoming = new DesignLink(subject, COMPONENT, PIER, new Name("next"), List.of());
      assertEquals(NORTH, problem.outgoing(outgoing).getFirst().name());
      assertTrue(problem.incoming(incoming).isEmpty());
    }
    problem.prepareLinks(List.of());
    var rows = JSON.readTree(problem.context(ANSWER)).path("links").get(1);
    assertEquals(6, rows.size());
    for (int i : List.of(0, 3)) {
      assertTrue(rows.get(i).get(2).isNull());
      assertEquals("north", rows.get(i + 1).get(2).get(3).asString());
      assertEquals("south", rows.get(i + 2).get(2).get(3).asString());
    }
    assertEquals(SolveState.CURRENT, state(site(), saved(problem)));
  }

  @Test
  void rawBoxPrefixesSortBeforeTheirExtensionsInEitherCaptureOrder() throws Exception {
    var far = new Box(new Position(12, 1, 2), new Position(12, 1, 2));
    var queries = List.of(List.of(AT), List.of(AT, far));
    for (var order : List.of(queries, queries.reversed())) {
      var problem = solve(site()).problem();
      for (var boxes : order) {
        var peer =
            problem.peersNear(PIER, boxes).stream()
                .filter(candidate -> candidate.name().equals(NORTH))
                .findFirst()
                .orElseThrow();
        problem.outgoing(projection(peer));
      }
      problem.prepareLinks(List.of());
      var rows = JSON.readTree(problem.context(ANSWER)).path("links").get(1);
      assertEquals(1, rows.get(0).get(2).get(3).size(), rows::toString);
      assertEquals(2, rows.get(1).get(2).get(3).size());
      assertEquals(SolveState.CURRENT, state(site(), saved(problem)));
    }
  }

  @Test
  void outgoingRowsShareTheImmutableReferenceIncludingRepeatedNames() throws Exception {
    var text =
        java.nio.file.Files.readString(QuerySite.PEERS.cases().resolve("site/piers.ae"))
            .replace("arms = [south]", "arms = [south, south]");
    var change = JSON.createObjectNode();
    change.putObject("files").put("piers.ae", text);
    var changed = site().changed(change);
    var problem = solve(changed).problem();
    var peer = problem.peer(PIER, NORTH).orElseThrow();
    var rows = problem.outgoing(new DesignLink(peer, COMPONENT, PIER, new Name("arms"), List.of()));
    assertEquals(2, rows.size());
    assertEquals(List.of(new Name("south"), new Name("south")), rows.getFirst().referenced());
    assertSame(rows.getFirst().referenced(), rows.getLast().referenced());
    assertThrows(UnsupportedOperationException.class, rows.getFirst().referenced()::clear);
  }

  @Test
  void requiringAProjectionGuardsOnlyTheAskedView() throws Exception {
    var problem = solve(site()).problem();
    var nearby = problem.peersNear(PIER, List.of(AT)).getFirst();
    var question = projection(nearby);
    problem.outgoing(question);
    var byName = projection(problem.peer(PIER, NORTH).orElseThrow());
    assertThrows(IllegalArgumentException.class, () -> problem.requireOutgoing(byName));
    problem.requireOutgoing(question);
    problem.prepareLinks(List.of());
    assertTrue(problem.linkEvidence().isPresent());
    assertEquals(SolveState.CURRENT, state(site(), saved(problem)));
  }

  @Test
  void aMissingParentCannotBeSubstitutedByAnotherAnswerWithTheSameName() throws Exception {
    var problem = solve(site()).problem();
    var nearby = problem.peersNear(PIER, List.of(AT)).getFirst();
    assertTrue(problem.peer(PIER, NORTH).isPresent());
    problem.outgoing(projection(nearby));
    problem.prepareLinks(List.of());
    var fields = (tools.jackson.databind.node.ObjectNode) JSON.readTree(problem.context(ANSWER));
    fields.remove("peersNear");
    var damaged = Engine.solvedEnvelope(JSON.writeValueAsBytes(fields), new byte[0]);
    assertTrue(SolvedData.read(damaged).isEmpty());
  }

  private static DesignLink projection(Element peer) {
    return new DesignLink(peer, COMPONENT, PIER, new Name("next"), List.of(new Name("height")));
  }

  @Test
  void anIncomingQuestionCanUseAViewSuppliedOnlyByNearby() throws Exception {
    var problem = solve(site()).problem();
    var peer = problem.peersNear(PIER, List.of(AT)).getFirst();
    var link = new DesignLink(peer, COMPONENT, new Name("deck"), new Name("on"), List.of());
    assertEquals("main", problem.incoming(link).getFirst().name().text());
    problem.prepareLinks(List.of());
    assertTrue(problem.linkEvidence().isPresent());
    assertEquals(SolveState.CURRENT, state(site(), saved(problem)));
    assertTrue(SolvedData.read(saved(problem)).orElseThrow().peers().isEmpty());
  }

  @Test
  void onlyReturnedViewsCanAskAboutTheirOwnNeighborhood() throws Exception {
    var first = solve(site()).problem();
    var old = first.peers(PIER).getFirst();
    var problem = solve(site()).problem();
    var pier = problem.peersNear(PIER, List.of(AT)).getFirst();
    var deck = new Name("deck");
    var invented =
        (Element)
            java.lang.reflect.Proxy.newProxyInstance(
                Element.class.getClassLoader(), new Class<?>[] {Element.class}, (_, _, _) -> true);
    assertThrows(IllegalArgumentException.class, () -> problem.peersNear(invented, deck));
    assertThrows(IllegalArgumentException.class, () -> problem.peersNear(old, deck));
    assertThrows(IllegalArgumentException.class, () -> problem.peersNear(problem.element(), PIER));
    assertThrows(
        IllegalArgumentException.class, () -> problem.peersNear(problem.named(NORTH), PIER));
    assertThrows(
        IllegalArgumentException.class, () -> problem.peersNear(pier, new Name("missing")));
    assertThrows(NullPointerException.class, () -> problem.peersNear(pier, null));
    assertThrows(NullPointerException.class, () -> problem.peersNear(null, PIER));
    assertEquals(3, problem.peerComparisons());
    var neighbors = problem.peersNear(pier, deck);
    assertEquals(List.of(new Name("main")), neighbors.stream().map(Element::name).toList());
    assertThrows(UnsupportedOperationException.class, neighbors::clear);
    var main = neighbors.getFirst();
    assertThrows(IllegalStateException.class, () -> main.dataFile(ANSWER));
    assertEquals(
        List.of(NORTH, new Name("south")),
        problem.peersNear(main, PIER).stream().map(Element::name).toList());
    problem.peersNear(pier, deck);
    assertEquals(7, problem.peerComparisons());
    var envelope = SolvedData.read(saved(problem)).orElseThrow();
    assertEquals(Set.of("main", "north", "south"), envelope.peerViewNames());
    assertEquals(SolveState.CURRENT, state(site(), saved(problem)));
  }

  @Test
  void aBroadViewAndAByNameHitCanEachStartANeighborhood() throws Exception {
    var broad = solve(site()).problem();
    broad.peersNear(broad.peers(PIER).getFirst(), PIER);
    assertEquals(SolveState.CURRENT, state(site(), saved(broad)));
    var named = solve(site()).problem();
    named.peersNear(named.peer(PIER, INLAND).orElseThrow(), PIER);
    assertEquals(SolveState.CURRENT, state(site(), saved(named)));
    assertEquals(3, named.peerComparisons());
  }

  @Test
  void aDistantEditOnlyChangesTheLookupAndTheArrivalChangesTheEmptyAnswer() throws Exception {
    var site = site();
    var problem = solve(site).problem();
    problem.peerNames(PIER);
    problem.peersNear(PIER, List.of(AT));
    var local = saved(problem);
    problem.peer(PIER, INLAND);
    var distant = saved(problem);
    var changed =
        site.changed(
            JSON.readTree(
                """
                {"files":{"library/peers/inland.ae":"pier inland { at = { min = [13, 0, 2] max = [13, 0, 2] } }"}}
                """));
    assertEquals(SolveState.CURRENT, state(changed, local));
    assertEquals(SolveState.STALE, state(changed, distant));
    var empty = solve(site).problem();
    assertTrue(
        empty
            .peersNear(PIER, List.of(new Box(new Position(13, 1, 2), new Position(13, 1, 2))))
            .isEmpty());
    assertEquals(SolveState.STALE, state(changed, saved(empty)));
    assertEquals(SolveState.CURRENT, state(site, saved(empty)));
  }

  @Test
  void invalidQueriesRecordNothingAndAnUnknownPlaceIsBroad() throws Exception {
    var problem = solve(QuerySite.base(QuerySite.PEERS)).problem();
    var foreign = new Name("missing");
    assertThrows(IllegalArgumentException.class, () -> problem.peersNear(foreign, List.of()));
    assertThrows(IllegalArgumentException.class, () -> problem.peerNames(foreign));
    assertThrows(IllegalArgumentException.class, () -> problem.peer(foreign, NORTH));
    assertThrows(NullPointerException.class, () -> problem.peersNear(PIER, null));
    assertThrows(NullPointerException.class, () -> problem.peer(PIER, null));
    assertTrue(SolvedData.read(saved(problem)).orElseThrow().selections().isEmpty());
    assertEquals(0, problem.peerComparisons());
    assertEquals(3, problem.peersNear(PIER, List.of()).size());
    assertEquals(3, problem.peerComparisons());
  }

  @Test
  void aQueryAroundAReturnedPeerAlsoForbidsNewElementsOfTheAskedKind() throws Exception {
    var run = solve(site());
    var problem = run.problem();
    var subject = problem.peer(PIER, INLAND).orElseThrow();
    var deck = new Name("deck");
    assertTrue(problem.peersNear(subject, deck).isEmpty());
    var file =
        new DesignRewrite.SolvedFile(
            "answer", "data/solved/main.answer", new EditorResult.Source(saved(problem)));
    var at = new Edit(new Name("at"), "{ min = [20, 0, 2] max = [20, 0, 2] }");
    var add = new DesignEdit.NewElement(COMPONENT, deck, new Name("outside"), List.of(at));
    var failure =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                DesignOffer.of(
                    root,
                    run.binding(),
                    problem,
                    "main",
                    COMPONENT,
                    List.of(file),
                    List.of(add),
                    Map.of()));
    assertTrue(failure.getMessage().contains("asked for peers"), failure::getMessage);
  }

  @Test
  void anOutsideAdditionIsRefusedEvenAfterAnEmptyAnswer() throws Exception {
    var run = solve(site());
    var problem = run.problem();
    assertTrue(problem.peersNear(PIER, List.of()).isEmpty());
    var file =
        new DesignRewrite.SolvedFile(
            "answer", "data/solved/main.answer", new EditorResult.Source(saved(problem)));
    var at = new Edit(new Name("at"), "{ min = [20, 0, 2] max = [20, 0, 2] }");
    var add = new DesignEdit.NewElement(COMPONENT, PIER, new Name("outside"), List.of(at));
    var failure =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                DesignOffer.of(
                    root,
                    run.binding(),
                    problem,
                    "main",
                    COMPONENT,
                    List.of(file),
                    List.of(add),
                    Map.of()));
    assertTrue(failure.getMessage().contains("asked for peers"), failure.getMessage());
    var repeat = new DesignEdit.NewElement(COMPONENT, PIER, NORTH, List.of(at));
    assertTrue(
        DesignOffer.of(
                root,
                run.binding(),
                problem,
                "main",
                COMPONENT,
                List.of(file),
                List.of(repeat),
                Map.of())
            .isEmpty());
  }
}
