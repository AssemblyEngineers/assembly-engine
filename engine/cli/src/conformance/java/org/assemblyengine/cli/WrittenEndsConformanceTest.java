package org.assemblyengine.cli;

import static org.assemblyengine.cli.SolveGuardConformanceTest.check;
import static org.assemblyengine.cli.SolveGuardConformanceTest.guard;
import static org.assemblyengine.cli.SolveGuardConformanceTest.solve;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.assemblyengine.authoring.api.DesignEdit;
import org.assemblyengine.authoring.api.Edit;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.EditorResult.SolveState;
import org.assemblyengine.engine.plan.element.SolvedData;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/// Exercise written contacts on a locked component, including library and edited designs.
class WrittenEndsConformanceTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "solver-peers-near");
  private static final String COMPONENT = "fixture.ends";
  private static final Name LINE = new Name("line");
  private static final Name OTHER = new Name("other");
  private static final Name TRACE = new Name("trace");
  private static final Name ANSWER = new Name("answer");
  private static final Position P = new Position(0, 65, 0);
  private static final Position Q = new Position(20, 65, 0);
  @TempDir Path site;

  private static String fixture(String name) throws IOException {
    return Files.readString(FIXTURES.resolve("ends").resolve(name + ".ae"));
  }

  /// Keep the library's contact separate from site edits.
  private void lay(String design, String library) throws IOException {
    var subject = new QuerySite.Subject(FIXTURES, COMPONENT, "0.2.15", List.of("Entry"));
    var files = JSON.createObjectNode().putObject("files");
    files.put(
        "site.ae",
        Files.readString(FIXTURES.resolve("site/site.ae")).replace("fixture.near", COMPONENT));
    files.put("traces.ae", design);
    if (!library.isEmpty()) {
      files.put("library/contacts/library.json", "{\"uses\":[\"fixture.ends\"]}");
      files.put("library/contacts/alpha.ae", library);
    }
    var changes = JSON.createObjectNode();
    changes.set("files", files);
    QuerySite.base(subject).changed(changes).lay(site);
  }

  private WorkerProblem problem(String target) throws Exception {
    var checkpoint = WorkerListFixtures.checkpoint(site, QuerySite.inputs());
    var selection = WorkerSolve.select(checkpoint, COMPONENT, ANSWER, target);
    var problem = assertInstanceOf(WorkerSolve.Selection.Ready.class, selection).solve().problem();
    problem.captureStore(site, COMPONENT, Map.of());
    return problem;
  }

  private EditorResult editor() throws IOException {
    return new Engine(site).compileForEditor(QuerySite.inputs(), Map.of());
  }

  private SolveState state(String name) throws IOException {
    return SolveChanges.element(editor(), name).solved().get("answer");
  }

  private byte[] file(String name) throws IOException {
    return Files.readAllBytes(site.resolve("data/solved/" + name + ".answer"));
  }

  private static ObjectNode context(byte[] file) throws IOException {
    return (ObjectNode) JSON.readTree(file, 13, ByteBuffer.wrap(file).getInt(9));
  }

  private static List<String> names(List<Element> elements) {
    return elements.stream().map(element -> element.name().text()).toList();
  }

  @Test
  void exactEndsExcludeInteriorAndDifferentHeightsAndPreserveLibraryDigests() throws Exception {
    lay(fixture("primary"), fixture("alpha"));
    var problem = problem("wide");
    var contacts = problem.peersAtEnds(LINE);
    assertEquals(List.of("alpha", "beta", "east", "turn"), names(contacts));
    assertEquals(
        List.of("alpha", "beta", "cross", "east", "turn"),
        names(problem.peersNear(TRACE, List.of(new Box(P, Q)))));
    assertThrows(UnsupportedOperationException.class, contacts::clear);
    assertThrows(IllegalStateException.class, () -> contacts.getFirst().dataFile(ANSWER));
    var binding = Engine.guardedBinding(editor());
    var rows = JSON.readTree(problem.context(ANSWER)).path("peerEnds").get(1);
    var row = rows.get(0);
    assertEquals("wide", row.get(0).asString());
    assertTrue(row.get(3).isNull());
    for (var peer : row.get(4)) {
      var digest = binding.ownDigests().apply(peer.get(0).asString());
      assertEquals(HexFormat.of().formatHex(digest), peer.get(1).asString());
    }
    assertEquals(12, problem.peerComparisons());
  }

  @Test
  void omissionsDuplicatesAndInvalidViewsDoNotDisturbTheCanonicalRows() throws Exception {
    String design = fixture("sparse");
    lay(design, "");
    var first = problem("wide");
    var old = first.peersAtEnds(LINE).getFirst();
    assertTrue(first.peersAtEnds(OTHER).isEmpty());
    var second = problem("wide");
    assertTrue(second.peersAtEnds(OTHER).isEmpty());
    assertEquals(List.of("a", "b", "c"), names(second.peersAtEnds(LINE)));
    second.peersAtEnds(OTHER);
    second.peersAtEnds(LINE);
    assertThrows(NullPointerException.class, () -> second.peersAtEnds(null));
    assertThrows(NullPointerException.class, () -> second.peersAtEnds(null, LINE));
    assertThrows(NullPointerException.class, () -> second.peersAtEnds(old, null));
    assertThrows(IllegalArgumentException.class, () -> second.peersAtEnds(old, LINE));
    assertThrows(IllegalArgumentException.class, () -> second.peersAtEnds(second.element(), LINE));
    for (var member : List.of("missing", "width")) {
      assertThrows(IllegalArgumentException.class, () -> second.peersAtEnds(new Name(member)));
    }
    assertEquals(12, second.peerComparisons());
    assertArrayEquals(first.context(ANSWER), second.context(ANSWER));
    var rows = JSON.readTree(first.context(ANSWER)).path("peerEnds").get(1);
    assertEquals("line", rows.get(0).get(2).asString());
    assertEquals("other", rows.get(1).get(2).asString());
    for (var line : List.of("line = [[0,65,0]]", "line = []", "")) {
      Files.writeString(
          site.resolve("traces.ae"), design.replace("line = [[0,65,0],[20,65,0]]", line));
      var changed = problem("wide");
      assertEquals(
          line.contains("65") ? List.of("a", "b", "c") : List.of(),
          names(changed.peersAtEnds(LINE)));
      assertEquals(6, changed.peerComparisons());
    }
  }

  /// Run a standalone solve, validating the whole guarded review before committing it.
  private JsonNode offer(String target) throws IOException {
    var result = solve(site, target, "--component", COMPONENT, "--solver", "answer").getLast();
    assertEquals("finished", result.path("event").asString(), result::toString);
    return result.path("result");
  }

  private void accept(JsonNode result, boolean guarded) throws IOException {
    var copy = (ObjectNode) result.deepCopy();
    var changes = (ArrayNode) copy.path("edit").path("documentChanges");
    if (guarded) {
      guard(result);
      check(site, List.of(result), JSON.createObjectNode(), true);
      changes.remove(changes.size() - 1);
    } else {
      assertFalse(changes.get(changes.size() - 1).path("kind").asString().equals("solveGuard"));
    }
    StaleAcceptance.commit(List.of(new StaleAcceptance.Offer("fixture", copy)));
  }

  private String payload(String name) throws IOException {
    var bytes = SolvedData.read(file(name)).orElseThrow().payload();
    return new String(bytes, 32, bytes.length - 32, StandardCharsets.UTF_8);
  }

  /// Scan every written trace independently, using the fixture's axial terminal directions.
  private static String scan(EditorResult result, int x, int direction) {
    String selected = "";
    long best = 0;
    for (var peer : result.bound().orElseThrow().elements()) {
      if (!peer.kind().equals("trace") || peer.name().equals("wide")) continue;
      var line = ((JsonArray) peer.members().get("line").value()).elements();
      long width = ((JsonInteger) peer.members().get("width").value()).value();
      if (width >= 13 || width < best || (width == best && peer.name().compareTo(selected) >= 0))
        continue;
      for (var points : List.of(line, line.reversed())) {
        var at = ((JsonArray) points.getFirst()).elements();
        var next = ((JsonArray) points.get(1)).elements();
        if (((JsonInteger) at.getFirst()).value() == x
            && ((JsonInteger) at.get(1)).value() == 65
            && ((JsonInteger) at.getLast()).value() == 0
            && ((JsonInteger) next.getLast()).value() == 0
            && (((JsonInteger) next.getFirst()).value() - x) * direction < 0) {
          best = width;
          selected = peer.name();
        }
      }
    }
    return selected;
  }

  @Test
  void freshSolvesFollowWidthAndDirectionButAnUnmatchedWidthChangeStaysCurrent() throws Exception {
    var design = fixture("primary");
    lay(design, fixture("alpha"));
    var wider = design.replace("[-20,65,0]] width = 7", "[-20,65,0]] width = 9");
    var turned = wider.replace("[-20,65,0]] width = 9", "[0,65,20]] width = 9");
    for (var text : List.of(design, wider, turned)) {
      Files.writeString(site.resolve("traces.ae"), text);
      if (!text.equals(design)) assertEquals(SolveState.STALE, state("wide"));
      accept(offer("wide"), false);
      var result = editor();
      assertEquals(scan(result, 0, 1) + "," + scan(result, 20, -1), payload("wide"));
      assertEquals(text.equals(wider) ? "beta,east" : "alpha,east", payload("wide"));
      assertEquals(SolveState.CURRENT, state("wide"));
    }
    Files.writeString(
        site.resolve("traces.ae"),
        turned.replace("[-20,66,0]] width = 7", "[-20,66,0]] width = 9"));
    assertEquals(SolveState.CURRENT, state("wide"));
    var original = file("wide");
    for (var alpha :
        List.of(
            fixture("alpha").replace("plain", "dark"),
            fixture("alpha").replace("alpha", "alfa"),
            "")) {
      lay(turned, alpha);
      Files.createDirectories(site.resolve("data/solved"));
      Files.write(site.resolve("data/solved/wide.answer"), original);
      assertEquals(SolveState.STALE, state("wide"));
    }
  }

  @Test
  void farEndArrivalsAndDeparturesKeepBothSpatialParentsAndTheExactProjection() throws Exception {
    lay(fixture("follower"), "");
    accept(offer("f"), false);
    assertEquals("", payload("f"));
    var other = site.resolve("other.ae");
    Files.writeString(other, fixture("continuation"));
    assertEquals(SolveState.STALE, state("f"));
    accept(offer("f"), false);
    assertEquals("c", payload("f"));
    var context = context(file("f"));
    var ends = context.path("peerEnds").get(1);
    assertEquals(2, ends.get(0).get(3).size());
    var origin = JSON.readTree("[\"peerEnds\",\"fixture.ends\",\"trace\",[\"b\",\"line\"]]");
    assertEquals(origin, ends.get(1).get(3).get(0));
    assertEquals(origin, context.path("links").get(1).get(0).get(2));
    var replay =
        SolvedData.read(file("f")).orElseThrow().replayPeers(Engine.guardedBinding(editor()), "f");
    assertTrue(replay.matches());
    assertEquals(6, replay.comparisons());
    var changed = context.deepCopy();
    ((ArrayNode) changed.path("peersNear").get(1)).remove(0);
    assertTrue(
        SolvedData.read(Engine.solvedEnvelope(JSON.writeValueAsBytes(changed), new byte[0]))
            .isEmpty());
    Files.delete(other);
    assertEquals(SolveState.STALE, state("f"));
    accept(offer("f"), false);
    Files.writeString(
        other, fixture("continuation").replace("[20,65,0],[40,65,0]", "[-20,65,0],[0,65,0]"));
    assertEquals(SolveState.STALE, state("f"));
  }

  @Test
  void movingFollowerUsesOnlyTheEditedDirectEndsAndGuardsAnEmptyFarAnswer() throws Exception {
    for (var continuation : List.of("", fixture("continuation"))) {
      lay(fixture("follower").replace("mode = far", "mode = move"), "");
      var other = site.resolve("other.ae");
      Files.writeString(other, continuation);
      var result = offer("f");
      guard(result);
      check(site, List.of(result), JSON.createObjectNode(), true);
      var stripped = (ObjectNode) result.deepCopy();
      var changes = (ArrayNode) stripped.path("edit").path("documentChanges");
      changes.remove(changes.size() - 1);
      check(site, List.of(stripped), JSON.createObjectNode(), false);
      Files.writeString(other, continuation.isEmpty() ? fixture("continuation") : "");
      check(site, List.of(result), JSON.createObjectNode(), false);
      assertFalse(Files.exists(site.resolve("data/solved/f.answer")));
      Files.writeString(other, continuation);
      accept(result, true);
      assertEquals(continuation.isEmpty() ? "/b" : "c/b", payload("f"));
      assertEquals(SolveState.CURRENT, state("f"));
      var fields = context(file("f"));
      assertEquals(
          fields.path("peerEnds").get(1).get(0).get(4),
          fields.path("proposed").path("peerEnds").get(1).get(0).get(4));
      if (continuation.isEmpty()) {
        Files.writeString(other, fixture("continuation"));
        assertEquals(SolveState.STALE, state("f"));
      }
    }
    lay(fixture("follower").replace("mode = far", "mode = both"), "");
    var result = solve(site, "f", "--component", COMPONENT, "--solver", "answer").getLast();
    assertEquals("refused", result.path("event").asString(), result::toString);
  }

  @Test
  void aFollowerDropsItsOldJoinAndRechecksThePreviouslyEmptyEditedEnd() throws Exception {
    var design =
        fixture("follower").replace("mode = far", "mode = move")
            + "trace old { line = [[0,65,-20],[0,65,-30]] width = 7 mode = idle }\n";
    lay(design, "");
    assertEquals(List.of("old"), names(problem("f").peersAtEnds(LINE)));
    var result = offer("f");
    guard(result);
    check(site, List.of(result), JSON.createObjectNode(), true);
    var other = site.resolve("other.ae");
    var added = "trace south { line = [[0,65,20],[0,65,30]] width = 7 mode = idle }\n";
    Files.writeString(other, added);
    check(site, List.of(result), JSON.createObjectNode(), false);
    Files.delete(other);
    accept(result, true);
    assertEquals("/b", payload("f"));
    assertEquals(SolveState.CURRENT, state("f"));
    Files.writeString(other, added);
    assertEquals(SolveState.STALE, state("f"));
    accept(offer("f"), true);
    assertEquals("/b,south", payload("f"));
    assertEquals(SolveState.CURRENT, state("f"));
  }

  @Test
  void originalAndEditedPeersCannotAuthorizeEachOther() throws Exception {
    lay(fixture("follower"), "");
    var problem = problem("f");
    var view =
        problem.proposed(new DesignEdit.Members(List.of(new Edit(LINE, "[[0,65,0],[0,65,20]]"))));
    var original = problem.peersNear(TRACE, List.of(new Box(P, P))).getFirst();
    var edited = view.peersAtEnds(LINE).getFirst();
    assertThrows(IllegalArgumentException.class, () -> view.peersAtEnds(original, LINE));
    assertThrows(IllegalArgumentException.class, () -> problem.peersAtEnds(edited, LINE));
    assertThrows(IllegalArgumentException.class, () -> view.peersAtEnds(view.element(), LINE));
    var target = view.peersNear(edited, TRACE).getFirst();
    assertThrows(IllegalArgumentException.class, () -> view.peersAtEnds(target, LINE));
    assertTrue(view.peersAtEnds(edited, LINE).isEmpty());
  }
}
