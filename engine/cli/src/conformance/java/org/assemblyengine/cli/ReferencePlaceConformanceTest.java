package org.assemblyengine.cli;

import static org.assemblyengine.cli.SolveGuardConformanceTest.check;
import static org.assemblyengine.cli.SolveGuardConformanceTest.solve;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.assemblyengine.authoring.SolveJob;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.plan.element.SolvedData;
import org.assemblyengine.extension.api.Name;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/// Compare actual starts and accepted bytes against a full scan and fresh jobs on the same site.
class ReferencePlaceConformanceTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final List<String> READERS = List.of("a", "b", "c");
  @TempDir Path root;

  /// Install a packaged component with a known contact and an ordinary broad control.
  private Path site(String name, String design) throws IOException {
    var site = Files.createDirectory(root.resolve(name));
    terrain(site);
    var jar = LinkSite.install(site, "test.places", "", "Entry", List.of("Entry", "Alternate"));
    var span = "span right { line = [[0,0,0],[70,0,0]] }\n";
    var library =
        QuerySite.libraryIn(
            site.resolve(".ae-world"),
            new java.util.TreeMap<>(
                Map.of(
                    "library.json",
                        "{\"uses\":[\"test.places\"]}"
                            .getBytes(java.nio.charset.StandardCharsets.UTF_8),
                    "span.ae", span.getBytes(java.nio.charset.StandardCharsets.UTF_8))));
    Files.writeString(
        site.resolve("world.lock"),
        "{\"components\":{\"test.places\":\""
            + jar.text()
            + "\"},\"libraries\":{\"test.spans\":\""
            + library.text()
            + "\"}}");
    Files.writeString(
        site.resolve("bay/assembly.ae"),
        """
        assembly bay {
          dimension = "minecraft:overworld"
          bounds = { min = [-32, -8, -32] max = [150, 80, 32] }
        }
        """);
    Files.writeString(site.resolve("bay/lines.ae"), design);
    style(site, 9);
    return site;
  }

  private static void style(Path site, int pad) throws IOException {
    Files.writeString(site.resolve("bay/style.ae"), "style t { pad = " + pad + " }\n");
  }

  /// Give every synthetic probe known air, including the far contact and elevated fitting.
  private static void terrain(Path site) throws IOException {
    var store = PendingSolveSite.installWorld(site, "\"test.places\"");
    var original = LinkSite.inputs(site).snapshot().orElseThrow().digits();
    var directory = store.resolve("snapshots");
    Files.delete(directory.resolve(original + ".json"));
    var chunks = new ArrayList<String>();
    for (int z = -1; z <= 1; z++) {
      for (int x = -1; x <= 7; x++) {
        chunks.add(
            ("{\"chunk\":[%d,%d],\"palette\":[{\"block\":\"minecraft:air\",\"properties\":{}}],"
                    + "\"runs\":[0,8192],\"status\":\"ok\"}")
                .formatted(x, z));
      }
    }
    var text =
        "{\"box\":{\"count_x\":9,\"count_z\":3,\"cx\":-1,\"cz\":-1},\"chunks\":["
            + String.join(",", chunks)
            + "],\"dimension\":\"minecraft:overworld\",\"height\":32,\"min_y\":0,\"tick\":1200}";
    var bytes = text.getBytes(java.nio.charset.StandardCharsets.UTF_8);
    var name = org.assemblyengine.canonical.json.Fingerprint.of(bytes).digits();
    Files.write(directory.resolve(name + ".json"), bytes);
  }

  private static String reader(String name, int x, int y, int z, String mode) {
    var point = "[%d,%d,%d]".formatted(x, y, z);
    return "reader %s { at = { min = %s max = %s } mode = %s }\n"
        .formatted(name, point, point, mode);
  }

  /// The full scan uses the written intersection [0,70], independently of the place rectangle.
  private static String contact(String kind, String mode, String extra) {
    return """
    span left { line = [[0,0,0],[70,0,0]] }
    %s j { at = { min = [0,0,0] max = [0,0,0] } first = left second = right style = t %s }
    """
            .formatted(kind, extra)
        + reader("a", 70, 0, 0, mode)
        + reader("b", 80, 0, 0, mode)
        + reader("c", 120, 0, 0, mode);
  }

  private static byte[] saved(Path site, String name) throws IOException {
    return Files.readAllBytes(site.resolve("bay/data/solved/" + name + ".answer"));
  }

  private static ObjectNode context(byte[] bytes) throws IOException {
    return (ObjectNode) JSON.readTree(bytes, 13, ByteBuffer.wrap(bytes).getInt(9));
  }

  /// An independent full scan of the written design. Enumerate every common station, including the
  /// second span from the library, and check both the saved answers and the planned cells.
  private static void scan(Path site, String kind) throws IOException {
    var compile =
        WorldSolverFixture.jobs(site).engine().compileForEditor(LinkSite.inputs(site), Map.of());
    var elements = compile.bound().orElseThrow().elements();
    var readerCells = new java.util.LinkedHashMap<String, List<EditorResult.Cell>>();
    for (var reader : elements) {
      if (!reader.kind().equals("reader")) continue;
      var point = written(reader, "at").path("min");
      long x = point.get(0).asLong();
      var hits = new ArrayList<String>();
      for (var joint : elements) {
        if (joint.kind().equals(kind) && touches(elements, joint, x))
          hits.add(SolveStaleConformanceTest.local(joint.name()));
      }
      var name = SolveStaleConformanceTest.local(reader.name());
      var file = saved(site, name);
      var answer = context(file).path("peersNear").get(1).get(0).get(2);
      var expected = kind.equals("broad") ? List.of("j") : hits;
      assertEquals(expected, answer.valueStream().map(pair -> pair.get(0).asString()).toList());
      assertArrayEquals(
          new byte[] {(byte) (hits.isEmpty() ? 0 : 1)},
          SolvedData.read(file).orElseThrow().payload());
      var cells = reader.cells().orElseThrow();
      readerCells.put(reader.name(), cells);
      assertEquals(hits.isEmpty() ? 0 : 1, cells.size());
      if (!hits.isEmpty()) {
        assertEquals(x, cells.getFirst().x());
        assertEquals(0, cells.getFirst().y());
        assertEquals(0, cells.getFirst().z());
        assertEquals("minecraft:stone", cells.getFirst().block().orElseThrow());
      }
      WorldSolverFixture.accept(site, fresh(site, name, !hits.isEmpty()));
    }
    var after =
        WorldSolverFixture.jobs(site).engine().compileForEditor(LinkSite.inputs(site), Map.of());
    assertEquals(compile.findings(), after.findings());
    for (var element : after.bound().orElseThrow().elements()) {
      if (element.kind().equals("reader"))
        assertEquals(readerCells.get(element.name()), element.cells().orElseThrow());
    }
  }

  /// Use only the written values, without access to the registration or nearby selection.
  private static JsonNode written(EditorResult.Element element, String member) {
    return JSON.readTree(CanonicalJson.write(element.members().get(member).value()));
  }

  /// A station contributes when both lines contain it and the reader is within the style's pad.
  private static boolean touches(
      List<EditorResult.Element> elements, EditorResult.Element joint, long x) {
    var a = written(named(elements, written(joint, "first").asString()), "line");
    var b = written(named(elements, written(joint, "second").asString()), "line");
    var pad = written(named(elements, written(joint, "style").asString()), "pad").asLong();
    for (long station = a.get(0).get(0).asLong(); station <= a.get(1).get(0).asLong(); station++) {
      if (station >= b.get(0).get(0).asLong()
          && station <= b.get(1).get(0).asLong()
          && Math.abs(x - station) <= pad) return true;
    }
    return false;
  }

  private static EditorResult.Element named(List<EditorResult.Element> elements, String name) {
    return elements.stream().filter(e -> e.name().equals("bay." + name)).findFirst().orElseThrow();
  }

  /// Use jobs, including any retries, to count starts. Check the exact offers before accepting.
  private static List<JsonNode> preview(Path site, Set<String> expected) throws IOException {
    var events = solve(site, "--stale");
    var jobs =
        events.stream()
            .filter(event -> event.path("event").asString().equals("job"))
            .map(event -> SolveStaleConformanceTest.local(event.path("element").asString()))
            .toList();
    assertEquals(expected, new TreeSet<>(jobs), events::toString);
    assertEquals(expected.size(), jobs.size());
    var review = events.getLast().path("review").valueStream().toList();
    assertEquals(expected.size(), review.size(), events::toString);
    if (!review.isEmpty() && review.getFirst().toString().contains("solveGuard")) {
      check(site, review, JSON.createObjectNode(), true);
    }
    return review;
  }

  private static void accept(Path site, List<JsonNode> review) throws IOException {
    if (review.isEmpty()) return;
    var offers = review.stream().map(WorldSolverFixture::offer).toList();
    StaleAcceptance.WorldReview.read(site, offers).commit();
  }

  /// Count the actual worker comparisons for one pass without changing the accepted files.
  private static long capture(Path site, Set<String> readers) throws Exception {
    var checkpoint = WorkerListFixtures.checkpoint(site, LinkSite.inputs(site));
    long comparisons = 0;
    for (var name : readers) {
      var prepared =
          WorkerSolve.prepare(checkpoint, "bay." + name, new Name("answer")).orElseThrow();
      new SolveJob(prepared.catalog(), (_, _) -> {})
          .run(prepared.solver(), prepared.problem(), new Name(name), List.of());
      comparisons += prepared.problem().peerComparisons();
    }
    return comparisons;
  }

  /// Replay each initial file exactly once on the current binding, including skipped readers.
  private static long replay(Path site, Set<String> stale) throws IOException {
    var compile =
        WorldSolverFixture.jobs(site).engine().compileForEditor(LinkSite.inputs(site), Map.of());
    var binding = WorkerBinding.localBinding(Engine.guardedBinding(compile), "bay.a");
    long comparisons = 0;
    for (var name : READERS) {
      var replay = SolvedData.read(saved(site, name)).orElseThrow().replayPeers(binding, name);
      assertEquals(!stale.contains(name), replay.matches(), name);
      comparisons += replay.comparisons();
    }
    return comparisons;
  }

  /// An independent solve must reproduce the entire accepted file, even for a skipped reader.
  private static JsonNode fresh(Path site, String name, boolean expected) throws IOException {
    var bytes = saved(site, name);
    assertArrayEquals(
        new byte[] {(byte) (expected ? 1 : 0)}, SolvedData.read(bytes).orElseThrow().payload());
    var last = solve(site, name, "--component", "test.places", "--solver", "answer").getLast();
    assertEquals("finished", last.path("event").asString(), last::toString);
    assertTrue(
        last.path("result").path("edit").path("documentChanges").size() >= 2, last::toString);
    var change = last.path("result").path("edit").path("documentChanges").get(0);
    assertArrayEquals(
        bytes, Files.readAllBytes(Path.of(URI.create(change.path("oldUri").asString()))), name);
    assertArrayEquals(bytes, saved(site, name));
    var move = last.path("result").path("edit").path("documentChanges").get(1).path("files").get(0);
    var store =
        Files.readAllBytes(site.resolve("bay/data/stores/test.places/" + name + "/contact"));
    assertArrayEquals(SolvedData.read(bytes).orElseThrow().payload(), store);
    assertArrayEquals(
        store, Files.readAllBytes(Path.of(URI.create(move.path("oldUri").asString()))));
    return last.path("result");
  }

  @Test
  void anExcludedCandidatesCalculationCannotLeaveStateForTheSolverOrAnotherCalculation()
      throws IOException {
    var site = site("isolation", contact("joint", "cache", ""));
    accept(site, preview(site, Set.copyOf(READERS)));
    var first = saved(site, "c");
    assertTrue(context(first).path("peersNear").get(1).get(0).get(2).isEmpty());
    fresh(site, "c", false);
    style(site, 10);
    accept(site, preview(site, Set.of("a", "b")));
    assertArrayEquals(first, saved(site, "c"));
    fresh(site, "c", false);
    preview(site, Set.of());
  }

  @Test
  void aTypeEditChangesOnlyTheContactAndItsReaders() throws Exception {
    verifyContact("joint", "normal");
    verifyContact("broad", "wide");
  }

  @Test
  void projectingOnlyThePadLeavesAnUnobservedStyleNoteCurrent() throws Exception {
    verifyContact("joint", "project");
    verifyContact("broad", "wide_project");
  }

  /// A projected pad adds no peer lookup. The by-name control additionally observes the entire
  /// style digest, so a note edit refreshes every reader that used it.
  private void verifyContact(String kind, String mode) throws Exception {
    boolean broad = kind.equals("broad");
    boolean projected = mode.endsWith("project");
    var site = site(kind, contact(kind, mode, ""));
    var all = Set.copyOf(READERS);
    int initial = projected ? 3 : broad ? 6 : 4;
    assertEquals(initial, capture(site, all));
    accept(site, preview(site, all));
    assertEquals(initial, replay(site, Set.of()));
    var before = new java.util.LinkedHashMap<String, byte[]>();
    scan(site, kind);
    for (var name : READERS) {
      before.put(name, saved(site, name));
    }
    var empty = context(before.get("b"));
    assertEquals(!projected, context(before.get("a")).has("peerByName"));
    assertEquals(!broad, empty.has("referencePlaces"));
    if (!broad) {
      assertEquals(
          JSON.readTree("[1,[[\"joint\",[[[80,0,0],[80,0,0]]]]],[]]"),
          empty.path("referencePlaces"));
      assertTrue(empty.path("peersNear").get(1).get(0).get(2).isEmpty());
    }
    style(site, 10);
    var starts = broad ? all : Set.of("a", "b");
    var spatial = broad ? Set.<String>of() : Set.of("b");
    assertEquals(initial, replay(site, projected ? spatial : starts));
    assertEquals(projected ? starts.size() : broad ? 6 : 4, capture(site, starts));
    accept(site, preview(site, starts));
    scan(site, kind);
    for (var name : READERS) {
      var current = saved(site, name);
      assertEquals(!starts.contains(name), Arrays.equals(before.get(name), current));
      assertEquals(
          !name.equals("b"),
          Arrays.equals(
              SolvedData.read(before.get(name)).orElseThrow().payload(),
              SolvedData.read(current).orElseThrow().payload()));
    }
    preview(site, Set.of());
    Files.writeString(site.resolve("bay/style.ae"), "style t { pad = 10 note = 2 }\n");
    accept(site, preview(site, projected ? Set.of() : starts));
    scan(site, kind);
    style(site, 9);
    accept(site, preview(site, starts));
    for (var name : READERS) assertArrayEquals(before.get(name), saved(site, name));
    preview(site, Set.of());
  }

  @Test
  void omittedAndRecordReferencesReadTheSameInheritedPad() throws IOException {
    for (var mode : List.of("normal", "layers")) {
      var design =
          mode.equals("normal")
              ? contact("joint", mode, "").replace("style = t", "")
              : contact("layered", mode, "").replace("style = t", "layers = [{ style = t }]");
      var site = site(mode, design);
      Files.writeString(site.resolve("bay/style.ae"), "style t {}\n");
      var all = Set.copyOf(READERS);
      accept(site, preview(site, all));
      var context = context(saved(site, "a"));
      assertEquals(mode.equals("normal"), context.has("memberDefaults"));
      assertEquals(
          JSON.readTree(
              "[[[\"t\",\"pad\"],\"INTEGER\",[\"test.places\",\"limits\",\"extent\"],9]]"),
          context.path("inheritance"));
      assertEquals(
          JSON.readTree("[[\"test.places\",\"extent\",9]]"), context.path("settingDefaults"));
      var excluded = context(saved(site, "c"));
      assertFalse(excluded.has("peerByName"));
      assertFalse(excluded.has("inheritance"));
      assertFalse(excluded.has("memberDefaults"));
      Files.writeString(site.resolve("bay/limits.ae"), "settings limits { extent = 10 }\n");
      accept(site, preview(site, all));
      assertFalse(context(saved(site, "a")).has("settingDefaults"));
      fresh(site, "b", true);
      fresh(site, "c", false);
      preview(site, Set.of());
    }
  }

  @Test
  void theCornerOuterMarkAndTallFittingStayInsideTheBound() throws IOException {
    var design =
        contact("joint", "normal", "details = 1")
            + reader("corner", -10, 0, 10, "normal")
            + reader("mark", 70, 0, -10, "normal")
            + reader("fitting", 70, 20, 0, "normal");
    var site = site("details", design);
    var features = Set.of("corner", "mark", "fitting");
    accept(site, preview(site, Set.of("a", "b", "c", "corner", "mark", "fitting")));
    for (var name : features) fresh(site, name, false);
    style(site, 10);
    accept(site, preview(site, Set.of("a", "b", "corner", "mark", "fitting")));
    for (var name : features) fresh(site, name, true);
    fresh(site, "c", false);
    preview(site, Set.of());
  }

  @Test
  void separateQuestionsOnAnEditedTargetKeepSeparateEvidence() throws IOException {
    var site =
        site("both", contact("joint", "both", "").replace("mode = both", "mode = both note = 0"));
    var last = solve(site, "a", "--component", "test.places", "--solver", "answer").getLast();
    var result = last.path("result");
    check(site, List.of(result), JSON.createObjectNode(), true);
    accept(site, List.of(result));
    var fields = context(saved(site, "a"));
    assertEquals(fields.path("referencePlaces"), fields.path("proposed").path("referencePlaces"));
    var binding =
        Engine.guardedBinding(
            WorldSolverFixture.jobs(site)
                .engine()
                .compileForEditor(LinkSite.inputs(site), Map.of()));
    var replay =
        SolvedData.read(saved(site, "a"))
            .orElseThrow()
            .replayPeers(WorkerBinding.localBinding(binding, "bay.a"), "a");
    assertTrue(replay.matches());
    assertEquals(3, replay.comparisons());
    Files.writeString(
        site.resolve("bay/lines.ae"),
        contact("joint", "conflict", "").replace("mode = conflict", "mode = conflict note = 0"));
    var failed = solve(site, "a", "--component", "test.places", "--solver", "answer").getLast();
    assertEquals("refused", failed.path("event").asString(), failed::toString);
    assertTrue(failed.path("result").path("edit").isNull(), failed::toString);
    assertTrue(
        failed.path("result").path("report").path("summary").asString().contains("stale"),
        failed::toString);
  }

  @Test
  void theImplicitHostIsInTheCapturedPartShape() throws Exception {
    var site = site("host", contact("joint", "normal", ""));
    var checkpoint = WorkerListFixtures.checkpoint(site, LinkSite.inputs(site));
    var metadata = org.assemblyengine.serve.ToolBinding.read(checkpoint).metadata().orElseThrow();
    var fitting =
        metadata.kinds().stream()
            .filter(kind -> kind.name().equals("fitting"))
            .findFirst()
            .orElseThrow();
    assertEquals("ELEMENT", fitting.members().get("on"));
    assertEquals("SLOT", fitting.members().get("slot"));
    var framed =
        metadata.kinds().stream()
            .filter(kind -> kind.name().equals("framed"))
            .findFirst()
            .orElseThrow();
    var on = framed.referencePlace().orElseThrow().inputs().getFirst().children().getFirst();
    assertEquals("on", on.name());
    assertEquals("line", on.children().getFirst().name());
    assertTrue(WorkerSolve.validate(checkpoint).isPresent());
  }

  @Test
  void changingOnlyTheRegisteredMemberDefaultRefreshesTheActualReaders() throws IOException {
    var design =
        contact("scaled", "scale", "").replace("at = { min = [0,0,0] max = [0,0,0] } ", "");
    var site = site("default", design);
    Files.writeString(site.resolve("bay/style.ae"), "scale t {}\n");
    accept(site, preview(site, Set.copyOf(READERS)));
    var previous = saved(site, "c");
    var first = context(saved(site, "a"));
    assertEquals(JSON.readTree("[[[\"t\",\"pad\"],\"INTEGER\",9]]"), first.path("memberDefaults"));
    var next =
        LinkSite.install(site, "test.places", "", "Alternate", List.of("Entry", "Alternate"));
    var lock = site.resolve("world.lock");
    var original = Files.readString(lock);
    var originalId = JSON.readTree(original).path("components").path("test.places").asString();
    Files.writeString(lock, original.replace(originalId, next.text()));
    accept(site, preview(site, Set.of("a", "b")));
    assertArrayEquals(previous, saved(site, "c"));
    var after = context(saved(site, "a"));
    assertEquals(first.path("peerByName"), after.path("peerByName"));
    assertEquals(JSON.readTree("[[[\"t\",\"pad\"],\"INTEGER\",10]]"), after.path("memberDefaults"));
    fresh(site, "a", true);
    fresh(site, "b", true);
    fresh(site, "c", false);
    preview(site, Set.of());
  }

  @Test
  void aStagedStyleRestoresContactBeforeTheDependentFollowerRuns() throws IOException {
    var site =
        site(
            "staged",
            """
            guide s { line = [[0,0,0],[20,0,0]] }
            follower f { source = s plan = t line = [[0,0,0],[70,0,0]] }
            span other { line = [[0,0,0],[70,0,0]] }
            staged j { first = f second = other style = t }
            """);
    Files.writeString(site.resolve("bay/style.ae"), "adjustment t { pad = 9 }\n");
    var review = preview(site, Set.of("t", "f"));
    accept(site, review);
    assertArrayEquals(new byte[] {1, 1}, SolvedData.read(saved(site, "f")).orElseThrow().payload());
    assertTrue(Files.readString(site.resolve("bay/style.ae")).contains("pad = 50"));
    preview(site, Set.of());
  }

  @Test
  void aCheckedCopyRecomputesThroughTheEditedFollowerAndGuardsTheStyle() throws IOException {
    var design =
        """
        guide s { line = [[0,0,0],[70,0,0]] }
        follower f { source = s line = [[0,0,0],[70,0,0]] }
        span other { line = [[0,0,0],[70,0,0]] }
        followed j { at = { min = [0,0,0] max = [0,0,0] } first = f second = other style = t }
        """
            + reader("a", 70, 0, 0, "follow");
    var site = site("follower", design);
    accept(site, preview(site, Set.of("a", "f")));
    fresh(site, "a", true);
    Files.writeString(
        site.resolve("bay/lines.ae"),
        design.replace(
            "guide s { line = [[0,0,0],[70,0,0]]", "guide s { line = [[0,0,0],[20,0,0]]"));
    var review = preview(site, Set.of("f"));
    var open = JSON.createObjectNode();
    open.putObject("bay/style.ae").put("version", 2).put("text", "style t { pad = 50 }\n");
    check(site, review, open, false);
    style(site, 50);
    check(site, review, JSON.createObjectNode(), false);
    style(site, 9);
    accept(site, review);
    accept(site, preview(site, Set.of("a")));
    fresh(site, "a", false);
    var file = saved(site, "f");
    assertArrayEquals(new byte[] {0, 1}, SolvedData.read(file).orElseThrow().payload());
    var outer = context(file);
    assertFalse(outer.has("referencePlaces"));
    var proposed = outer.path("proposed");
    assertEquals(
        JSON.readTree(
            "[1,[[\"followed\",[[[20,0,0],[20,0,0]]]],"
                + "[\"followed\",[[[70,0,0],[70,0,0]]]]],[[\"f\",\"followed\"],[\"j\",\"follower\"]]]"),
        proposed.path("referencePlaces"));
    assertEquals(
        JSON.readTree("[[[0,0,0],[20,0,0]]]"),
        proposed.path("peerNeighborhoods").get(1).get(0).get(2));
    preview(site, Set.of());
    Files.writeString(
        site.resolve("bay/lines.ae"),
        Files.readString(site.resolve("bay/lines.ae"))
            .replace("guide s { line = [[0,0,0],[20,0,0]]", "guide s { line = [[0,0,0],[10,0,0]]"));
    var binding =
        Engine.guardedBinding(
            WorldSolverFixture.jobs(site)
                .engine()
                .compileForEditor(LinkSite.inputs(site), Map.of()));
    var returned = proposed.path("peerNeighborhoods").get(1).get(1).get(3).get(0);
    assertEquals("f", returned.get(0).asString());
    assertEquals(
        java.util.HexFormat.of().formatHex(binding.ownDigests().apply("bay.f")),
        returned.get(1).asString());
    assertFalse(
        SolvedData.read(file)
            .orElseThrow()
            .replayPeers(WorkerBinding.localBinding(binding, "bay.f"), "f")
            .matches());
  }
}
