package org.assemblyengine.cli;

import static org.assemblyengine.cli.ToolGesturesConformanceTest.JSON;
import static org.assemblyengine.cli.ToolGesturesConformanceTest.node;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import fixture.toolpeers.EnginePart;
import fixture.toolpeers.authoring.SequenceDrawing;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.assemblyengine.authoring.api.GestureInput;
import org.assemblyengine.authoring.api.SequenceInput;
import org.assemblyengine.authoring.api.State;
import org.assemblyengine.authoring.api.ToolInputRefused;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;

/// Checks the wire before session lookup and the opt-in before invoking a legacy callback.
class SequencePreviewConformanceTest {
  private static final Path CASES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "sequence-preview", "cases.jsonl");
  private static final String DRAFT =
      """
      {"session":"1","gesture":{"type":"sequence","points":[[4,7,0]],"explicitHeights":[0]}}
      """;
  private static final String SESSION = "{\"session\":\"1\"}";
  private static final String ROUTE = "stroke draft { path = [[1,0,1],[2,0,1]] }\n";
  private static final String LINE =
      "line beam { path = [[0,7,0],[10,7,0]] }\nsettings style { rise = 5 }\n";
  private static final String PLACED = sequence("[[5,9,0],[5,9,0],[6,12,0]]", "[1,2]");
  @TempDir Path site;

  @TestFactory
  Stream<DynamicTest> requestShapes() throws IOException {
    return Files.readAllLines(CASES).stream()
        .map(JSON::readTree)
        .map(row ->
            dynamicTest(
                row.path("id").asString(),
                () -> {
                  var params = "{\"session\":\"1\",\"gesture\":" + row.path("gesture") + "}";
                  var read = CanonicalJson.readValue(params.getBytes(StandardCharsets.UTF_8));
                  var value = ((ReadResult.Accepted) read).value();
                  var request = ToolRequest.read("ae/tool/" + row.path("method").asString(), value);
                  assertEquals(row.path("valid").asBoolean(), request.isPresent());
                }));
  }

  @Test
  void previewUsesOpeningCaptureAndKeepsTheSessionReadOnly() throws Exception {
    try (var worker = open()) {
      var declaration = node(worker.listed(worker.kinds())).path(0).path("gesture");
      assertEquals(
          JSON.readTree(
              """
              {"type":"sequence","min":3,"max":4,"closed":true,"preview":true}
              """),
          declaration);
      var join = preview(worker, sequence("[[5,7,0]]", ""));
      assertEquals("join at 7, gap 0, explicit []", join.path("text").asString());
      var conflict = preview(worker, sequence("[[5,9,0],[5,9,0]]", "[1]"));
      assertEquals(
          JSON.readTree(
              """
              {"session":"1","overlay":[{"type":"column","x":5,"z":0,"fromY":7,"toY":9,"style":"warning"}],
              "text":"conflict at 9, gap 2, explicit [1]"}
              """),
          conflict);
      var clear = preview(worker, PLACED);
      assertEquals("clear at 12, gap 5, explicit [1, 2]", clear.path("text").asString());
      assertEquals("guide", clear.path("overlay").path(0).path("style").asString());
      assertEquals(ROUTE, Files.readString(site.resolve("route.ae")));
      assertEquals(LINE, Files.readString(site.resolve("lines.ae")));
      Files.writeString(
          site.resolve("lines.ae"), LINE.replace(",7,", ",9,").replace("rise = 5", "rise = 1"));
      worker.compile();
      Files.delete(site.resolve("route.ae"));
      Files.delete(site.resolve("lines.ae"));
      for (int i = 0; i < 3; i++) {
        assertEquals(conflict, preview(worker, sequence("[[5,9,0],[5,9,0]]", "[1]")));
      }
      assertFalse(Files.exists(site.resolve("route.ae")));
      assertFalse(Files.exists(site.resolve("lines.ae")));
      worker.restoreText();
      assertEquals(
          "Unknown session",
          node(worker.request("preview-sequence", DRAFT.replace("\"1\"", "\"2\"")))
              .path("error")
              .path("message")
              .asString());
      assertEquals(
          "1", node(worker.request("gesture", PLACED)).path("result").path("session").asString());
      assertEquals(ROUTE, Files.readString(site.resolve("route.ae")));
    }
  }

  @Test
  void boundsApplyBeforeEitherCallback() throws Exception {
    try (var worker = open()) {
      for (var points : List.of("[]", "[[1,7,0],[1,7,0],[1,7,0],[1,7,0],[1,7,0]]")) {
        assertEquals("Gesture count", error(worker, "preview-sequence", sequence(points, "")));
        assertEquals("Gesture count", error(worker, "gesture", sequence(points, "")));
      }
      assertEquals("Gesture count", error(worker, "gesture", DRAFT));
      assertEquals(
          "Invalid params", error(worker, "preview-sequence", DRAFT.replace("[0]", "[1]")));
      assertEquals(
          JSON.readTree("{\"session\":\"1\",\"overlay\":[]}"),
          preview(worker, sequence("[[4,7,0],[4,7,0],[4,7,0],[4,7,0]]", "")));
      assertEquals(
          "1",
          node(worker.request("gesture", sequence("[[5,7,0],[5,7,0],[5,7,0],[5,7,0]]", "")))
              .path("result")
              .path("session")
              .asString());
    }
  }

  @Test
  void refusalAndRepeatedDraftsLeaveTheSameCommit() throws Exception {
    var direct = Files.createDirectory(site.resolve("direct"));
    var withDrafts = Files.createDirectory(site.resolve("drafts"));
    assertEquals(commit(direct, false), commit(withDrafts, true));
  }

  private static String commit(Path root, boolean withDrafts) throws Exception {
    try (var worker = open(root)) {
      if (withDrafts) preview(worker, PLACED);
      var accepted = node(worker.request("gesture", PLACED)).path("result").path("edit");
      if (withDrafts) {
        var refusal =
            node(worker.request("preview-sequence", sequence("[[0,7,0]]", "[0]"))).path("error");
        assertEquals(-32602, refusal.path("code").asInt());
        assertEquals("Input refused", refusal.path("message").asString());
        assertEquals(
            JSON.readTree(
                """
                {"gesture":"sequence","text":"Choose a point inside the span."}
                """),
            refusal.path("data"));
        assertEquals(
            "Input refused", error(worker, "gesture", PLACED.replace("[5,9,0]", "[0,9,0]")));
        preview(worker, sequence("[[5,7,0]]", ""));
        preview(worker, PLACED);
      }
      var edit = node(worker.request("commit", SESSION)).path("result").path("edit");
      assertEquals(accepted, edit);
      assertEquals(ROUTE, Files.readString(root.resolve("route.ae")));
      assertEquals(LINE, Files.readString(root.resolve("lines.ae")));
      String text =
          edit.path("documentChanges").path(0).path("edits").path(0).path("newText").asString();
      assertTrue(text.replace(" ", "").contains("[[5,7,0],[5,9,0],[6,12,0]]"), text);
      return edit.toString().replace(root.toUri().toString(), "file:///site/");
    }
  }

  @Test
  void malformedAnswersAndFailuresEndTheWorker() throws Exception {
    for (int x : List.of(1, 2, 3)) {
      try (var worker = open(Files.createDirectory(site.resolve("failure" + x)))) {
        var params = sequence("[[" + x + ",7,0]]", "");
        assertThrows(IOException.class, () -> worker.request("preview-sequence", params));
      }
    }
  }

  private WorkerGestureFixture open() throws Exception {
    return open(site);
  }

  private static WorkerGestureFixture open(Path root) throws Exception {
    var extension =
        new WorkerGestureFixture.Extension(
            "fixture.toolpeers",
            "0.2.19",
            EnginePart.class,
            SequenceDrawing.class,
            ROUTE,
            "0.5.25",
            Map.of("lines.ae", LINE),
            Optional.empty());
    var worker =
        new WorkerGestureFixture(
            root, extension, Map.of("data/plain.aekit", ToolPeersConformanceTest.plainKit()));
    var opened = node(worker.begin("draw"));
    assertEquals("1", opened.path("result").path("session").asString(), opened.toString());
    return worker;
  }

  private static String sequence(String points, String indexes) {
    var heights = indexes.isEmpty() ? "" : ",\"explicitHeights\":" + indexes;
    return "{\"session\":\"1\",\"gesture\":{\"type\":\"sequence\",\"points\":"
        + points
        + heights
        + "}}";
  }

  private static JsonNode preview(WorkerGestureFixture worker, String params) throws IOException {
    var messages = worker.exchange("preview-sequence", params);
    assertEquals(1, messages.size());
    var answer = node(messages.getFirst());
    assertTrue(answer.has("result"), answer.toString());
    return answer.path("result");
  }

  private static String error(WorkerGestureFixture worker, String method, String params)
      throws IOException {
    return node(worker.request(method, params)).path("error").path("message").asString();
  }

  @Test
  void aLatePreviewCannotReachAReopenedSession() throws Exception {
    try (var worker = new WorkerGestureFixture(site, WorkerGestureFixture.PLACEMENT)) {
      worker.begin("open_three");
      worker.request("cancel", "{\"session\":\"1\"}");
      worker.recordOpening();
      var next = node(worker.begin("open_three"));
      assertEquals("2", next.path("result").path("session").asString());
      var error = node(worker.request("preview-sequence", DRAFT)).path("error");
      assertEquals("Unknown session", error.path("message").asString());
      assertEquals("1", error.path("data").path("session").asString());
      worker.request("cancel", "{\"session\":\"2\"}");
    }
  }

  @Test
  void theNewDefaultDelegatesToTheOriginalGesture() {
    var points = new SequenceInput(List.of(new Position(5, 7, 0)));
    var session =
        new fixture.gestures.Tools.Base() {
          @Override
          public State gesture(GestureInput input) {
            assertSame(points, input);
            return state();
          }
        };
    assertEquals(session.state(), session.gesture(points, List.of(0)));
    assertThrows(ToolInputRefused.class, () -> session.preview(points, List.of(0)));
  }

  @Test
  void ordinarySequenceRefusesBothCapabilitiesBeforeCallingTheTool() throws Exception {
    String observation = "assembly.placement.callback";
    System.clearProperty(observation);
    try (var worker = new WorkerGestureFixture(site, WorkerGestureFixture.PLACEMENT)) {
      worker.begin("open_three");
      for (var method : new String[] {"preview-sequence", "gesture"}) {
        var answer = node(worker.request(method, DRAFT)).path("error");
        assertNull(System.getProperty(observation));
        assertEquals("Unknown gesture", answer.path("message").asString());
      }
      var accepted = node(worker.request("gesture", DRAFT.replace(",\"explicitHeights\":[0]", "")));
      assertEquals("1", accepted.path("result").path("session").asString());
    } finally {
      System.clearProperty(observation);
    }
  }
}
