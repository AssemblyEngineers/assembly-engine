package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.cli.BuilderSite.Placed;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// Composes every column case from a stored snapshot, a real extension and accepted worker offers.
class FinishedRulesConformanceTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String STONE = "minecraft:stone";
  private static final String STRIP =
      "strip deck { at = { min = [0,65,0] max = [3,65,0] } height = 3 }";
  private static final String POST =
      "post lamp { on = deck at = { min = [16,67,33] max = [16,67,33] }";
  @TempDir Path temp;

  @TestFactory
  Stream<DynamicTest> columns() throws IOException {
    var cases =
        Files.readAllLines(PendingSolveSite.FIXTURES.resolve("finished-rules/columns.jsonl"));
    assertEquals(8, cases.size());
    return cases.stream()
        .map(JSON::readTree)
        .map(row -> dynamicTest(row.path("id").asString(), () -> run(row)));
  }

  private void run(JsonNode row) throws IOException {
    String id = row.path("id").asString();
    if (id.equals("height")) {
      for (int i = 0; i < row.path("offsets").size(); i++) height(row, i);
    } else if (id.equals("post")) {
      post(row);
    } else {
      cuts(row, id);
    }
  }

  private void cuts(JsonNode row, String id) throws IOException {
    var blocks = new ArrayList<Placed>();
    for (int x = 0; x < 4; x++) blocks.add(new Placed(x, 66, 0, STONE, Map.of()));
    for (var p : row.path("placed")) blocks.add(stone(p));
    var site = new Site(temp.resolve(id), blocks);
    var cuts = row.path("cuts");
    if (id.equals("absent") || id.equals("stale")) {
      site.design(STRIP + "\n" + cut("first", 0, id.equals("absent") ? 3 : 2));
      if (id.equals("stale")) {
        site.stale("deck", "first");
        site.design(STRIP + "\n" + cut("first", 0, 3));
      } else {
        site.single("deck");
      }
      site.blocked(row.path("blocked"));
      site.stale("first");
      site.blocked(row.path("after"));
    } else {
      site.design(STRIP + "\n" + cuts(id.equals("edited") ? row.path("before") : cuts));
      site.stale("deck", "first", "second");
      if (id.equals("edited")) {
        site.blocked(JSON.readTree("[]"));
        site.design(STRIP + "\n" + cuts(cuts));
        site.stale("second");
      }
      site.blocked(row.path("blocked"));
    }
    site.stale();
  }

  private static Placed stone(JsonNode position) {
    return new Placed(
        position.get(0).asInt(), position.get(1).asInt(), position.get(2).asInt(), STONE, Map.of());
  }

  private static String cuts(JsonNode intervals) {
    return cut("first", intervals.get(0).get(0).asInt(), intervals.get(0).get(1).asInt())
        + "\n"
        + cut("second", intervals.get(1).get(0).asInt(), intervals.get(1).get(1).asInt());
  }

  private static String cut(String name, int from, int to) {
    return "cut "
        + name
        + " { at = { min = ["
        + from
        + ",66,0] max = ["
        + to
        + ",66,0] } clear = 1 }";
  }

  private void height(JsonNode row, int index) throws IOException {
    int y = 65 + row.path("offsets").get(index).asInt();
    var site =
        new Site(temp.resolve("height" + index), List.of(new Placed(0, y, 0, STONE, Map.of())));
    site.design("strip deck { at = { min = [0,65,0] max = [0,65,0] } height = 64 }");
    site.stale("deck");
    site.blocked(
        JSON.readTree(row.path("blocked").get(index).asBoolean() ? "[[0," + y + ",0]]" : "[]"));
  }

  private void post(JsonNode row) throws IOException {
    var site = new Site(temp.resolve("post"), List.of(stone(row.path("old"))));
    String deck = "strip deck { at = { min = [16,65,27] max = [16,65,30] } height = 3 }";
    site.design(
        deck.replace("27", "24").replace("30", "27") + "\n" + POST.replace("33", "30") + " }");
    site.stale("deck", "lamp");
    site.blocked(row.path("after"));
    site.design(deck + "\n" + POST + " }");
    site.single("deck");
    site.blocked(row.path("blocked"));
    site.stale("lamp");
    site.blocked(row.path("blocked"));
    site.design(deck + "\n" + POST + " old = { min = [16,67,30] max = [16,67,30] } }");
    site.stale("lamp");
    site.blocked(row.path("after"));
    site.stale();
  }

  /// One private site, with the same registry for all runs.
  private static final class Site {
    private final Path root;
    private final String snapshot;

    Site(Path dir, List<Placed> blocks) throws IOException {
      root = Files.createDirectories(dir).toRealPath();
      PendingSolveSite.installWorld(root, "\"fixture.finished\"");
      install(root);
      var bytes = snapshot(blocks);
      snapshot = Fingerprint.of(bytes).digits();
      Files.write(root.resolve(".ae-world/snapshots/" + snapshot + ".json"), bytes);
      Files.writeString(
          root.resolve("bay/assembly.ae"),
          "assembly bay { dimension = \"minecraft:overworld\" "
              + "bounds = { min = [0,64,0] max = [31,143,47] } }\n");
    }

    /// The snapshot helper writes one row of chunks. Place the post's row one chunk south.
    private static byte[] snapshot(List<Placed> blocks) {
      boolean south = blocks.getFirst().z() >= 16;
      var local =
          blocks.stream()
              .map(b -> new Placed(b.x(), b.y(), b.z() % 16, b.block(), b.properties()))
              .toList();
      var bytes = BuilderSite.SnapshotBytes.of("minecraft:overworld", 64, 80, local);
      if (!south) return bytes;
      var world = (tools.jackson.databind.node.ObjectNode) JSON.readTree(bytes);
      var box = (tools.jackson.databind.node.ObjectNode) world.path("box");
      box.put("cz", 1).put("count_z", 2);
      var chunks = (tools.jackson.databind.node.ArrayNode) world.path("chunks");
      for (int x = 0; x < 2; x++) {
        ((tools.jackson.databind.node.ArrayNode) chunks.get(x).path("chunk")).set(1, 1);
        chunks.add(
            JSON.readTree(
                "{\"chunk\":["
                    + x
                    + ",2],\"palette\":[{\"block\":"
                    + "\"minecraft:air\",\"properties\":{}}],\"runs\":[0,20480],\"status\":\"ok\"}"));
      }
      return org.assemblyengine.canonical.json.CanonicalJson.write(
          ((org.assemblyengine.canonical.json.ReadResult.Accepted)
                  org.assemblyengine.canonical.json.CanonicalJson.readValue(
                      JSON.writeValueAsBytes(world)))
              .value());
    }

    void design(String text) throws IOException {
      Files.writeString(root.resolve("bay/design.ae"), text + "\n");
    }

    private JsonNode command(String... args) {
      var words = new ArrayList<>(List.of("--json"));
      words.addAll(List.of(args));
      words.addAll(
          List.of(
              "--assembly",
              "bay",
              "--snapshot",
              snapshot,
              "--registry",
              PendingSolveSite.REGISTRY));
      var run = CaseFiles.run(words, root);
      assertTrue(run.status() == 0 || run.status() == 1, run::printed);
      return JSON.readTree(run.out().lines().toList().getLast());
    }

    void single(String target) throws IOException {
      var last = command("solve", target, "--component", "fixture.finished", "--solver", "set");
      assertEquals("finished", last.path("event").asString(), last::toString);
      accept(List.of(new StaleAcceptance.Offer(target, last.path("result"))));
    }

    void stale(String... expected) throws IOException {
      var last = command("solve", "--stale");
      assertEquals("finished", last.path("event").asString(), last::toString);
      var offers = new ArrayList<StaleAcceptance.Offer>();
      for (var result : last.path("review")) {
        var uri = result.path("edit").path("documentChanges").get(0).path("newUri").asString();
        var file = Path.of(java.net.URI.create(uri)).getFileName().toString();
        offers.add(new StaleAcceptance.Offer(file.substring(0, file.indexOf('.')), result));
      }
      assertEquals(List.of(expected), offers.stream().map(StaleAcceptance.Offer::element).toList());
      if (!offers.isEmpty()) accept(offers);
    }

    private void accept(List<StaleAcceptance.Offer> offers) throws IOException {
      var review = StaleAcceptance.WorldReview.read(root, offers);
      var selectors = List.of("--snapshot", snapshot, "--registry", PendingSolveSite.REGISTRY);
      assertTrue(review.check(selectors).isEmpty());
      review.commit(selectors);
    }

    void blocked(JsonNode expected) throws IOException {
      var plan = command("plan");
      var cells = new ArrayList<List<Integer>>();
      for (var finding : plan.path("findings")) {
        if (!finding.path("code").asString().equals("AE4361")) continue;
        assertEquals("failed", finding.path("cause").asString());
        assertEquals("fixture.finished/clear: occupied column", finding.path("name").asString());
        for (var cell : finding.path("cells")) {
          cells.add(List.of(cell.get(0).asInt(), cell.get(1).asInt(), cell.get(2).asInt()));
        }
      }
      assertEquals(expected.size(), cells.size(), plan::toString);
      for (var p : expected)
        assertTrue(
            cells.contains(List.of(p.get(0).asInt(), p.get(1).asInt(), p.get(2).asInt())),
            plan::toString);
      assertFalse(plan.path("event").asString().equals("failed"), plan::toString);
      if (plan.path("event").asString().equals("finished")) {
        var manifest =
            JSON.readTree(
                Files.readAllBytes(
                    root.resolve(plan.path("path").asString()).resolve("manifest.json")));
        assertEquals(!expected.isEmpty(), manifest.path("blocking").asBoolean(), plan::toString);
        assertFalse(manifest.has("rule_margin"));
      } else {
        assertEquals("needs_solve", plan.path("reason").asString(), plan::toString);
      }
    }
  }

  private static void install(Path root) throws IOException {
    String descriptor =
        "{\"id\":\"fixture.finished\",\"api\":\"0.5.26\",\"requires\":[],"
            + "\"exports\":[],\"entry\":\"fixture.finished.engine.Entry\","
            + "\"authoring\":{\"api\":\"0.2.12\",\"entry\":\"fixture.finished.authoring.Entry\",\"exports\":[]}}";
    byte[] authoring = FixtureZip.write(List.of(entry("authoring")));
    byte[] jar =
        FixtureZip.write(
            List.of(
                entry("engine"),
                new FixtureZip.Entry(
                    "component.json",
                    new FixtureZip.Bytes(descriptor.getBytes(StandardCharsets.UTF_8))),
                new FixtureZip.Entry(
                    "META-INF/assembly/authoring.jar", new FixtureZip.Bytes(authoring))));
    var key = Fingerprint.of(jar);
    Files.write(
        Files.createDirectories(root.resolve(".ae-world/components"))
            .resolve(key.digits() + ".jar"),
        jar);
    Files.writeString(
        root.resolve("world.lock"),
        "{\"components\":{\"fixture.finished\":\"" + key.text() + "\"},\"libraries\":{}}");
  }

  private static FixtureZip.Entry entry(String side) throws IOException {
    String name = "fixture/finished/" + side + "/Entry.class";
    try (var source =
        FinishedRulesConformanceTest.class.getClassLoader().getResourceAsStream(name)) {
      return new FixtureZip.Entry(name, new FixtureZip.Bytes(source.readAllBytes()));
    }
  }
}
