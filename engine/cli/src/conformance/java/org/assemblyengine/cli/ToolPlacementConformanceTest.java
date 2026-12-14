package org.assemblyengine.cli;

import static org.assemblyengine.cli.ToolGesturesConformanceTest.JSON;
import static org.assemblyengine.cli.ToolGesturesConformanceTest.node;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.assemblyengine.authoring.api.BoxGesture;
import org.assemblyengine.authoring.api.BoxInput;
import org.assemblyengine.authoring.api.SequenceGesture;
import org.assemblyengine.authoring.api.SequenceInput;
import org.assemblyengine.authoring.api.ToolDeclaration;
import org.assemblyengine.authoring.api.ToolGesture;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.serve.ToolFrontFixture;
import org.assemblyengine.serve.ToolQueueFixture;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/// Exercises every placement fixture against the real API, worker, printer and serve router.
class ToolPlacementConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "tool-placement");
  private static final String OBSERVATION = "assembly.placement.callback";
  private static final String SESSION = "{\"session\":\"1\"}";
  @TempDir Path sites;

  @TestFactory
  Stream<DynamicTest> everyPlacementCase() throws IOException {
    List<Path> files;
    try (var paths = Files.list(FIXTURES)) {
      files = paths.filter(path -> path.toString().endsWith(".jsonl")).sorted().toList();
    }
    assertFalse(files.isEmpty(), "no placement fixtures found");

    var tests = new ArrayList<DynamicTest>();
    var names = new TreeSet<String>();
    for (Path file : files) {
      List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
      assertFalse(lines.isEmpty(), "empty placement fixture: " + file);
      for (String line : lines) {
        JsonNode row = JSON.readTree(line);
        String id = row.path("id").asString();
        assertTrue(names.add(id), "duplicate placement case: " + id);
        tests.add(dynamicTest(id, () -> replay(Files.createDirectory(sites.resolve(id)), row)));
      }
    }

    var index = new TreeSet<String>();
    for (String line : Files.readAllLines(FIXTURES.resolve("README.md"), StandardCharsets.UTF_8)) {
      if (line.startsWith("| `")) assertTrue(index.add(line.split("`", -1)[1]));
    }
    assertEquals(index, names, "conformance must run the entire placement index");
    return tests.stream();
  }

  /// Replays the input without reading the expected outcome until comparison.
  private static void replay(Path directory, JsonNode row) throws Exception {
    JsonNode input = row.path("input");
    JsonNode actual =
        switch (row.path("kind").asString()) {
          case "declaration" -> declaration(directory, input);
          case "value" -> value(input);
          case "request" -> request(directory, input);
          case "trace" -> queue(input);
          default -> throw new AssertionError("unknown placement case: " + row);
        };
    assertEquals(row.path("expected"), JSON.readTree(JSON.writeValueAsBytes(actual)));
  }

  /// Tests API construction and the discovery projection of the equivalent isolated tool.
  private static JsonNode declaration(Path site, JsonNode input) throws Exception {
    String construction = input.path("construction").asString();
    JsonNode specification = input.path("gesture");
    var result = JSON.createObjectNode();
    ToolDeclaration declared;
    try {
      declared = construct(construction, specification);
    } catch (NullPointerException | IllegalArgumentException failure) {
      return result.put("exception", failure.getClass().getSimpleName());
    }

    String name = construction.equals("explicit") ? toolName(specification) : construction;
    try (var worker = new WorkerGestureFixture(site, WorkerGestureFixture.PLACEMENT)) {
      JsonNode list = node(worker.listed(worker.kinds()));
      JsonNode tool =
          list.valueStream()
              .filter(entry -> entry.path("name").asString().equals(name))
              .findFirst()
              .orElseThrow(() -> new AssertionError("missing " + name + " in " + list));
      assertEquals(declared.gesture().isPresent(), tool.has("gesture"));
      if (tool.has("gesture")) result.set("gesture", tool.path("gesture"));
      return result;
    }
  }

  /// Exercises every public constructor, including attempts to construct malformed inputs.
  private static ToolDeclaration construct(String construction, JsonNode specification) {
    var name = new Name("place");
    var kinds = List.of(new Name("route"));
    var tool = new fixture.gestures.Tools.Editing("defaults");
    return switch (construction) {
      case "four" -> new ToolDeclaration(name, kinds, List.of(), tool);
      case "six" -> new ToolDeclaration(name, kinds, List.of(), tool, List.of(), List.of());
      case "kernel" -> ToolDeclaration.handles(name, kinds, List.of());
      case "kernelExplicit" -> {
        var kernel = ToolDeclaration.handles(name, kinds, List.of());
        yield new ToolDeclaration(
            name,
            kinds,
            List.of(),
            kernel.tool(),
            List.of(),
            List.of(),
            Optional.of(new BoxGesture()));
      }
      case "explicit" -> {
        Optional<ToolGesture> gesture =
            specification.isNull() ? null : Optional.of(gesture(specification));
        yield new ToolDeclaration(name, kinds, List.of(), tool, List.of(), List.of(), gesture);
      }
      default -> throw new AssertionError("unknown constructor " + construction);
    };
  }

  /// Exercises null rejection and observes a held sequence after mutating its source.
  private static JsonNode value(JsonNode input) {
    var output = JSON.createObjectNode();
    try {
      if (input.path("shape").asString().equals("box")) {
        JsonNode first = input.path("first");
        JsonNode second = input.path("second");
        new BoxInput(
            first.isNull() ? null : position(first), second.isNull() ? null : position(second));
        return output;
      }

      JsonNode declared = input.path("points");
      var points = new ArrayList<Position>();
      for (JsonNode point : declared) {
        points.add(point.isNull() ? null : position(point));
      }
      var sequence = new SequenceInput(declared.isNull() ? null : points);
      if (input.path("clearSource").asBoolean()) points.clear();
      var observed = output.putArray("points");
      for (Position point : sequence.points()) {
        observed.addArray().add(point.x()).add(point.y()).add(point.z());
      }
      try {
        sequence.points().clear();
        return output.put("mutable", true);
      } catch (UnsupportedOperationException expected) {
        return output.put("mutable", false);
      }
    } catch (NullPointerException expected) {
      return output.put("exception", expected.getClass().getSimpleName());
    }
  }

  private static Position position(JsonNode point) {
    return new Position(point.path(0).asLong(), point.path(1).asLong(), point.path(2).asLong());
  }

  private static ToolGesture gesture(JsonNode specification) {
    return switch (specification.path("type").asString()) {
      case "box" -> new BoxGesture();
      case "sequence" ->
          new SequenceGesture(
              specification.path("min").asInt(),
              specification.path("max").asInt(),
              specification.path("closed").asBoolean());
      default -> throw new AssertionError("unknown gesture " + specification);
    };
  }

  /// Maps the fixture declarations to independently registered tool names.
  private static String toolName(JsonNode specification) {
    if (specification.isMissingNode()) return "four";
    return switch (gesture(specification)) {
      case BoxGesture _ -> "box";
      case SequenceGesture(_, int max, boolean closed) ->
          closed
              ? max == 3 ? "closed_three" : "closed_four"
              : switch (max) {
                case 1 -> "open_one";
                case 3 -> "open_three";
                case 4096 -> "open_max";
                default ->
                    throw new AssertionError("unregistered fixture declaration " + specification);
              };
    };
  }

  /// Exercises framing and readiness in the front and uses a captured worker session otherwise.
  private static JsonNode request(Path site, JsonNode input) throws Exception {
    JsonNode params = input.path("params");
    if (input.path("notification").asBoolean()) {
      assertTrue(ToolFrontFixture.ignoresPlacementNotification(params.toString()));
      return JSON.createObjectNode()
          .put("response", false)
          .put("called", false)
          .put("retained", true);
    }
    Optional<ToolFrontFixture.Condition> refusal = frontCondition(input, params);
    if (refusal.isPresent()) {
      JsonNode answer =
          node(
              ToolFrontFixture.refusal(
                  site, "ae/tool/gesture", params.toString(), refusal.orElseThrow()));
      if (refusal.orElseThrow() == ToolFrontFixture.Condition.NONE)
        assertTrue(answer.path("id").isNull());
      return projectedError(answer, false, true);
    }

    try (var worker = new WorkerGestureFixture(site, WorkerGestureFixture.PLACEMENT)) {
      JsonNode begun = node(worker.begin(sessionTool(input)));
      assertEquals("1", begun.path("result").path("session").asString(), begun.toString());
      if (input.path("changed").asBoolean()) worker.changeText();
      System.clearProperty(OBSERVATION);

      String callback = input.path("callback").asString("accept");
      if (Set.of("throws", "badProposal").contains(callback)) return fails(worker, params);
      var messages = worker.exchange("gesture", params.toString());
      assertEquals(1, messages.size(), "a request cannot send a separate preview notification");
      JsonNode answer = node(messages.getFirst());
      if (answer.has("error")) return refused(worker, input, answer);
      return accepted(worker, input, site, answer);
    } finally {
      System.clearProperty(OBSERVATION);
    }
  }

  private static Optional<ToolFrontFixture.Condition> frontCondition(
      JsonNode input, JsonNode params) {
    if (input.path("uninitialized").asBoolean())
      return Optional.of(ToolFrontFixture.Condition.BEFORE_INITIALIZE);
    if (input.path("job").asBoolean()) return Optional.of(ToolFrontFixture.Condition.JOB_RUNNING);
    if (floating(params)) return Optional.of(ToolFrontFixture.Condition.NONE);
    return Optional.empty();
  }

  private static boolean floating(JsonNode node) {
    return node.isFloatingPointNumber()
        || node.valueStream().anyMatch(ToolPlacementConformanceTest::floating);
  }

  private static String sessionTool(JsonNode input) {
    return switch (input.path("callback").asString()) {
      case "default" -> "box_default";
      case "throws" -> "box_throws";
      case "badProposal" -> "bad_proposal";
      default -> toolName(input.path("declaration"));
    };
  }

  /// A failing callback takes the worker-stop path with no edit and no retained session.
  private static JsonNode fails(WorkerGestureFixture worker, JsonNode params) throws Exception {
    assertThrows(IOException.class, () -> worker.request("gesture", params.toString()));
    assertEquals(params.path("gesture"), callback());

    var stopped = ToolFrontFixture.placementFailure(params.toString());
    JsonNode notice = node(stopped.stopped());
    assertEquals("ae/worker/stopped", notice.path("method").asString());
    assertEquals("tool_failure", notice.path("params").path("reason").asString());
    var result = projectedError(node(stopped.response()), true, false);
    result.set("ended", notice.path("params").path("sessions"));
    return result;
  }

  /// Verifies an ordinary refusal did not change the proposal or close the session.
  private static JsonNode refused(WorkerGestureFixture worker, JsonNode input, JsonNode answer)
      throws IOException {
    boolean called =
        !System.getProperty(OBSERVATION, "").isEmpty()
            || answer.path("error").path("message").asString().equals("Input refused");
    if (input.path("changed").asBoolean()) worker.restoreText();
    JsonNode committed = node(worker.request("commit", SESSION)).path("result");
    if (committed.has("edit")) assertFalse(text(committed.path("edit")).contains("shape"));
    return projectedError(answer, called, committed.has("edit"));
  }

  /// Checks the shared preview shape, terminal response and unchanged session file.
  private static JsonNode accepted(
      WorkerGestureFixture worker, JsonNode input, Path site, JsonNode answer) throws IOException {
    JsonNode preview = answer.path("result");
    var projection = JSON.createObjectNode();
    projection.set("callback", callback());
    var response = (ObjectNode) answer.deepCopy();
    var target =
        (ObjectNode)
            response
                .path("result")
                .path("edit")
                .path("documentChanges")
                .path(0)
                .path("textDocument");
    assertEquals(site.resolve("route.ae").toUri().toString(), target.path("uri").asString());
    target.put("uri", "file:///site/route.ae");
    projection.set("response", response);
    projection.putArray("notifications");

    String finish = input.path("finish").asString();
    JsonNode terminal = node(worker.request(finish, SESSION)).path("result");
    if (finish.equals("commit")) {
      assertEquals(preview.path("edit"), terminal.path("edit"));
      projection.put("commit", text(terminal.path("edit")));
    } else {
      assertTrue(terminal.isNull(), terminal.toString());
      projection.putNull("cancel");
    }
    assertEquals(
        "Unknown session",
        node(worker.request("cancel", SESSION)).path("error").path("message").asString());
    assertEquals(
        WorkerGestureFixture.PLACEMENT.route(), Files.readString(site.resolve("route.ae")));
    return projection;
  }

  private static ObjectNode projectedError(JsonNode answer, boolean called, boolean retained) {
    var projection = JSON.createObjectNode().put("called", called).put("retained", retained);
    projection.set("error", answer.path("error"));
    return projection;
  }

  private static String text(JsonNode edit) {
    return edit.path("documentChanges").path(0).path("edits").path(0).path("newText").stringValue();
  }

  /// Reads exactly one callback argument as observed by the isolated extension.
  private static JsonNode callback() {
    String[] observation = System.getProperty(OBSERVATION, "").split("\\|", 2);
    assertEquals("1", observation[0], "the worker must call the extension exactly once");
    return JSON.readTree(observation[1]);
  }

  /// Uses the real destination queue with the fixture's one point and labels.
  private static JsonNode queue(JsonNode input) {
    List<String> labels =
        input
            .path("queued")
            .valueStream()
            .map(JsonNode::asString)
            .map(label -> label.replace("move ", "move:"))
            .toList();
    var actual = JSON.createArrayNode();
    ToolQueueFixture.queued(labels).forEach(label -> actual.add(label.replace("move:", "move ")));
    return actual;
  }
}
