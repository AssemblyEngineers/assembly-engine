package org.assemblyengine.cli;

import static org.assemblyengine.cli.ToolGesturesConformanceTest.JSON;
import static org.assemblyengine.cli.ToolGesturesConformanceTest.node;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import fixture.host.Host;
import fixture.toolpeers.EnginePart;
import fixture.toolpeers.authoring.Drawing;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import java.util.concurrent.ExecutionException;
import java.util.stream.Stream;
import org.assemblyengine.extension.api.Name;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import tools.jackson.databind.JsonNode;

/// Exercises the actual isolated authoring callbacks, checkpoint transport and worker previews.
@Execution(ExecutionMode.SAME_THREAD)
class ToolPeersConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "tool-peers");
  private static final String CALLBACK = "assembly.toolpeers.";
  private static final String LINES =
      """
      line beam { path = [[0,7,0],[10,7,0]] width = 3 reference = arch file = "note.txt" kit = "plain.aekit" }
      line lost { path = [] }
      settings style { rise = 5 }
      """;
  @TempDir Path sites;

  @TestFactory
  Stream<DynamicTest> cases() throws IOException {
    var tests = new ArrayList<DynamicTest>();
    var ids = new TreeSet<String>();
    for (var line : Files.readAllLines(FIXTURES.resolve("cases.jsonl"))) {
      var row = JSON.readTree(line);
      var id = row.path("id").asString();
      assertTrue(ids.add(id), id);
      tests.add(dynamicTest(id, () -> replay(Files.createDirectory(sites.resolve(id)), row)));
    }
    var index = new TreeSet<String>();
    for (String line : Files.readAllLines(FIXTURES.resolve("README.md"))) {
      if (!line.startsWith("| `")) continue;
      String[] fields = line.split("\\|", -1)[1].split("`", -1);
      for (int i = 1; i < fields.length; i += 2) assertTrue(index.add(fields[i]));
    }
    assertEquals(index, ids);
    return tests.stream();
  }

  /// A failed compile leaves the preceding checkpoint in the worker's retained delivery.
  private static void replay(Path site, JsonNode row) throws Exception {
    if (row.has("api")) {
      OldToolBinary.check(site, row);
      return;
    }
    var tool = fixture(row);
    var library =
        Map.of(
            "library.json", "{\"uses\":[\"fixture.toolpeers\"]}\n",
            "arch.ae", "line arch { path = [[30,4,0],[40,4,0]] }\n",
            "data/plain.aekit", plainKit());
    try (var worker = new WorkerGestureFixture(site, tool, library, "[48, 15, 15]")) {
      if (row.path("capture").asString().equals("missing")) {
        worker.loseCheckpoint();
      } else if (row.has("capture")) {
        worker.withoutConstraints();
      }
      System.setProperty(CALLBACK + "question", question(row));
      var answer = open(worker, row);
      if (row.path("capture").asString().equals("missing")) {
        assertEquals(-32801, answer.path("error").path("code").asInt(), answer.toString());
        assertNull(System.getProperty(CALLBACK + "view"));
        return;
      }
      assertEquals("1", answer.path("result").path("session").asString(), answer.toString());
      assertEquals(
          row.has("view") ? row.path("view").asString() : "present",
          System.getProperty(CALLBACK + "view"));
      if (row.has("pointer")) placement(site, worker, row);
      else checkQuestion(worker, row);
    } finally {
      for (var key : List.of("view", "question", "answer", "moves")) {
        System.clearProperty(CALLBACK + key);
      }
    }
  }

  private static WorkerGestureFixture.Extension fixture(JsonNode row) throws IOException {
    var path = row.path("subject").asString().equals("empty-path") ? "[]" : "[[1,0,1],[2,0,1]]";
    return new WorkerGestureFixture.Extension(
        "fixture.toolpeers",
        "0.2.18",
        EnginePart.class,
        Drawing.class,
        "stroke draft { path = " + path + " }\n",
        "0.5.25",
        Map.of("lines.ae", LINES, "data/note.txt", "plain", "data/plain.aekit", plainKit()),
        Optional.of(new WorkerGestureFixture.Neighbor("fixture.host", Host.class)));
  }

  static String plainKit() throws IOException {
    return Files.readString(
        FIXTURES.resolve("../solver-peers/site/library/peers/data/kits/plain.aekit"));
  }

  private static JsonNode open(WorkerGestureFixture worker, JsonNode row) throws IOException {
    if (row.path("mode").asString().equals("begin")) return node(worker.begin("draw"));
    String kind = row.path("subject").asString().equals("open") ? "open" : "stroke";
    return node(
        worker.request(
            "scratch",
            """
            {"component":"fixture.toolpeers","tool":"draw","kind":"%s","name":"fresh","path":"route.ae"}
            """
                .formatted(kind)));
  }

  /// The tool receives only the question, never the expected answer from the fixture.
  private static String question(JsonNode row) {
    if (row.has("peer")) return "restricted";
    if (!row.has("kind")) return "";
    var kind = row.path("kind").isNull() ? "null" : row.path("kind").asString();
    if (!row.has("boxes")) return kind;
    var boxes = row.path("boxes");
    if (boxes.isNull()) return kind + ";null";
    if (boxes.path(0).isNull()) return kind + ";entry";
    var points = new ArrayList<String>();
    for (var point : boxes) {
      points.add(
          point.path(0).asLong() + "," + point.path(1).asLong() + "," + point.path(2).asLong());
    }
    return kind + ";" + String.join("/", points);
  }

  private static void checkQuestion(WorkerGestureFixture worker, JsonNode row) {
    var actual = System.getProperty(CALLBACK + "answer");
    assertNotNull(actual);
    if (row.has("error")) {
      assertEquals(row.path("error").asString(), actual);
    } else if (row.has("members")) {
      var members = row.path("members");
      var own = worker.binding().facts().authoring().orElseThrow().own().get("beam").bytes();
      assertEquals(
          members.path("width").asLong()
              + ","
              + members.path("weight").asLong()
              + ","
              + members.path("rise").asLong()
              + ","
              + members.path("reference").asString()
              + ","
              + HexFormat.of().formatHex(own),
          actual);
    } else {
      var names = new ArrayList<String>();
      row.path("names").forEach(name -> names.add(name.asString()));
      assertEquals(String.join(",", names), actual);
    }
  }

  /// Only the new session sees a later successful binding of a different design file.
  private static void placement(Path site, WorkerGestureFixture worker, JsonNode row)
      throws Exception {
    var pointer = row.path("pointer");
    move(worker, pointer, row.path("placed"));
    if (!row.has("changes")) return;
    var change = row.path("changes");
    var changed = LINES.replace(",7,", "," + change.path("beamHeight").asLong() + ",");
    Files.writeString(
        site.resolve("lines.ae"),
        change.path("binds").asBoolean() ? changed : changed + "broken {");
    if (change.path("binds").asBoolean()) worker.compile();
    else {
      var failure = assertThrows(ExecutionException.class, worker::compile);
      assertTrue(failure.getCause().getMessage().contains("compile produced no checkpoint"));
    }
    move(worker, pointer, row.path("placed"));
    worker.request("cancel", "{\"session\":\"1\"}");
    var opened = open(worker, row);
    assertEquals("1", opened.path("result").path("session").asString(), opened.toString());
    move(worker, pointer, row.path("next"));
  }

  static void move(WorkerGestureFixture worker, JsonNode pointer, JsonNode placed)
      throws IOException {
    var position = JSON.createArrayNode();
    pointer.forEach(value -> position.add(value.asLong() * 1000));
    var preview =
        node(
            worker.request(
                "move",
                """
                {"session":"1","handle":"point","index":0,"position":%s}
                """
                    .formatted(position)));
    var actual = preview.path("params").path("handles").path(0).path("position");
    assertEquals(3, actual.size(), preview.toString());
    for (int axis = 0; axis < 3; axis++) {
      assertEquals(
          placed.path(axis).asLong() * 1000, actual.path(axis).asLong(), preview.toString());
    }
  }

  /// A library may bind its own component even when the site's files use only the host.
  @Test
  void libraryMembershipSurvivesAnOmittedSiteUse() throws Exception {
    var extension =
        new WorkerGestureFixture.Extension(
            "fixture.toolpeers",
            "0.2.18",
            EnginePart.class,
            Drawing.class,
            "",
            "0.5.25",
            Map.of(),
            Optional.of(new WorkerGestureFixture.Neighbor("fixture.host", Host.class, true)));
    var library =
        Map.of(
            "library.json", "{\"uses\":[\"fixture.toolpeers\"]}\n",
            "arch.ae", "line arch { path = [[3,4,0],[4,4,0]] }\n",
            "data/plain.aekit", plainKit());
    try (var worker = new WorkerGestureFixture(sites, extension, library)) {
      var binding = worker.binding();
      var kind =
          binding.metadata().orElseThrow().kinds().stream()
              .filter(k -> k.name().equals("stroke"))
              .findFirst()
              .orElseThrow();
      var peers = WorkerToolPeers.capture(binding, extension.component(), kind, null).orElseThrow();
      assertEquals(
          List.of(new Name("arch")),
          peers.peers(new Name("line")).stream().map(e -> e.name()).toList());
      var answer = open(worker, JSON.readTree("{\"mode\":\"scratch\"}"));
      assertEquals(
          "Unknown tool", answer.path("error").path("message").asString(), answer.toString());
    }
  }
}
