package org.assemblyengine.cli;

import static org.assemblyengine.cli.ToolGesturesConformanceTest.JSON;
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
import java.util.TreeSet;
import java.util.stream.Stream;
import org.assemblyengine.authoring.api.Proposal;
import org.assemblyengine.authoring.api.RangeLine;
import org.assemblyengine.authoring.api.State;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.serve.ToolFrontFixture;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/// Runs every range line case against the API's records, the real worker, and the front's check and
/// client queue.
class ToolRangeLinesConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "tool-range-lines");

  /// The most cells a line has and is still compared cell by cell.
  private static final int SPELLED = 32;

  @TempDir Path sites;

  @TestFactory
  Stream<DynamicTest> everyRangeLineCase() throws IOException {
    var tests = new ArrayList<DynamicTest>();
    var names = new TreeSet<String>();
    for (String line :
        Files.readAllLines(FIXTURES.resolve("cases.jsonl"), StandardCharsets.UTF_8)) {
      JsonNode row = JSON.readTree(line);
      String id = row.path("id").asString();
      assertTrue(names.add(id), "duplicate range line case: " + id);
      tests.add(dynamicTest(id, () -> replay(Files.createDirectory(sites.resolve(id)), row)));
    }

    var index = new TreeSet<String>();
    for (String line : Files.readAllLines(FIXTURES.resolve("README.md"), StandardCharsets.UTF_8)) {
      if (line.startsWith("| `")) assertTrue(index.add(line.split("`", -1)[1]));
    }
    assertEquals(index, names, "conformance must run the entire range line index");
    assertFalse(tests.isEmpty(), "no range line cases found");
    return tests.stream();
  }

  /// Replays the input without reading the expected outcome until comparison.
  private static void replay(Path site, JsonNode row) throws Exception {
    JsonNode input = row.path("input");
    JsonNode actual =
        switch (row.path("kind").asString()) {
          case "value" -> value(input);
          case "wire" -> wire(input);
          case "session" -> session(site, input);
          case "bytes" -> bytes(site, input);
          case "queue" -> queue(site, input);
          default -> throw new AssertionError("unknown range line case: " + row);
        };
    assertEquals(row.path("expected"), JSON.readTree(JSON.writeValueAsBytes(actual)));
  }

  /// Gives the same lines to the API's records and, as a worker's message, to the front.
  private static JsonNode value(JsonNode input) throws Exception {
    var lines = JSON.createArrayNode();
    for (JsonNode given : input.path("lines")) lines.add(expanded(given));

    var output = JSON.createObjectNode();
    try {
      new State(List.of(), new Proposal(List.of()), List.of(), built(lines));
      output.put("api", "accepted");
    } catch (IllegalArgumentException refused) {
      output.put("api", "refused");
    }
    return output.put("front", front(reply(",\"lines\":" + JSON.writeValueAsString(lines))));
  }

  /// Writes out the cells of a line that a case gives as a row along x.
  private static JsonNode expanded(JsonNode given) {
    if (!given.has("row")) return given;
    var line = JSON.createObjectNode();
    line.set("range", given.path("range"));
    line.set("start", given.path("start"));
    var cells = line.putArray("cells");
    JsonNode from = given.path("row").path("from");
    for (int step = 0; step < given.path("row").path("count").asInt(); step++) {
      cells
          .addArray()
          .add(from.path(0).asLong() + step)
          .add(from.path(1).asLong())
          .add(from.path(2).asLong());
    }
    return line;
  }

  private static List<RangeLine> built(ArrayNode lines) {
    var built = new ArrayList<RangeLine>();
    for (JsonNode line : lines) {
      var cells =
          line.path("cells")
              .valueStream()
              .map(cell ->
                  new Position(cell.path(0).asLong(), cell.path(1).asLong(), cell.path(2).asLong()))
              .toList();
      built.add(
          new RangeLine(
              new Name(line.path("range").asString()), line.path("start").asLong(), cells));
    }
    return built;
  }

  /// Shapes that the API cannot make reach the front alone.
  private static JsonNode wire(JsonNode input) throws Exception {
    String member =
        input.has("lines") ? ",\"lines\":" + JSON.writeValueAsString(input.path("lines")) : "";
    String message = input.path("preview").asBoolean() ? preview(member) : reply(member);
    return JSON.createObjectNode().put("front", front(message));
  }

  /// A worker's reply whose state has this member after its handles and overlay.
  private static String reply(String member) {
    return "{\"id\":1,\"jsonrpc\":\"2.0\",\"result\":{\"handles\":[],\"overlay\":[]"
        + member
        + "}}";
  }

  /// A worker's preview whose state has this member.
  private static String preview(String member) {
    return "{\"jsonrpc\":\"2.0\",\"method\":\"ae/tool/preview\",\"params\":{\"session\":\"1\","
        + "\"handles\":[],\"overlay\":[]"
        + member
        + "}}";
  }

  /// What a client gets when its worker sends this message while a request of the session waits.
  private static String front(String sent) throws Exception {
    List<String> received = ToolFrontFixture.answered(sent);
    if (received.equals(List.of(sent))) return "relayed";

    assertTrue(
        received.stream().noneMatch(message -> message.contains("\"handles\"")),
        () -> "a refused state reached the client: " + received);
    assertEquals("ae/worker/stopped", JSON.readTree(received.get(1)).path("method").asString());
    return JSON.readTree(received.getFirst()).path("error").path("data").path("reason").asString();
  }

  /// One session of the real worker, with what each request's reply says of the lines.
  private static JsonNode session(Path site, JsonNode input) throws Exception {
    var replies = JSON.createArrayNode();
    try (var worker = new WorkerGestureFixture(site, WorkerGestureFixture.LINES)) {
      String tool = input.path("tool").asString();
      boolean scratch = input.path("scratch").asBoolean();
      String open =
          scratch
              ? "{\"component\":\"fixture.lines\",\"tool\":\""
                  + tool
                  + "\",\"path\":\"route.ae\",\"kind\":\"route\",\"name\":\"drawing\"}"
              : "{\"component\":\"fixture.lines\",\"tool\":\""
                  + tool
                  + "\",\"target\":{\"path\":\"route.ae\",\"start\":{\"line\":0,\"character\":0}}}";
      if (input.path("openFails").asBoolean()) {
        replies.add(failed(worker.failing(scratch ? "scratch" : "begin", open)));
        return replies;
      }
      replies.add(reply(worker.request(scratch ? "scratch" : "begin", open)));

      for (JsonNode step : input.path("steps")) {
        String operation = step.path("operation").asString();
        String params = step.path("params").toString();
        if (step.path("fails").asBoolean()) {
          replies.add(failed(worker.failing(operation, params)));
        } else {
          replies.add(reply(worker.request(operation, params)));
        }
      }
    }
    return replies;
  }

  private static JsonNode failed(List<JsonObject> written) {
    return JSON.createObjectNode().put("failed", true).put("messages", written.size());
  }

  /// A refusal's message, or the lines of a state when it has them, which the front must pass.
  private static ObjectNode reply(JsonObject message) {
    byte[] bytes = CanonicalJson.write(message);
    assertTrue(ToolFrontFixture.passes(bytes), () -> new String(bytes, StandardCharsets.UTF_8));
    JsonNode answer = JSON.readTree(bytes);
    var output = JSON.createObjectNode();
    if (answer.has("error")) {
      return output.put("error", answer.path("error").path("message").asString());
    }

    JsonNode state = answer.has("method") ? answer.path("params") : answer.path("result");
    // A cancel's reply has no state.
    if (state.isNull()) return output;
    assertTrue(state.has("handles") && state.has("overlay"), answer::toString);
    if (state.has("lines")) output.set("lines", spelled(state.path("lines")));
    return output;
  }

  /// Gives a long line by its count and its two ends.
  private static JsonNode spelled(JsonNode lines) {
    var output = JSON.createArrayNode();
    for (JsonNode line : lines) {
      JsonNode cells = line.path("cells");
      if (cells.size() <= SPELLED) {
        output.add(line);
        continue;
      }
      var shortened = output.addObject();
      shortened.set("range", line.path("range"));
      shortened.set("start", line.path("start"));
      shortened.put("count", cells.size());
      shortened.set("first", cells.path(0));
      shortened.set("last", cells.path(cells.size() - 1));
    }
    return output;
  }

  /// Every message of a session of a component that gives no lines, as its canonical text.
  private static JsonNode bytes(Path site, JsonNode input) throws Exception {
    var extension =
        input.path("component").asString().equals("placement")
            ? WorkerGestureFixture.PLACEMENT
            : WorkerGestureFixture.GESTURES;
    var replies = JSON.createArrayNode();
    try (var worker = new WorkerGestureFixture(site, extension)) {
      replies.add(text(site, worker.begin(input.path("tool").asString())));
      for (JsonNode step : input.path("steps")) {
        for (JsonObject message :
            worker.exchange(step.path("operation").asString(), step.path("params").toString())) {
          replies.add(text(site, message));
        }
      }
    }
    return replies;
  }

  private static String text(Path site, JsonObject message) {
    return new String(CanonicalJson.write(message), StandardCharsets.UTF_8)
        .replace(site.toUri().toString(), "file:///site/");
  }

  /// The previews of the real worker's moves, as a client that reads nothing finds them waiting.
  private static JsonNode queue(Path site, JsonNode input) throws Exception {
    var previews = new ArrayList<String>();
    try (var worker = new WorkerGestureFixture(site, WorkerGestureFixture.LINES)) {
      reply(worker.begin(input.path("tool").asString()));
      for (JsonNode position : input.path("moves")) {
        String params =
            "{\"session\":\"1\",\"handle\":\"shape\",\"index\":0,\"position\":" + position + "}";
        for (JsonObject message : worker.exchange("move", params)) {
          previews.add(new String(CanonicalJson.write(message), StandardCharsets.UTF_8));
        }
      }
    }

    var waiting = JSON.createArrayNode();
    for (String message : ToolFrontFixture.unread(previews)) {
      JsonNode preview = JSON.readTree(message);
      var projected = waiting.addObject();
      projected.set("position", preview.path("params").path("handles").path(0).path("position"));
      if (preview.path("params").has("lines")) {
        projected.set("lines", spelled(preview.path("params").path("lines")));
      }
    }
    return waiting;
  }
}
