package org.assemblyengine.build.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/// Replays the fixture's finite transfer protocol independently of the child pipe and checkpoint
/// codecs. Each scenario begins with a complete retained state and a private candidate.
class ServeTransferReferenceTest {
  private static final int ENVELOPE_LIMIT = 1 << 20;
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"), "serve");

  @TestFactory
  Stream<DynamicTest> transferScenarios() throws IOException {
    var tests = new ArrayList<DynamicTest>();
    for (String name : List.of("complete", "interrupted", "invalid", "resource", "seed-order")) {
      Path file = FIXTURES.resolve("transfer-" + name).resolve("transfer.json");
      JsonNode document = JSON.readTree(Files.readString(file));
      JsonNode scenarios = document.required("scenarios");
      assertTrue(scenarios.isArray(), file::toString);
      assertFalse(scenarios.isEmpty(), file::toString);
      for (JsonNode scenario : scenarios) {
        String label = "transfer-" + name + "/" + text(scenario, "name");
        tests.add(dynamicTest(label, () -> check(document, scenario)));
      }
    }
    return tests.stream();
  }

  private static void check(JsonNode document, JsonNode scenario) {
    JsonNode prior = document.required("prior");
    assertTrue(validState(prior), "prior state must already be complete");
    JsonNode candidate =
        scenario.has("candidate") ? scenario.required("candidate") : document.required("candidate");
    var transfer = new Transfer(prior, candidate, scenario);
    assertEquals(scenario.required("expected"), transfer.replay());
  }

  private enum Phase {
    RECEIVING,
    COMPLETE,
    PUBLISHED,
    INTERRUPTED,
    FAULT,
    RESOURCE_STOPPED
  }

  /// Completion seals the pieces. Only publication of validated state can replace the prior state.
  private static final class Transfer {
    private final JsonNode prior;
    private final JsonNode scenario;
    private final boolean seed;
    private final List<String> outstanding = new ArrayList<>();
    private final List<String> deferredInputs = new ArrayList<>();
    private final ArrayNode events = JSON.createArrayNode();
    private JsonNode retained;
    private JsonNode candidate;
    private String identity;
    private Phase phase = Phase.RECEIVING;
    private int pieces;
    private int attempts = 1;

    Transfer(JsonNode prior, JsonNode candidate, JsonNode scenario) {
      this.prior = prior;
      this.retained = prior;
      this.candidate = candidate;
      this.scenario = scenario;
      this.identity = text(scenario, "identity");
      this.seed =
          switch (text(scenario, "direction")) {
            case "seed" -> true;
            case "checkpoint" -> false;
            default -> throw new AssertionError("unknown transfer direction: " + scenario);
          };
      // The fixture lists taken requests before queued requests, in delivery order.
      scenario.required("requests").forEach(id -> outstanding.add(id.asString()));
    }

    ObjectNode replay() {
      scenario.required("steps").forEach(this::advance);
      if (phase == Phase.RECEIVING) fault();
      var actual = JSON.createObjectNode();
      actual.put("retained", retained == prior ? "prior" : "candidate");
      actual.put("ready", seed && phase == Phase.PUBLISHED);
      actual.put("attempts", attempts);
      actual.set("events", events);
      return actual;
    }

    private void advance(JsonNode step) {
      String kind = text(step, "kind");
      if (phase == Phase.FAULT || phase == Phase.INTERRUPTED) return;
      if (phase == Phase.RESOURCE_STOPPED && !kind.equals("request")) return;
      switch (kind) {
        case "piece" -> piece(step);
        case "complete" -> complete(step);
        case "publish" -> publish();
        case "interrupt" -> {
          phase = Phase.INTERRUPTED;
          event("interrupted");
        }
        case "resource" -> resource();
        case "request" -> request(text(step, "id"));
        case "input" -> input(text(step, "id"));
        case "idle" -> {}
        default -> throw new AssertionError("unknown transfer step: " + step);
      }
    }

    private void piece(JsonNode step) {
      int body = number(step, "bodyBytes");
      int metadata = number(step, "metadataBytes");
      if (phase != Phase.RECEIVING
          || !identity.equals(text(step, "identity"))
          || number(step, "ordinal") != pieces
          || body < 0
          || metadata < 0
          || (long) body + metadata > ENVELOPE_LIMIT) {
        fault();
      } else {
        pieces++;
      }
    }

    private void complete(JsonNode step) {
      int bytes = number(step, "encodedBytes");
      if (phase != Phase.RECEIVING
          || !identity.equals(text(step, "identity"))
          || pieces == 0
          || number(step, "count") != pieces
          || bytes <= 0
          || bytes > ENVELOPE_LIMIT) {
        fault();
      } else {
        phase = Phase.COMPLETE;
      }
    }

    private void publish() {
      if (phase != Phase.COMPLETE
          || !validState(candidate)
          || !identity.equals(text(candidate, "checkpoint"))) {
        fault();
        return;
      }
      retained = candidate;
      phase = Phase.PUBLISHED;
      event(seed ? "restored" : "published").put("checkpoint", identity);
      if (seed) {
        replayObligations("carried", "carried");
        replayObligations("pending", "resynchronized");
        replayObligations("fresh", "fresh-resynchronization");
        event("ready");
        deferredInputs.forEach(id -> event("input").put("id", id));
        deferredInputs.clear();
      }
    }

    private void replayObligations(String field, String kind) {
      scenario.required(field).forEach(id -> event(kind).put("id", id.asString()));
    }

    private void input(String id) {
      if (phase == Phase.PUBLISHED) event("input").put("id", id);
      else deferredInputs.add(id);
    }

    /// A stopped attempt answers with its captured versions. Only demand captures a new seed.
    private void resource() {
      phase = Phase.RESOURCE_STOPPED;
      for (String id : outstanding) {
        var error = events.addObject().put("id", id).putObject("error");
        error.put("code", -32803).put("message", "Compile stopped");
        error.putObject("data").put("reason", "resource");
      }
      outstanding.clear();
      var params = events.addObject().put("method", "ae/compile/stopped").putObject("params");
      params.put("reason", "resource").put("seconds", number(scenario, "seconds"));
      var versions = params.putObject("versions");
      for (JsonNode buffer : candidate.required("accepted").required("buffers")) {
        versions.put(text(buffer, "uri"), number(buffer, "version"));
      }
    }

    private void request(String id) {
      if (phase == Phase.RESOURCE_STOPPED) {
        attempts++;
        candidate = retained;
        identity = text(retained, "checkpoint");
        pieces = 0;
        phase = Phase.RECEIVING;
        event("attempt").put("request", id);
      }
      outstanding.add(id);
    }

    private void fault() {
      phase = Phase.FAULT;
      event("internal-fault");
    }

    private ObjectNode event(String name) {
      return events.addObject().put("event", name);
    }
  }

  private static boolean validState(JsonNode state) {
    JsonNode scene = state.path("scene");
    JsonNode accepted = state.path("accepted");
    return supportedVersion(state)
        && supportedVersion(scene)
        && state.path("checkpoint").isString()
        && state.path("binding").isString()
        && arrayOf(scene.path("cells"), ServeTransferReferenceTest::validCell)
        && arrayOf(accepted.path("buffers"), ServeTransferReferenceTest::validBuffer)
        && accepted.path("context").isString()
        && arrayOf(accepted.path("published"), JsonNode::isString)
        && arrayOf(accepted.path("resync"), JsonNode::isString);
  }

  private static boolean supportedVersion(JsonNode object) {
    JsonNode version = object.path("version");
    return version.isIntegralNumber() && version.canConvertToInt() && version.intValue() == 1;
  }

  private static boolean validCell(JsonNode cell) {
    return cell.isArray()
        && cell.size() == 4
        && cell.path(0).isIntegralNumber()
        && cell.path(1).isIntegralNumber()
        && cell.path(2).isIntegralNumber()
        && cell.path(3).isString();
  }

  private static boolean validBuffer(JsonNode buffer) {
    JsonNode version = buffer.path("version");
    return buffer.path("uri").isString()
        && buffer.path("text").isString()
        && version.isIntegralNumber()
        && version.canConvertToInt();
  }

  private static boolean arrayOf(JsonNode array, Predicate<JsonNode> valid) {
    return array.isArray() && array.valueStream().allMatch(valid);
  }

  private static int number(JsonNode object, String field) {
    JsonNode value = object.required(field);
    assertTrue(
        value.isIntegralNumber() && value.canConvertToInt(),
        () -> "invalid " + field + ": " + object);
    return value.intValue();
  }

  private static String text(JsonNode object, String field) {
    JsonNode value = object.required(field);
    assertTrue(value.isString(), () -> "invalid " + field + ": " + object);
    return value.asString();
  }
}
