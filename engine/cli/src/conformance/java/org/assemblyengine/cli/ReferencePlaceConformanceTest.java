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
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.plan.element.SolvedData;
import org.assemblyengine.extension.api.Name;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/// Compare actual starts and accepted bytes against a full scan and fresh jobs on the same site.
class ReferencePlaceConformanceTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final List<String> READERS = List.of("a", "b", "c");
  @TempDir Path root;

  /// Install a packaged component with a known contact and an ordinary broad control.
  private Path site(String name, String design) throws IOException {
    var site = Files.createDirectory(root.resolve(name));
    PendingSolveSite.installStored(site);
    var jar = LinkSite.install(site, "test.places", "");
    var span = "span right { line = [[0,0,0],[70,0,0]] }\n";
    var library =
        QuerySite.library(
            site,
            new java.util.TreeMap<>(
                Map.of(
                    "library.json",
                        "{\"uses\":[\"test.places\"]}"
                            .getBytes(java.nio.charset.StandardCharsets.UTF_8),
                    "span.ae", span.getBytes(java.nio.charset.StandardCharsets.UTF_8))));
    Files.writeString(
        site.resolve("ae.lock"),
        "{\"components\":{\"test.places\":\""
            + jar.text()
            + "\"},\"libraries\":{\"test.spans\":\""
            + library.text()
            + "\"}}");
    Files.writeString(
        site.resolve("site.ae"),
        """
        site town {
          language = 1
          dimension = "minecraft:overworld"
          bounds = { min = [-32, -8, -32] max = [150, 80, 32] }
          uses = ["test.places"]
        }
        """);
    Files.writeString(site.resolve("lines.ae"), design);
    style(site, 9);
    return site;
  }

  private static void style(Path site, int pad) throws IOException {
    Files.writeString(site.resolve("style.ae"), "style t { pad = " + pad + " }\n");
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
    return Files.readAllBytes(site.resolve("data/solved/" + name + ".answer"));
  }

  private static ObjectNode context(byte[] bytes) throws IOException {
    return (ObjectNode) JSON.readTree(bytes, 13, ByteBuffer.wrap(bytes).getInt(9));
  }

  /// Use jobs, including any retries, to count starts. Check the exact offers before accepting.
  private static List<JsonNode> preview(Path site, Set<String> expected) throws IOException {
    var events = solve(site, "--stale");
    var jobs =
        events.stream()
            .filter(event -> event.path("event").asString().equals("job"))
            .map(event -> event.path("element").asString())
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

  /// The last entry carries the guard, which the host has already checked.
  private static void accept(List<JsonNode> review) throws IOException {
    var offers = new ArrayList<StaleAcceptance.Offer>();
    for (var offer : review) {
      var result = (ObjectNode) offer.deepCopy();
      var changes = (ArrayNode) result.path("edit").path("documentChanges");
      if (changes.get(changes.size() - 1).path("kind").asString().equals("solveGuard")) {
        changes.remove(changes.size() - 1);
      }
      offers.add(new StaleAcceptance.Offer("fixture", result));
    }
    StaleAcceptance.commit(offers);
  }

  /// Count the actual worker comparisons for one pass without changing the accepted files.
  private static long capture(Path site, Set<String> readers) throws Exception {
    var checkpoint = WorkerListFixtures.checkpoint(site, LinkSite.inputs(site));
    long comparisons = 0;
    for (var name : readers) {
      var prepared = WorkerSolve.prepare(checkpoint, name, new Name("answer")).orElseThrow();
      new SolveJob(prepared.catalog(), (_, _) -> {})
          .run(prepared.solver(), prepared.problem(), new Name(name), List.of());
      comparisons += prepared.problem().peerComparisons();
    }
    return comparisons;
  }

  /// Replay each initial file exactly once on the current binding, including skipped readers.
  private static long replay(Path site, Set<String> stale) throws IOException {
    var compile = new Engine(site).compileForEditor(LinkSite.inputs(site), Map.of());
    var binding = Engine.guardedBinding(compile);
    long comparisons = 0;
    for (var name : READERS) {
      var replay = SolvedData.read(saved(site, name)).orElseThrow().replayPeers(binding, name);
      assertEquals(!stale.contains(name), replay.matches(), name);
      comparisons += replay.comparisons();
    }
    return comparisons;
  }

  /// An independent solve must reproduce the entire accepted file, even for a skipped reader.
  private static void fresh(Path site, String name, boolean expected) throws IOException {
    var bytes = saved(site, name);
    assertArrayEquals(
        new byte[] {(byte) (expected ? 1 : 0)}, SolvedData.read(bytes).orElseThrow().payload());
    var last = solve(site, name, "--component", "test.places", "--solver", "answer").getLast();
    var change = last.path("result").path("edit").path("documentChanges").get(0);
    assertArrayEquals(
        bytes, Files.readAllBytes(Path.of(URI.create(change.path("oldUri").asString()))), name);
    assertArrayEquals(bytes, saved(site, name));
  }

  @Test
  void aTypeEditChangesOnlyTheContactAndItsReaders() throws Exception {
    for (var kind : List.of("joint", "broad")) {
      boolean broad = kind.equals("broad");
      var site = site(kind, contact(kind, broad ? "wide" : "normal", ""));
      var all = Set.copyOf(READERS);
      assertEquals(broad ? 6 : 4, capture(site, all));
      accept(preview(site, all));
      assertEquals(broad ? 6 : 4, replay(site, Set.of()));
      var before = new java.util.LinkedHashMap<String, byte[]>();
      for (var name : READERS) {
        before.put(name, saved(site, name));
        fresh(site, name, name.equals("a"));
      }
      var empty = context(before.get("b"));
      assertEquals(!broad, empty.has("referencePlaces"));
      if (!broad) {
        assertEquals(
            JSON.readTree("[1,[[\"joint\",[[[80,0,0],[80,0,0]]]]],[]]"),
            empty.path("referencePlaces"));
        assertTrue(empty.path("peersNear").get(1).get(0).get(2).isEmpty());
      }
      style(site, 10);
      var starts = broad ? all : Set.of("a", "b");
      assertEquals(broad ? 6 : 4, replay(site, starts));
      assertEquals(broad ? 6 : 4, capture(site, starts));
      accept(preview(site, starts));
      for (var name : READERS) {
        fresh(site, name, !name.equals("c"));
        var current = saved(site, name);
        assertEquals(!starts.contains(name), Arrays.equals(before.get(name), current));
        assertEquals(
            !name.equals("b"),
            Arrays.equals(
                SolvedData.read(before.get(name)).orElseThrow().payload(),
                SolvedData.read(current).orElseThrow().payload()));
      }
      preview(site, Set.of());
      Files.writeString(site.resolve("style.ae"), "style t { pad = 10 note = 2 }\n");
      accept(preview(site, starts));
      fresh(site, "c", false);
      style(site, 9);
      accept(preview(site, starts));
      for (var name : READERS) assertArrayEquals(before.get(name), saved(site, name));
      preview(site, Set.of());
    }
  }

  @Test
  void omittedAndRecordReferencesReadTheSameInheritedPad() throws IOException {
    for (var mode : List.of("normal", "layers")) {
      var design =
          mode.equals("normal")
              ? contact("joint", mode, "").replace("style = t", "")
              : contact("layered", mode, "").replace("style = t", "layers = [{ style = t }]");
      var site = site(mode, design);
      Files.writeString(site.resolve("style.ae"), "style t {}\n");
      var all = Set.copyOf(READERS);
      accept(preview(site, all));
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
      Files.writeString(site.resolve("limits.ae"), "settings limits { extent = 10 }\n");
      accept(preview(site, all));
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
    accept(preview(site, Set.of("a", "b", "c", "corner", "mark", "fitting")));
    for (var name : features) fresh(site, name, false);
    style(site, 10);
    accept(preview(site, Set.of("a", "b", "corner", "mark", "fitting")));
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
    accept(List.of(result));
    var fields = context(saved(site, "a"));
    assertEquals(fields.path("referencePlaces"), fields.path("proposed").path("referencePlaces"));
    var binding =
        Engine.guardedBinding(new Engine(site).compileForEditor(LinkSite.inputs(site), Map.of()));
    var replay = SolvedData.read(saved(site, "a")).orElseThrow().replayPeers(binding, "a");
    assertTrue(replay.matches());
    assertEquals(3, replay.comparisons());
    Files.writeString(
        site.resolve("lines.ae"),
        contact("joint", "conflict", "").replace("mode = conflict", "mode = conflict note = 0"));
    var failed = solve(site, "a", "--component", "test.places", "--solver", "answer").getLast();
    assertEquals("refused", failed.path("event").asString(), failed::toString);
    assertTrue(failed.path("result").path("edit").isNull(), failed::toString);
    assertTrue(
        failed.path("result").path("report").path("summary").asString().contains("stale"),
        failed::toString);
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
    accept(preview(site, Set.of("a", "f")));
    fresh(site, "a", true);
    Files.writeString(
        site.resolve("lines.ae"),
        design.replace(
            "guide s { line = [[0,0,0],[70,0,0]]", "guide s { line = [[0,0,0],[20,0,0]]"));
    var review = preview(site, Set.of("f"));
    var open = JSON.createObjectNode();
    open.putObject("style.ae").put("version", 2).put("text", "style t { pad = 50 }\n");
    check(site, review, open, false);
    style(site, 50);
    check(site, review, JSON.createObjectNode(), false);
    style(site, 9);
    accept(review);
    accept(preview(site, Set.of("a")));
    fresh(site, "a", false);
    var file = saved(site, "f");
    assertArrayEquals(new byte[] {0, 1}, SolvedData.read(file).orElseThrow().payload());
    var outer = context(file);
    assertFalse(outer.has("referencePlaces"));
    var proposed = outer.path("proposed");
    assertEquals(
        JSON.readTree("[1,[[\"followed\",[[[70,0,0],[70,0,0]]]]],[[\"f\",\"followed\"]]]"),
        proposed.path("referencePlaces"));
    assertEquals(
        JSON.readTree("[[[0,0,0],[20,0,0]]]"),
        proposed.path("peerNeighborhoods").get(1).get(0).get(2));
    preview(site, Set.of());
    Files.writeString(
        site.resolve("lines.ae"),
        Files.readString(site.resolve("lines.ae"))
            .replace("guide s { line = [[0,0,0],[20,0,0]]", "guide s { line = [[0,0,0],[10,0,0]]"));
    var binding =
        Engine.guardedBinding(new Engine(site).compileForEditor(LinkSite.inputs(site), Map.of()));
    assertFalse(SolvedData.read(file).orElseThrow().replayPeers(binding, "f").matches());
  }
}
