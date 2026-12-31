package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.plan.element.SolvedData;
import org.assemblyengine.extension.api.Name;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// Run the nearby fixture through the command, accept complete reviews and compare both layers of
/// every solved file, including those of elements which should never have started a job.
class NearbyLifecycleConformanceTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  @TempDir Path site;

  /// A solve that keeps its payload can still change its context and complete file.
  private record Counts(int starts, int samePayload, int sameFile, int changedContext) {}

  /// Read the raw files in name order, independently of the command's review.
  private Map<String, byte[]> saved() throws IOException {
    var files = new LinkedHashMap<String, byte[]>();
    var directory = site.resolve("bay/data/solved");
    if (!Files.exists(directory)) return files;
    try (var paths = Files.list(directory)) {
      for (var path : paths.sorted().toList()) {
        var name = path.getFileName().toString().replace(".answer", "");
        files.put(name, Files.readAllBytes(path));
      }
    }
    return files;
  }

  private static byte[] context(byte[] file) {
    return Arrays.copyOfRange(file, 13, 13 + ByteBuffer.wrap(file).getInt(9));
  }

  private static byte[] payload(byte[] file) {
    return SolvedData.read(file).orElseThrow().payload();
  }

  /// Read events from the standard command line, with the same captured inputs as the peer cases.
  private List<JsonNode> events(String... words) throws IOException {
    var args = new ArrayList<>(List.of("--json"));
    args.addAll(List.of(words));
    var run = CaseFiles.run(QuerySite.worldCommand(args.toArray(String[]::new)), site);
    assertEquals(words[0].equals("plan") ? 1 : 0, run.status(), run::printed);
    return run.out().lines().map(JSON::readTree).toList();
  }

  /// Separate the set of actual starts from the review and check both before accepting it.
  private Counts settle(Set<String> expected) throws IOException {
    var before = saved();
    var events = events("solve", "--stale");
    var started =
        events.stream()
            .filter(event -> event.path("event").asString().equals("job"))
            .map(event -> SolveStaleConformanceTest.local(event.path("element").asString()))
            .toList();
    assertEquals(expected, new TreeSet<>(started));
    assertEquals(expected.size(), started.size());
    var offers = new ArrayList<StaleAcceptance.Offer>();
    for (var result : events.getLast().path("review")) {
      offers.add(WorldSolverFixture.offer(result));
    }
    assertEquals(started.size(), offers.size(), events.getLast()::toString);
    if (!offers.isEmpty()) {
      var review = StaleAcceptance.WorldReview.read(site, offers);
      assertEquals(Optional.empty(), review.check());
      review.commit();
    }
    var after = saved();
    int samePayload = 0;
    int sameFile = 0;
    int changedContext = 0;
    for (var name : before.keySet()) {
      var old = before.get(name);
      var file = after.get(name);
      if (!expected.contains(name)) {
        assertArrayEquals(old, file, name);
        continue;
      }
      if (Arrays.equals(old, file)) sameFile++;
      if (Arrays.equals(payload(old), payload(file))) samePayload++;
      if (!Arrays.equals(context(old), context(file))) changedContext++;
    }
    return new Counts(started.size(), samePayload, sameFile, changedContext);
  }

  /// AE5007 is the expected empty lowering warning. Every other finding must be a stale trace.
  private Set<String> pending() throws IOException {
    var names = new TreeSet<String>();
    for (var finding : events("plan").getLast().path("findings")) {
      if (finding.path("code").asString().equals("AE5007")) continue;
      assertEquals("AE3005", finding.path("code").asString(), finding::toString);
      assertEquals("stale", finding.path("cause").asString(), finding::toString);
      names.add(SolveStaleConformanceTest.local(finding.path("name").asString()));
    }
    return names;
  }

  private void lay(String input) throws IOException {
    QuerySite.base(QuerySite.NEAR).layWorld(site);
    edit(input);
  }

  private void edit(String input) throws IOException {
    Files.writeString(site.resolve("bay/traces.ae"), input);
  }

  /// The fixture saves the own digest before the ordered list of matching names.
  private String answer(String name) throws IOException {
    var file = Files.readAllBytes(site.resolve("bay/data/solved/" + name + ".answer"));
    return text(file);
  }

  private static String text(byte[] file) {
    var bytes = payload(file);
    return new String(bytes, 32, bytes.length - 32, StandardCharsets.UTF_8);
  }

  private static String trace(String kind, String name, int x, int end, int width, String extra) {
    return "%s %s { at = { min = [%d, 0, 0] max = [%d, 0, 0] } width = %d %s }\n"
        .formatted(kind, name, x, end, width, extra);
  }

  private static String row(String kind, boolean changed) {
    var text = new StringBuilder();
    for (int i = 0; i < 200; i++) {
      boolean edit = changed && i == 100;
      int width = edit && kind.equals("trace") ? 10 : 2;
      String extra = edit && kind.equals("fixed") ? "note = 1" : "";
      text.append(trace(kind, "p" + i, 4 * i, 4 * i, width, extra));
    }
    return text.toString();
  }

  @Test
  void aChangedReachAndAnUnrelatedMemberGiveDifferentStaleSets() throws IOException {
    var all = new TreeSet<String>();
    for (int i = 0; i < 200; i++) all.add("p" + i);
    for (String kind : List.of("trace", "fixed")) {
      lay(row(kind, false));
      assertEquals(200, settle(all).starts());
      int rows = 0;
      for (var name : all) {
        var answer = answer(name);
        if (!answer.isEmpty()) rows += answer.split(",").length;
      }
      assertEquals(398, rows);
      edit(row(kind, true));
      var expected =
          kind.equals("trace")
              ? Set.of("p97", "p98", "p99", "p100", "p101", "p102", "p103")
              : Set.of("p99", "p100", "p101");
      assertEquals(expected, pending());
      assertEquals(
          new Counts(expected.size(), 2, 0, kind.equals("trace") ? 7 : 2), settle(expected));
      assertEquals(new Counts(0, 0, 0, 0), settle(Set.of()));
    }
  }

  private static String four(String kind, int far) {
    String style = "style = common";
    return "style common {}\n"
        + trace(kind, "west", 0, 4, 0, style)
        + trace(kind, "lane", 4, 8, 0, style)
        + trace(kind, "far", far, far + 4, 0, style)
        + trace(kind, "island", 60, 64, 0, style);
  }

  @Test
  void aCoveredReferenceLeavesAnIsolatedMoveLocal() throws IOException {
    var all = Set.of("west", "lane", "far", "island");
    for (String kind : List.of("covered", "uncovered")) {
      lay(four(kind, 30));
      settle(all);
      boolean broad = kind.equals("uncovered");
      assertEquals(broad ? "far,island,lane" : "lane", answer("west"));
      assertEquals(broad ? "island,lane,west" : "", answer("far"));
      edit(four(kind, 34));
      var affected = broad ? all : Set.of("far");
      assertEquals(affected, pending());
      assertEquals(broad ? new Counts(4, 3, 0, 4) : new Counts(1, 0, 0, 1), settle(affected));
      settle(Set.of());
    }
  }

  @Test
  void aFarArrivalAndItsDepartureBothChangeTheOriginalAnswer() throws IOException {
    var both = Set.of("a", "b");
    var first = trace("shape", "a", 0, 4, 0, "");
    var away = first + trace("shape", "b", 20, 24, 0, "");
    lay(away);
    settle(both);
    assertEquals("", answer("a"));
    edit(first + trace("shape", "b", 4, 8, 0, ""));
    assertEquals(both, pending());
    settle(both);
    assertEquals("b:0", answer("a"));
    edit(away);
    assertEquals(both, pending());
    settle(both);
    assertEquals("", answer("a"));
    settle(Set.of());
  }

  private static String taper(int width) {
    return """
    deck a { at = { min = [70, 64, -9] max = [70, 64, 9] } width = 3 }
    deck b { at = { min = [0, 64, 0] max = [100, 64, 0] } width = 9 }
    deck c { at = { min = [100, 64, 0] max = [140, 64, 0] } width = %d }
    """
        .formatted(width);
  }

  private static String shape(String kind, int width) {
    return trace(kind, "a", 0, 4, 7, "")
        + trace(kind, "b", 4, 8, 7, "")
        + trace(kind, "c", 8, 12, width, "");
  }

  /// Compare two fresh calculations against the same accepted files. The reference uses the
  /// unrestricted peers and intersects raw intervals without using any nearby query.
  private void compare(String kind, String expected, long reference) throws Exception {
    var before = saved();
    var fresh = events("solve", "a", "--component", "fixture.near", "--solver", kind).getLast();
    var path = fresh.path("result").path("edit").path("documentChanges").path(0).path("oldUri");
    assertEquals(expected, text(Files.readAllBytes(Path.of(URI.create(path.asString())))));
    var checkpoint = WorkerListFixtures.checkpoint(site, QuerySite.inputs());
    var selected = WorkerSolve.select(checkpoint, "fixture.near", new Name(kind), "bay.a");
    var problem =
        Assertions.assertInstanceOf(WorkerSolve.Selection.Ready.class, selected).solve().problem();
    var peers = problem.peers(new Name(kind));
    var at = new Name("at");
    var width = new Name("width");
    var middle = peers.stream().filter(p -> p.box(at).min().x() == 4).findFirst().orElseThrow();
    long result = Math.min(problem.element().integer(width), middle.integer(width));
    for (var peer : peers) {
      var box = peer.box(at);
      if (box.min().x() <= middle.box(at).max().x() && box.max().x() >= middle.box(at).min().x()) {
        result = Math.min(result, peer.integer(width));
      }
    }
    assertEquals(reference, result);
    var after = saved();
    assertEquals(before.keySet(), after.keySet());
    before.forEach((name, bytes) -> assertArrayEquals(bytes, after.get(name), name));
  }

  @Test
  void aMissingObservationAndAMissingQuestionFailDifferentFreshComparisons() throws Exception {
    for (var kind : List.of("shape", "faulty")) {
      lay(shape(kind, 7));
      settle(Set.of("a", "b", "c"));
      assertEquals("b:7", answer("a"));
      compare(kind, "b:7", 7);
      edit(shape(kind, 5));
      if (kind.equals("faulty")) {
        assertEquals(Set.of("b", "c"), pending());
        compare(kind, "b:7", 5);
        continue;
      }
      assertEquals(Set.of("a", "b", "c"), pending());
      compare(kind, "b:5", 5);
      var file = saved().get("a");
      var fields = (tools.jackson.databind.node.ObjectNode) JSON.readTree(context(file));
      fields.remove("peerNeighborhoods");
      Files.write(
          site.resolve("bay/data/solved/a.answer"),
          Engine.solvedEnvelope(JSON.writeValueAsBytes(fields), payload(file)));
      WorldSolverFixture.bind(site, "a", "answer");
      assertEquals(Set.of("b", "c"), pending());
      assertEquals("b:7", answer("a"));
      compare(kind, "b:5", 5);
    }
  }

  @Test
  void onlyTheSecondNeighborhoodSeesTheChangedTaper() throws IOException {
    var all = Set.of("a", "b", "c");
    lay(taper(3));
    settle(all);
    assertEquals("b:2", answer("a"));
    var original = JSON.readTree(context(saved().get("a")));
    edit(taper(5));
    assertEquals(all, pending());
    settle(all);
    assertEquals("b:3", answer("a"));
    var moved = JSON.readTree(context(saved().get("a")));
    assertEquals(original.path("peersNear"), moved.path("peersNear"));
    assertNotEquals(original.path("peerNeighborhoods"), moved.path("peerNeighborhoods"));
    settle(Set.of());
  }
}
