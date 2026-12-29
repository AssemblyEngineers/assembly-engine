package org.assemblyengine.cli;

import static org.assemblyengine.cli.ToolGesturesConformanceTest.JSON;
import static org.assemblyengine.cli.ToolGesturesConformanceTest.node;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.ReadResult;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;

/// Checks the wire before session lookup and the opt-in before invoking a legacy callback.
class SequencePreviewConformanceTest {
  private static final Path CASES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "sequence-preview", "cases.jsonl");
  private static final String DRAFT =
      """
      {"session":"1","gesture":{"type":"sequence","points":[[4,7,0]],"explicitHeights":[0]}}
      """;
  @TempDir Path site;

  @TestFactory
  Stream<DynamicTest> requestShapes() throws IOException {
    return Files.readAllLines(CASES).stream()
        .map(JSON::readTree)
        .map(
            row ->
                dynamicTest(
                    row.path("id").asString(),
                    () -> {
                      var params = "{\"session\":\"1\",\"gesture\":" + row.path("gesture") + "}";
                      var read = CanonicalJson.readValue(params.getBytes(StandardCharsets.UTF_8));
                      var value = ((ReadResult.Accepted) read).value();
                      var request =
                          ToolRequest.read("ae/tool/" + row.path("method").asString(), value);
                      assertEquals(row.path("valid").asBoolean(), request.isPresent());
                    }));
  }

  @Test
  void aLatePreviewCannotReachAReopenedSession() throws Exception {
    try (var worker = new WorkerGestureFixture(site, WorkerGestureFixture.PLACEMENT)) {
      worker.begin("open_three");
      worker.request("cancel", "{\"session\":\"1\"}");
      var next = node(worker.begin("open_three"));
      assertEquals("2", next.path("result").path("session").asString());
      var error = node(worker.request("preview-sequence", DRAFT)).path("error");
      assertEquals("Unknown session", error.path("message").asString());
      assertEquals("1", error.path("data").path("session").asString());
      worker.request("cancel", "{\"session\":\"2\"}");
    }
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
