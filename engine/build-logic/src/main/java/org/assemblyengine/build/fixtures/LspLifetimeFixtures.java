package org.assemblyengine.build.fixtures;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.assemblyengine.build.findings.Finding;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// Checks declarative ownership traces without starting a language server.
final class LspLifetimeFixtures {
  private static final ObjectMapper JSON = new ObjectMapper();

  private LspLifetimeFixtures() {}

  static List<Finding> check(Path root, Set<String> ids, Set<String> cited) throws IOException {
    var findings = new ArrayList<Finding>();
    List<Path> cases;
    try (Stream<Path> files = Files.isDirectory(root) ? Files.list(root) : Stream.empty()) {
      cases = files.sorted().toList();
    }
    if (cases.isEmpty()) {
      findings.add(new Finding(root.toString(), 0, "the lifetime contract has no fixtures"));
    }
    for (Path file : cases) {
      new Trace(file, findings).check(ids, cited);
    }
    return List.copyOf(findings);
  }

  /// A missing or invalid lock cannot name a jar, so its capture identity ignores the jar bytes.
  private record CapturedInputs(String lock, String jar) {
    static CapturedInputs read(JsonNode event) {
      String lock = event.path("lock").asString();
      String jar = event.path("jar").asString();
      if (!Set.of("original", "changed", "invalid", "absent").contains(lock)
          || !Set.of("original", "changed", "absent").contains(jar)) {
        return null;
      }
      return new CapturedInputs(
          lock, lock.equals("absent") || lock.equals("invalid") ? "unreferenced" : jar);
    }

    String outcome() {
      return switch (lock) {
        case "absent" -> "empty";
        case "invalid" -> "AE8005:not_a_value";
        default ->
            switch (jar) {
              case "absent" -> "AE8006:missing";
              case "changed" -> "AE8006:fingerprint_mismatch";
              default -> "fresh";
            };
      };
    }
  }

  /// Tracks the generations that the current capture and outstanding compiles still require.
  private static final class Trace {
    private final Path file;
    private final List<Finding> findings;
    private final Map<String, String> fingerprints = new HashMap<>();
    private final Map<CapturedInputs, String> inputs = new HashMap<>();
    private final Map<String, String> running = new HashMap<>();
    private final Set<String> finished = new HashSet<>();
    private final Set<String> loads = new HashSet<>();
    private String current;
    private String outcome;
    private boolean ended;

    Trace(Path file, List<Finding> findings) {
      this.file = file;
      this.findings = findings;
    }

    void check(Set<String> ids, Set<String> cited) throws IOException {
      JsonNode trace = JSON.readTree(Files.readAllBytes(file));
      if (!trace.path("requirements").isArray()
          || trace.path("requirements").isEmpty()
          || !trace.path("events").isArray()
          || trace.path("events").isEmpty()) {
        fail("requirements and events must be nonempty arrays");
        return;
      }
      for (JsonNode requirement : trace.path("requirements")) {
        if (!requirement.isString() || !ids.contains(requirement.asString())) {
          fail("unknown requirement: " + requirement.asString());
        }
        cited.add(requirement.asString());
      }
      for (JsonNode event : trace.path("events")) {
        if (ended) {
          fail("an event after the server ended");
          return;
        }
        apply(event);
        required(event.path("required"));
      }
    }

    private void apply(JsonNode event) {
      String operation = event.path("op").asString();
      String id = event.path("id").asString();
      switch (operation) {
        case "capture" -> capture(event);
        case "start" -> start(event, id);
        case "cancel" -> {
          if (!running.containsKey(id) || finished.contains(id)) {
            fail("cancel requires a running compile: " + id);
          }
        }
        case "finish" -> finish(event, id);
        case "release" -> {
          if (!finished.remove(id)) {
            fail("release requires a finished compile: " + id);
          }
          running.remove(id);
        }
        case "unrelated-watch" -> {}
        case "machine-failure" -> machineFailure(event, id);
        default -> fail("unknown operation: " + operation);
      }
    }

    /// The virtual machine fails on a compile thread. The server ends, so neither the compile nor
    /// the capture holds a generation any more.
    private void machineFailure(JsonNode event, String id) {
      if (!running.containsKey(id) || finished.contains(id)) {
        fail("a machine failure requires a running compile: " + id);
      }
      if (!Set.of("OutOfMemoryError", "StackOverflowError").contains(event.path("error").asString())
          || event.path("status").asInt() != 3) {
        fail("a machine failure names its error and ends the server with status 3");
      }
      running.clear();
      finished.clear();
      current = null;
      ended = true;
    }

    private void capture(JsonNode event) {
      String fingerprint = event.path("fingerprint").asString();
      String generation = event.path("generation").asString();
      CapturedInputs input = CapturedInputs.read(event);
      if (input == null) {
        fail("capture requires known lock and jar bytes");
        return;
      }
      recordFingerprint(input, fingerprint);
      // An outcome follows from the bytes even when the trace omits the generation identity.
      outcome = input.outcome();
      if (!outcome.equals(event.path("outcome").asString())) {
        fail("capture outcome does not match the locked bytes");
      }
      captureGeneration(fingerprint, generation);
    }

    private void recordFingerprint(CapturedInputs input, String fingerprint) {
      String known = inputs.putIfAbsent(input, fingerprint);
      boolean consistent =
          known == null
              ? inputs.values().stream().filter(fingerprint::equals).count() == 1
              : known.equals(fingerprint);
      if (!consistent) {
        fail("fingerprints must identify equal captured inputs");
      }
    }

    private void captureGeneration(String fingerprint, String generation) {
      if (fingerprint.isEmpty() || generation.isEmpty()) {
        fail("capture requires fingerprint and generation");
        return;
      }
      String prior = fingerprints.putIfAbsent(fingerprint, generation);
      if (prior != null && !prior.equals(generation)) {
        fail("the same fingerprint must reuse its captured generation");
      }
      if (prior == null && fingerprints.values().stream().filter(generation::equals).count() != 1) {
        fail("different fingerprints cannot identify the same generation");
      }
      current = generation;
    }

    private void start(JsonNode event, String id) {
      String load = event.path("load").asString();
      if (current == null
          || !"fresh".equals(outcome)
          || id.isEmpty()
          || running.containsKey(id)
          || load.isEmpty()
          || !loads.add(load)) {
        fail("start requires a current generation and fresh compile and load identities");
        return;
      }
      if (!current.equals(event.path("generation").asString())) {
        fail("compile must use the current captured generation");
      }
      running.put(id, current);
    }

    private void finish(JsonNode event, String id) {
      if (!running.containsKey(id) || !finished.add(id)) {
        fail("finish requires a running compile: " + id);
      }
      JsonNode lowerings = event.path("lowerings");
      if (!event.path("kind").asString().equals("once")
          || !lowerings.isIntegralNumber()
          || !lowerings.canConvertToInt()
          || lowerings.intValue() != 1
          || !event.path("planBlock").asString().equals("minecraft:stone")
          || !event.path("editorBlock").asString().equals("minecraft:stone")) {
        fail("fresh static state must register once and lower once");
      }
    }

    private void required(JsonNode expected) {
      var required = new TreeSet<String>(running.values());
      if (current != null) {
        required.add(current);
      }
      var stated = new TreeSet<String>();
      if (!expected.isArray()) {
        fail("every event requires an array of required generations");
        return;
      }
      expected.forEach(value -> stated.add(value.asString()));
      if (stated.size() != expected.size() || !required.equals(stated)) {
        fail("required generations do not match current and running compiles");
      }
    }

    private void fail(String message) {
      findings.add(new Finding(file.toString(), 0, message));
    }
  }
}
