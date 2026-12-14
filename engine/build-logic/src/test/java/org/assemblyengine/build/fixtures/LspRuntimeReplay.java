package org.assemblyengine.build.fixtures;

import com.networknt.schema.Schema;
import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// Replays complete fixture turns against one packaged language-server process.
final class LspRuntimeReplay {
  private static final int SERVE_COMMAND_INDEX = 5;
  private static final int REQUIRED_SERVE_COMMAND_SIZE = SERVE_COMMAND_INDEX + 1;
  private static final ObjectMapper JSON = new ObjectMapper();

  /// Whether this replay tracks the expected ledger created by the packaged serve command.
  enum ServeMode {
    TRACK_EXPECTED_LEDGER,
    IGNORE_EXPECTED_LEDGER
  }

  private LspRuntimeReplay() {}

  /// Compares each turn while allowing independently ordered responses to complete.
  static void run(Path repository, Path fixture, Path site, List<String> command, Duration timeout)
      throws IOException, InterruptedException {
    run(repository, fixture, site, command, timeout, LspRuntimeProcess.Observation.DISABLED);
  }

  /// Replays a case while observing the packaged server's operation entries.
  static void run(Path repository, Path fixture, Path site, List<String> command, Duration timeout,
      LspRuntimeProcess.Observation observation) throws IOException, InterruptedException {
    run(repository, fixture, site, command, timeout, observation, UnaryOperator.identity());
  }

  /// Replays a case, holding the server to each expected line as `expected` rewrites it, so a
  /// server that answers one message otherwise, as `ae serve` answers `initialize`, replays the
  /// cases of another.
  static void run(Path repository, Path fixture, Path site, List<String> command, Duration timeout,
      LspRuntimeProcess.Observation observation, UnaryOperator<String> expected)
      throws IOException, InterruptedException {
    run(repository, fixture, site, command, timeout, observation, expected, (_, _) -> {});
  }

  /// Observes actual messages only after their complete turn has passed comparison.
  interface TurnObserver {
    void accept(LspRuntimeCases.Turn turn, List<String> actual) throws IOException;
  }

  static void run(Path repository, Path fixture, Path site, List<String> command, Duration timeout,
      LspRuntimeProcess.Observation observation, UnaryOperator<String> expected, TurnObserver observer)
      throws IOException, InterruptedException {
    ServeMode serveMode =
        command.size() >= REQUIRED_SERVE_COMMAND_SIZE
                && command.get(SERVE_COMMAND_INDEX).equals("serve")
            ? ServeMode.TRACK_EXPECTED_LEDGER
            : ServeMode.IGNORE_EXPECTED_LEDGER;
    run(repository, fixture, site, command, timeout, observation, expected, observer, serveMode);
  }

  static void run(Path repository, Path fixture, Path site, List<String> command, Duration timeout,
      LspRuntimeProcess.Observation observation, UnaryOperator<String> expected, TurnObserver observer,
      ServeMode serveMode) throws IOException, InterruptedException {
    boolean trackExpectedLedger = serveMode == ServeMode.TRACK_EXPECTED_LEDGER;
    Path fixtures = FixtureRoots.resolve(repository, "engine/conformance/fixtures");
    JsonNode scenario = LspRuntimeCases.materialize(fixtures, fixture, site);
    Path expectedSite = site.resolveSibling(site.getFileName() + "-expected");
    LspRuntimeCases.materialize(fixtures, fixture, expectedSite);
    Path expectedLedger = expectedSite.resolve(".ae/jobs/serve-1");
    if (trackExpectedLedger) {
      Files.createDirectories(expectedLedger.getParent());
      Files.createFile(expectedLedger);
    }
    List<LspRuntimeCases.Turn> turns = LspRuntimeCases.turns(fixture, site, scenario).stream()
        .map(turn -> new LspRuntimeCases.Turn(turn.client(), turn.server().stream().map(expected).toList(),
            turn.disk(), turn.compile(), turn.legacyRetained()))
        .toList();
    boolean legacy = turns.stream().anyMatch(turn -> turn.legacyRetained().isPresent());
    var schema = ContractSchemas.load(repository, "lsp-elements.schema.json");
    if (!schema.findings().isEmpty() || schema.loaded().isEmpty()) {
      throw new IOException("cannot load elements schema: " + schema.findings());
    }
    String idPrefix = uniquePrefix(turns);
    boolean firstBarrier = true;
    boolean exited = false;
    boolean shutdown = false;
    int controlledGeneration = 0;

    try (Closeable _ = () -> {
          if (trackExpectedLedger) Files.deleteIfExists(expectedLedger);
          requireUnchanged(expectedSite, site);
        };
        var process = new LspRuntimeProcess(command, site, timeout,
            legacy && observation != LspRuntimeProcess.Observation.ISOLATED
                ? LspRuntimeProcess.Observation.REQUIRED : observation,
            legacy || observation == LspRuntimeProcess.Observation.ISOLATED
                ? compileChild(command, observation == LspRuntimeProcess.Observation.ISOLATED) : null,
            legacy)) {
      LspOperationObserver.Child child = null;
      if (legacy) {
        child = process.compileControl().awaitChild();
        child.release();
      }
      for (int index = 0; index < turns.size(); index++) {
        var turn = turns.get(index);
        try {
          LspRuntimeCases.applyDisk(site, turn.disk());
          LspRuntimeCases.applyDisk(expectedSite, turn.disk());
          if (turn.legacyRetained().isPresent()) {
            var control = turn.legacyRetained().orElseThrow();
            String id = idPrefix + "legacy_" + index;
            var controlledChild = requiredChild(child);
            controlledChild.holdNextCheckpoint();
            process.sendAll(List.of(request(id, "ae/elements")));
            var checkpoint = controlledChild.replaceCheckpoint(new LspOperationObserver.Child.Selection(
                control.bindingNumber(), control.authoringDeclarations(), control.inputsCaptured()));
            controlledGeneration = checkpoint.generation();
            JsonNode response = JSON.readTree(read(process));
            if (!response.path("id").asString().equals(id) || !response.has("result")) {
              throw new IOException("invalid checkpoint probe response: " + response);
            }
          }
          boolean fresh = child != null && controlledGeneration > 0 && turn.compile() && turn.client().isEmpty();
          if (fresh) {
            var controlledChild = requiredChild(child);
            controlledChild.holdNextCompilerEntry();
            String uri = JSON.writeValueAsString(site.resolve("ae.lock").toUri().toASCIIString());
            process.sendAll(List.of("{\"jsonrpc\":\"2.0\",\"method\":\"workspace/didChangeWatchedFiles\","
                + "\"params\":{\"changes\":[{\"type\":2,\"uri\":" + uri + "}]}}"));
            controlledChild.awaitCompilerEntry();
          }
          if (child != null && hasMethod(turn.client(), "exit")) {
            child.expectFrontTermination();
          }
          process.sendAll(turn.client());
          boolean initial = firstBarrier && turn.compile() && turn.server().isEmpty() && initializedOnly(turn.client());
          String expectedInitial =
              initial ? LspRuntimeInitialSnapshot.of(repository, expectedSite, LspRuntimeCases.selected(scenario)) : "";
          List<String> actual = compareTurn(process, turn, idPrefix + index, expectedInitial, schema.loaded().orElseThrow().schema(), timeout);
          if (fresh) {
            String id = idPrefix + "fresh_" + index;
            var controlledChild = requiredChild(child);
            controlledChild.holdNextCheckpoint();
            process.sendAll(List.of(request(id, "ae/elements")));
            controlledChild.verifyFreshCheckpoint(controlledGeneration);
            JsonNode response = JSON.readTree(read(process));
            if (!response.path("id").asString().equals(id) || !response.has("result")) {
              throw new IOException("invalid fresh checkpoint probe response: " + response);
            }
            controlledGeneration = 0;
          }
          observer.accept(turn, actual);
          if (trackExpectedLedger && hasMethod(turn.client(), "exit")) {
            shutdown |= hasMethod(turn.client(), "shutdown");
            process.requireExit(shutdown ? 0 : 1);
            Files.delete(expectedLedger);
          }
          requireUnchanged(expectedSite, site);
          firstBarrier &= !turn.compile();
          exited |= hasMethod(turn.client(), "exit");
          shutdown |= hasMethod(turn.client(), "shutdown");
        } catch (IOException failure) {
          throw new IOException(fixture.getFileName() + " turn " + (index + 1) + ": " + failure.getMessage(), failure);
        }
      }
      if (!exited) {
        if (!shutdown) {
          String id = idPrefix + "shutdown";
          process.sendAll(List.of(request(id, "shutdown")));
          LspRuntimeComparison.requireEqual("{\"jsonrpc\":\"2.0\",\"id\":\"" + id + "\",\"result\":null}", read(process));
          shutdown = true;
        }
        if (child != null) {
          child.expectFrontTermination();
        }
        process.sendAll(List.of("{\"jsonrpc\":\"2.0\",\"method\":\"exit\"}"));
      }
      process.requireExit(shutdown ? 0 : 1);
    }
  }

  private static LspOperationObserver.Child requiredChild(LspOperationObserver.Child child) throws IOException {
    if (child == null) {
      throw new IOException("checkpoint control requires a compile child");
    }
    return child;
  }

  /// Pins the exact modular compile command selected by the packaged front.
  static LspOperationObserver.DescendantLaunch compileChild(List<String> command, boolean includeWorker)
      throws IOException {
    if (command.size() < 6 || !command.get(1).equals("--module-path")
        || !command.get(3).equals("--module") || !command.get(5).equals("serve")) {
      throw new IOException("legacy replay requires the packaged serve command");
    }
    var child = new ArrayList<>(command.subList(0, 5));
    child.set(4, "org.assemblyengine.cli/org.assemblyengine.cli.ServeChild");
    child.add("compile");
    child.addAll(command.subList(6, command.size()));
    var commands = new ArrayList<List<String>>();
    commands.add(child);
    if (includeWorker) {
      var worker = new ArrayList<>(child.subList(0, 5));
      worker.addAll(1, List.of("--add-modules", "ALL-DEFAULT", "--enable-native-access=org.assemblyengine.cli"));
      worker.add("worker");
      commands.add(worker);
    }
    return new LspOperationObserver.DescendantLaunch("org.assemblyengine.cli.ChildLauncher#start",
        "org.assemblyengine.cli.ServeChild", commands);
  }

  /// Compares the site with an independent copy receiving only declared disk changes.
  private static void requireUnchanged(Path expected, Path actual) throws IOException {
    var wanted = LspRuntimeCases.contents(expected);
    var received = LspRuntimeCases.contents(actual);
    if (!wanted.equals(received)) {
      throw new IOException("site contents changed; expected " + wanted + ", got " + received);
    }
  }

  /// Collects every expected message and validates the uniquely identified barrier response.
  private static List<String> compareTurn(LspRuntimeProcess process, LspRuntimeCases.Turn turn, String id,
      String initial, Schema schema, Duration timeout) throws IOException, InterruptedException {
    long deadline = System.nanoTime() + timeout.toNanos();
    int attempts = 0;
    String probe = id + "_" + attempts;
    if (turn.compile()) {
      process.sendAll(List.of(request(probe, "ae/elements")));
    }
    var actual = new ArrayList<String>();
    boolean barrier = !turn.compile();
    while (actual.size() < turn.server().size() || !barrier) {
      String message = read(process);
      LspRuntimeComparison.requireEqual(message, message);
      JsonNode value = JSON.readTree(message);
      if (value.path("id").asString().equals(probe)) {
        if (barrier) {
          throw new IOException("duplicate barrier response: " + message);
        }
        boolean pending = validateBarrier(value, probe, initial, schema);
        if (pending) {
          if (System.nanoTime() - deadline >= 0) {
            throw new IOException("initial compile barrier timed out");
          }
          probe = id + "_" + ++attempts;
          process.sendAll(List.of(request(probe, "ae/elements")));
        } else {
          barrier = true;
        }
      } else {
        actual.add(message);
        if (actual.size() > turn.server().size()) {
          throw new IOException("unexpected frame: " + message);
        }
      }
    }
    LspRuntimeComparison.requireTurn(turn.server(), actual);
    return List.copyOf(actual);
  }

  /// Checks the complete barrier envelope and, for a clean initial compile, its identity.
  private static boolean validateBarrier(JsonNode message, String id, String initial, Schema schema) throws IOException {
    if (!message.isObject() || message.size() != 3 || !message.path("jsonrpc").asString().equals("2.0")
        || !message.path("id").asString().equals(id) || !message.has("result")) {
      throw new IOException("invalid barrier response: " + message);
    }
    JsonNode result = message.path("result");
    var violations = schema.validate(result);
    if (!violations.isEmpty()) {
      throw new IOException("invalid barrier result: " + violations);
    }
    if (!initial.isEmpty() && result.path("snapshot").isNull() && result.path("stale").asBoolean()
        && result.path("versions").isEmpty() && result.path("elements").isEmpty()) {
      return true;
    }
    if (!initial.isEmpty() && (!result.path("snapshot").asString().equals(initial)
        || result.path("stale").asBoolean(true) || !result.path("versions").isEmpty())) {
      throw new IOException("initial barrier expected clean snapshot " + initial + ", got " + result);
    }
    return false;
  }

  private static String read(LspRuntimeProcess process) throws IOException, InterruptedException {
    return process.read().orElseThrow(() -> new IOException("server stdout closed before expected output"));
  }

  private static String request(String id, String method) {
    return "{\"jsonrpc\":\"2.0\",\"id\":\"" + id + "\",\"method\":\"" + method + "\"}";
  }

  private static String uniquePrefix(List<LspRuntimeCases.Turn> turns) {
    String prefix = "__ae_runtime_barrier_";
    String all = turns.toString();
    while (all.contains(prefix)) {
      prefix += "_";
    }
    return prefix;
  }

  private static boolean initializedOnly(List<String> messages) throws IOException {
    return messages.size() == 1 && hasMethod(messages, "initialized");
  }

  /// Ignores malformed payloads while looking for valid lifecycle notifications.
  private static boolean hasMethod(List<String> messages, String method) {
    for (String message : messages) {
      try {
        if (JSON.readTree(message).path("method").asString().equals(method)) {
          return true;
        }
      } catch (tools.jackson.core.JacksonException _) {
        // Malformed client messages remain literal protocol inputs.
      }
    }
    return false;
  }
}
