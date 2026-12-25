package org.assemblyengine.cli;

import static org.assemblyengine.cli.ToolGesturesConformanceTest.JSON;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import com.networknt.schema.Schema;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.dialect.Dialects;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.assemblyengine.authoring.api.ToolInputRefused;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.serve.ToolFrontFixture;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/// Runs every picked element case against the refusal's constructor and the real worker, and every
/// refusal it gives against the schema and the front.
class ToolPickedElementsConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "tool-picked-elements");
  private static final Path SCHEMA =
      Path.of("..", "..", "contracts", "schemas", "serve-tool-session.schema.json");

  /// What the fixture tools set to say which of their methods ran.
  private static final String CALLBACK = "assembly.picked.callback";

  /// The most elements of a selection that are still spelled one by one.
  private static final int SPELLED = 8;

  @TempDir Path sites;

  @TestFactory
  @Execution(ExecutionMode.SAME_THREAD)
  Stream<DynamicTest> everyPickedElementCase() throws IOException {
    var tests = new ArrayList<DynamicTest>();
    var names = new TreeSet<String>();
    for (String line :
        Files.readAllLines(FIXTURES.resolve("cases.jsonl"), StandardCharsets.UTF_8)) {
      JsonNode row = JSON.readTree(line);
      String id = row.path("id").asString();
      assertTrue(names.add(id), "duplicate picked element case: " + id);
      tests.add(dynamicTest(id, () -> replay(Files.createDirectory(sites.resolve(id)), row)));
    }

    var index = new TreeSet<String>();
    for (String line : Files.readAllLines(FIXTURES.resolve("README.md"), StandardCharsets.UTF_8)) {
      if (line.startsWith("| `")) assertTrue(index.add(line.split("`", -1)[1]));
    }
    assertEquals(index, names, "conformance must run the entire picked element index");
    assertFalse(tests.isEmpty(), "no picked element cases found");
    return tests.stream();
  }

  /// Replays the input without reading the expected outcome until comparison.
  private static void replay(Path site, JsonNode row) throws Exception {
    JsonNode input = row.path("input");
    JsonNode actual =
        switch (row.path("kind").asString()) {
          case "text" -> text(input);
          case "session" -> session(site, input);
          default -> throw new AssertionError("unknown picked element case: " + row);
        };
    assertEquals(row.path("expected"), JSON.readTree(JSON.writeValueAsBytes(actual)));
  }

  /// Gives one string to the constructor, the JSON writer and, when JSON can hold it, the schema,
  /// which has to take exactly the texts the constructor takes.
  private static JsonNode text(JsonNode input) throws IOException {
    String text = string(input);
    var output = JSON.createObjectNode();
    String constructor = outcome(() -> new ToolInputRefused(text));
    String writer = outcome(() -> new JsonString(text));
    output.put("constructor", constructor);
    output.put("writer", writer);

    boolean accepted = constructor.equals("accepted");
    if (accepted) {
      assertEquals(Optional.of(text), new ToolInputRefused(text).text());
      assertEquals(Optional.empty(), new ToolInputRefused().text());
    }
    if (writer.equals("accepted")) {
      var data = JSON.createObjectNode().put("pick", "targets").put("text", text);
      assertEquals(accepted, refusalSchema().validate(data).isEmpty(), data::toString);
    }
    return output;
  }

  private static String string(JsonNode input) {
    var text = new StringBuilder();
    if (input.has("units")) {
      input.path("units").forEach(unit -> text.append((char) unit.asInt()));
      return text.toString();
    }
    if (!input.has("unit")) return null;
    for (int count = 0; count < input.path("count").asInt(); count++) {
      input.path("unit").forEach(unit -> text.append((char) unit.asInt()));
    }
    return text.toString();
  }

  private static String outcome(Runnable constructing) {
    try {
      constructing.run();
      return "accepted";
    } catch (RuntimeException refused) {
      return refused.getClass().getSimpleName();
    }
  }

  private static Schema refusalSchema() throws IOException {
    String address = "https://assembly.invalid/schemas/serve-tool-session.schema.json";
    var config = SchemaRegistryConfig.builder().locale(Locale.ROOT).build();
    String schema = Files.readString(SCHEMA);
    var registry =
        SchemaRegistry.withDialect(
            Dialects.getDraft202012(),
            b -> b.schemas(Map.of(address, schema)).schemaRegistryConfig(config));
    var loaded = registry.getSchema(SchemaLocation.of(address + "#/$defs/refusedInput"));
    loaded.initializeValidators();
    return loaded;
  }

  /// The fixture's site, with what the variant adds to it.
  private static WorkerGestureFixture.Extension site(String variant) {
    var whole = WorkerGestureFixture.PICKED;
    var files = new LinkedHashMap<>(whole.files());
    switch (variant) {
      case "whole" -> {}
      case "outside" ->
          files.put(
              "bad.ae",
              "cells far { box = { min = [0, 0, 0] max = [0, 0, 40] } block = \"minecraft:stone\" }\n");
      case "broken_kit" -> {
        files.put(
            "kit.ae", "road kitted { path = [[0, 1, 10], [1, 1, 10]] style = \"broken.aekit\" }\n");
        files.put("data/broken.aekit", "nonsense\n");
      }
      case "unread" ->
          files.put("unread.ae", "road unread { path = [[0, 1, 11], [1, 1, 11]] next = paving }\n");
      case "many" -> {
        var roads = new StringBuilder();
        for (int index = 0; index < 64; index++) {
          roads.append(
              String.format(Locale.ROOT, "road r%02d { path = [[4, 1, 4], [5, 1, 4]] }%n", index));
        }
        files.put("many.ae", roads.toString());
      }
      default -> throw new AssertionError("unknown site variant: " + variant);
    }
    return new WorkerGestureFixture.Extension(
        whole.component(),
        whole.api(),
        whole.engine(),
        whole.authoring(),
        whole.route(),
        whole.level(),
        files,
        whole.neighbor());
  }

  /// One session of the real worker, with what each request ran and answered.
  private static JsonNode session(Path site, JsonNode input) throws Exception {
    var replies = JSON.createArrayNode();
    boolean canonical = input.path("canonical").asBoolean();
    System.clearProperty(CALLBACK);
    try (var worker =
        new WorkerGestureFixture(
            site, site(input.path("site").asString()), WorkerGestureFixture.PICKED_LIBRARY)) {
      String tool = input.path("tool").asString();
      JsonObject opened =
          input.path("scratch").asBoolean()
              ? worker.request(
                  "scratch",
                  "{\"component\":\"fixture.picked\",\"tool\":\""
                      + tool
                      + "\",\"path\":\"route.ae\",\"kind\":\"road\",\"name\":\"drawing\"}")
              : worker.begin(tool);
      replies.add(reply(opened, canonical));

      for (JsonNode step : input.path("steps")) {
        if (step.has("write")) {
          worker.write(step.path("write").asString(), step.path("text").asString());
          continue;
        }
        if (step.path("compile").asBoolean()) {
          worker.compile();
          continue;
        }
        System.clearProperty(CALLBACK);
        String operation = step.path("operation").asString();
        String params = step.path("params").toString();
        if (step.path("fails").asBoolean()) {
          int written = worker.failing(operation, params).size();
          replies.add(called().put("failed", true).put("messages", written));
        } else {
          replies.add(reply(worker.request(operation, params), canonical));
        }
      }
    } finally {
      System.clearProperty(CALLBACK);
    }
    return replies;
  }

  /// What the last request ran in the tool.
  private static ObjectNode called() {
    var output = JSON.createObjectNode();
    var called = output.putArray("called");
    Optional.ofNullable(System.getProperty(CALLBACK)).ifPresent(called::add);
    return output;
  }

  private static JsonNode reply(JsonObject message, boolean canonical) throws Exception {
    String text = new String(CanonicalJson.write(message), StandardCharsets.UTF_8);
    JsonNode answer = JSON.readTree(text);
    var output = called();
    if (answer.has("error")) {
      if (answer.path("error").path("message").asString().equals("Input refused")) {
        assertRefusalReaches(answer, text);
      }
      if (canonical) return output.put("error", text);
      output.set("error", answer.path("error"));
      return output;
    }

    JsonNode state = answer.path("result");
    if (state.has("picks")) output.set("picks", selections(state.path("picks")));
    if (state.has("lines")) output.set("lines", state.path("lines"));
    return output;
  }

  /// A refusal's data is what the schema gives, and the front passes the reply on as written.
  private static void assertRefusalReaches(JsonNode answer, String text) throws Exception {
    JsonNode data = answer.path("error").path("data");
    assertTrue(refusalSchema().validate(data).isEmpty(), data::toString);

    // The front's waiting request has the id 1.
    String sent = text.replace("\"id\":" + answer.path("id").asInt() + ",", "\"id\":1,");
    assertEquals(List.of(sent), ToolFrontFixture.answered(sent));
  }

  /// Each selection that is not empty, by the name of its pick.
  private static JsonNode selections(JsonNode picks) {
    var output = JSON.createObjectNode();
    for (JsonNode pick : picks) {
      JsonNode elements = pick.path("elements");
      if (elements.isEmpty()) continue;
      String name = pick.path("name").asString();
      if (elements.size() <= SPELLED) {
        output.set(name, elements);
        continue;
      }
      var shortened = output.putObject(name);
      shortened.put("count", elements.size());
      shortened.set("first", elements.path(0));
      shortened.set("last", elements.path(elements.size() - 1));
    }
    return output;
  }
}
