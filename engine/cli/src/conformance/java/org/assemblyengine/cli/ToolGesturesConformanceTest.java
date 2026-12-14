package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import fixture.gestures.Tools;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.stream.Stream;
import org.assemblyengine.authoring.api.Pick;
import org.assemblyengine.authoring.api.Proposal;
import org.assemblyengine.authoring.api.State;
import org.assemblyengine.authoring.api.ToolDeclaration;
import org.assemblyengine.authoring.api.ToolRange;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.serve.ToolFrontFixture;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/// Executes every indexed gesture fixture against the API, worker, printer and serve boundaries.
class ToolGesturesConformanceTest {
  static final ObjectMapper JSON = new ObjectMapper();
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "tool-gestures");
  @TempDir Path site;

  @TestFactory
  Stream<DynamicTest> everyGestureFixture() throws Exception {
    List<Path> files;
    try (var paths = Files.list(FIXTURES)) {
      files = paths.filter(path -> path.toString().endsWith(".jsonl")).sorted().toList();
    }
    assertFalse(files.isEmpty(), "no tool-gestures fixtures found");
    var tests = new ArrayList<DynamicTest>();
    var names = new HashSet<String>();
    for (Path file : files) {
      List<String> lines = Files.readAllLines(file);
      assertFalse(lines.isEmpty(), "empty gesture fixture: " + file);
      for (String line : lines) {
        JsonNode row = JSON.readTree(line);
        String id = row.path("id").asString();
        assertTrue(names.add(id), "duplicate gesture fixture: " + id);
        tests.add(
            dynamicTest(
                id,
                () -> {
                  Path directory = Files.createDirectory(site.resolve(id));
                  JsonNode actual =
                      switch (file.getFileName().toString()) {
                        case "declarations.jsonl" -> declarations(row.path("input"));
                        case "overlays.jsonl" -> overlay(directory, row.path("input"));
                        case "picks.jsonl" -> input(directory, "pick", row.path("input"));
                        case "ranges.jsonl" -> input(directory, "range", row.path("input"));
                        case "handles.jsonl" -> GestureHandles.run(directory, row.path("input"));
                        case "lifecycle.jsonl" ->
                            GestureLifecycle.run(directory, row.path("input"));
                        default ->
                            throw new AssertionError("unhandled gesture fixture file: " + file);
                      };
                  assertEquals(
                      row.path("expected"),
                      JSON.readTree(JSON.writeValueAsBytes(actual)),
                      file + ": " + id);
                }));
      }
    }
    var index = new HashSet<String>();
    for (String line : Files.readAllLines(FIXTURES.resolve("README.md"))) {
      if (line.startsWith("| `")) index.add(line.split("`", -1)[1]);
    }
    assertEquals(index, names, "gesture conformance must run the whole fixture index");
    assertFalse(tests.isEmpty(), "no tool-gestures cases found");
    return tests.stream();
  }

  private static JsonNode declarations(JsonNode input) {
    try {
      var picks = new ArrayList<Pick>();
      for (JsonNode pick : input.path("picks")) {
        picks.add(
            new Pick(
                new Name(pick.path("name").asString()),
                names(pick.path("kinds")),
                pick.path("min").asInt(),
                pick.path("max").asInt()));
      }
      var ranges = new ArrayList<ToolRange>();
      for (JsonNode range : input.path("ranges"))
        ranges.add(new ToolRange(new Name(range.path("name").asString())));
      ToolDeclaration declaration =
          input.path("legacy").asBoolean()
              ? new ToolDeclaration(
                  new Name("edit"),
                  List.of(new Name("route")),
                  List.of(),
                  new Tools.Editing("coded"))
              : new ToolDeclaration(
                  new Name("edit"),
                  List.of(new Name("route")),
                  List.of(),
                  new Tools.Editing("coded"),
                  picks,
                  ranges);
      var values = new ToolInputs(declaration, List.of());
      ObjectNode result = JSON.createObjectNode();
      result.set("picks", node(values.picks()));
      result.set("ranges", node(values.ranges()));
      if (input.path("legacy").asBoolean())
        result.set(
            "overlay", node(ToolState.overlay(new State(List.of(), new Proposal(List.of())))));
      return result;
    } catch (IllegalArgumentException refused) {
      return JSON.createObjectNode().put("exception", refused.getClass().getSimpleName());
    }
  }

  private static JsonNode overlay(Path site, JsonNode input) throws Exception {
    ObjectNode wire = JSON.createObjectNode();
    wire.putArray("handles");
    if (input.has("overlay")) wire.set("overlay", input.path("overlay"));
    if (!ToolFrontFixture.overlay(JSON.writeValueAsBytes(wire))) {
      JsonNode failure = node(ToolFrontFixture.failure("range", true));
      return JSON.createObjectNode()
          .put("failure", failure.path("error").path("data").path("reason").asString());
    }
    String method = input.path("method").asString();
    String tool = "overlay_" + method;
    try (var worker = new WorkerGestureFixture(site)) {
      JsonNode response;
      if (method.equals("begin")) {
        response = node(worker.begin(tool));
      } else if (method.equals("scratch")) {
        response =
            node(
                worker.request(
                    "scratch",
                    "{\"component\":\"fixture.gestures\",\"tool\":\""
                        + tool
                        + "\",\"path\":\"route.ae\",\"kind\":\"route\",\"name\":\"drawing\"}"));
      } else {
        JsonNode begun = node(worker.begin(tool));
        assertTrue(begun.has("result"), begun.toString());
        String params =
            switch (method) {
              case "insert", "preview" ->
                  "{\"session\":\"1\",\"handle\":\"shape\",\"index\":0,\"position\":[1000,2000,3000]}";
              case "remove" -> "{\"session\":\"1\",\"handle\":\"shape\",\"index\":0}";
              case "pick" -> "{\"session\":\"1\",\"pick\":\"targets\",\"elements\":[\"a\"]}";
              case "range" ->
                  "{\"session\":\"1\",\"range\":\"station\",\"from\":\"0\",\"to\":\"1\"}";
              default -> throw new AssertionError("unknown overlay operation: " + method);
            };
        response = node(worker.request(method.equals("preview") ? "move" : method, params));
      }
      JsonNode state = response.path(method.equals("preview") ? "params" : "result");
      assertTrue(state.has("overlay"), response.toString());
      ObjectNode result = JSON.createObjectNode();
      result.set("handles", state.path("handles"));
      result.set("overlay", state.path("overlay"));
      return result;
    }
  }

  private static JsonNode input(Path site, String operation, JsonNode input) throws Exception {
    try (var worker = new WorkerGestureFixture(site)) {
      String tool =
          input.path("handlesOnly").asBoolean()
              ? "handles"
              : input.path("default").asBoolean()
                  ? "defaults"
                  : input.path("min").asInt(1) == 0 ? "empty" : "coded";
      JsonNode begun = node(worker.begin(tool));
      assertTrue(begun.has("result"), begun.toString());
      if (!tool.equals("handles") && !tool.equals("defaults")) {
        assertTrue(
            node(worker.request(
                    "pick", "{\"session\":\"1\",\"pick\":\"targets\",\"elements\":[\"a\"]}"))
                .has("result"));
        assertTrue(
            node(worker.request(
                    "range",
                    "{\"session\":\"1\",\"range\":\"station\",\"from\":\"0\",\"to\":\"1\"}"))
                .has("result"));
      }
      if (input.path("changed").asBoolean()) worker.changeText();
      System.clearProperty("assembly.gesture.callback");
      JsonNode response;
      boolean floating = input.path("request").path("from").isFloatingPointNumber();
      if (input.path("job").asBoolean() || floating) {
        ToolFrontFixture.Condition condition =
            input.path("pending").asBoolean()
                ? ToolFrontFixture.Condition.PENDING_JOB
                : input.path("job").asBoolean()
                    ? ToolFrontFixture.Condition.JOB_RUNNING
                    : ToolFrontFixture.Condition.NONE;
        response =
            node(
                ToolFrontFixture.refusal(
                    site, "ae/tool/" + operation, input.path("request").toString(), condition));
      } else {
        response = node(worker.request(operation, input.path("request").toString()));
      }
      String observed = System.getProperty("assembly.gesture.callback", "");
      if (response.has("error")) {
        ObjectNode result = JSON.createObjectNode();
        result.set("error", response.path("error"));
        result.put(
            "called",
            !observed.isEmpty()
                || response.path("error").path("message").asString().equals("Input refused"));
        if (input.path("changed").asBoolean()) {
          Files.writeString(
              site.resolve("route.ae"),
              "route a { height = 7 }\nroute b { height = 8 }\nother c {}\n");
        }
        JsonNode committed = node(worker.request("commit", "{\"session\":\"1\"}"));
        result.put("retained", committed.has("result"));
        return result;
      }
      ObjectNode result = (ObjectNode) response.path("result").deepCopy();
      assertFalse(observed.isEmpty(), "accepted input did not call its session");
      String[] parts = observed.split(":", -1);
      ObjectNode callback = JSON.createObjectNode();
      if (operation.equals("pick")) {
        callback.put("session", "1").put("pick", parts[1]);
        var elements = callback.putArray("elements");
        if (!parts[2].isEmpty()) for (String name : parts[2].split(",", -1)) elements.add(name);
      } else {
        callback.put("range", parts[1]);
        for (int i = 0; i < 2; i++) {
          String[] rational = parts[i + 2].split("/", -1);
          callback
              .putArray(i == 0 ? "from" : "to")
              .add(Long.parseLong(rational[0]))
              .add(Long.parseLong(rational[1]));
        }
      }
      result.set("callback", callback);
      return JSON.readTree(JSON.writeValueAsBytes(result));
    } finally {
      System.clearProperty("assembly.gesture.callback");
    }
  }

  static List<Name> names(JsonNode values) {
    var names = new ArrayList<Name>();
    for (JsonNode value : values) names.add(new Name(value.asString()));
    return List.copyOf(names);
  }

  static JsonNode node(JsonValue value) {
    return JSON.readTree(CanonicalJson.write(value));
  }
}
