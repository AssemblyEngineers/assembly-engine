package org.assemblyengine.build.fixtures;

import com.networknt.schema.Schema;
import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.UnaryOperator;
import tools.jackson.core.JacksonException;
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
  static void run(
      Path repository,
      Path fixture,
      Path site,
      List<String> command,
      Duration timeout,
      LspRuntimeProcess.Observation observation)
      throws IOException, InterruptedException {
    run(repository, fixture, site, command, timeout, observation, UnaryOperator.identity());
  }

  /// Replays a case, holding the server to each expected line as `expected` rewrites it, so a
  /// server that answers one message otherwise, as `ae serve` answers `initialize`, replays the
  /// cases of another.
  static void run(
      Path repository,
      Path fixture,
      Path site,
      List<String> command,
      Duration timeout,
      LspRuntimeProcess.Observation observation,
      UnaryOperator<String> expected)
      throws IOException, InterruptedException {
    run(repository, fixture, site, command, timeout, observation, expected, (_, _) -> {});
  }

  /// Observes actual messages only after their complete turn has passed comparison.
  interface TurnObserver {
    void accept(LspRuntimeCases.Turn turn, List<String> actual) throws IOException;
  }

  static void run(
      Path repository,
      Path fixture,
      Path site,
      List<String> command,
      Duration timeout,
      LspRuntimeProcess.Observation observation,
      UnaryOperator<String> expected,
      TurnObserver observer)
      throws IOException, InterruptedException {
    ServeMode serveMode =
        command.size() >= REQUIRED_SERVE_COMMAND_SIZE
                && command.get(SERVE_COMMAND_INDEX).equals("serve")
            ? ServeMode.TRACK_EXPECTED_LEDGER
            : ServeMode.IGNORE_EXPECTED_LEDGER;
    run(repository, fixture, site, command, timeout, observation, expected, observer, serveMode);
  }

  static void run(
      Path repository,
      Path fixture,
      Path site,
      List<String> command,
      Duration timeout,
      LspRuntimeProcess.Observation observation,
      UnaryOperator<String> expected,
      TurnObserver observer,
      ServeMode serveMode)
      throws IOException, InterruptedException {
    Path fixtures = FixtureRoots.resolve(repository, "engine/conformance/fixtures");
    JsonNode scenario = LspRuntimeCases.materialize(fixtures, fixture, site);
    boolean world = command.contains("--module") && Files.exists(site.resolve("site.ae"));
    if (world) FixtureWorld.stage(site);
    ReplaySite sites = ReplaySite.prepare(fixtures, fixture, site, serveMode, world);
    List<LspRuntimeCases.Turn> turns = expectedTurns(fixture, site, scenario, expected);
    boolean legacy = turns.stream().anyMatch(turn -> turn.legacyRetained().isPresent());
    var barrier = new CompileBarrier(elementsSchema(repository), timeout);
    String idPrefix = uniquePrefix(turns);

    // The final site comparison runs after process teardown, including on a failed replay.
    try (sites;
        var process = startProcess(command, site, timeout, observation, legacy)) {
      var checkpoints = new RetainedCheckpoints(process, legacy, Optional.empty());
      var session = new ReplaySession(process, sites, barrier, checkpoints, idPrefix);
      session.replayTurns(repository, fixture, scenario, turns, observer);
      session.finish();
    }
  }

  private static List<LspRuntimeCases.Turn> expectedTurns(
      Path fixture, Path site, JsonNode scenario, UnaryOperator<String> expected)
      throws IOException {
    return LspRuntimeCases.turns(fixture, site, scenario).stream()
        .map(turn ->
            new LspRuntimeCases.Turn(
                turn.client(),
                turn.server().stream().map(expected).toList(),
                turn.disk(),
                turn.compile(),
                turn.legacyRetained()))
        .toList();
  }

  private static Schema elementsSchema(Path repository) throws IOException {
    var schema = ContractSchemas.load(repository, "lsp-elements.schema.json");
    if (!schema.findings().isEmpty() || schema.loaded().isEmpty()) {
      throw new IOException("cannot load elements schema: " + schema.findings());
    }
    return schema.loaded().orElseThrow().schema();
  }

  private static LspRuntimeProcess startProcess(
      List<String> command,
      Path site,
      Duration timeout,
      LspRuntimeProcess.Observation observation,
      boolean legacy)
      throws IOException {
    boolean isolated = observation == LspRuntimeProcess.Observation.ISOLATED;
    var mode = legacy && !isolated ? LspRuntimeProcess.Observation.REQUIRED : observation;
    var descendants = legacy || isolated ? compileChild(command, isolated) : null;
    return new LspRuntimeProcess(command, site, timeout, mode, descendants, legacy);
  }

  /// Owns the independent expectation for the site through both normal exit and failure.
  private record ReplaySite(Path actual, Path expected, Optional<Path> ledger)
      implements Closeable {
    static ReplaySite prepare(
        Path fixtures, Path fixture, Path actual, ServeMode mode, boolean world)
        throws IOException {
      Path expected = actual.resolveSibling(actual.getFileName() + "-expected");
      LspRuntimeCases.materialize(fixtures, fixture, expected);
      if (world) FixtureWorld.stage(expected);
      if (mode != ServeMode.TRACK_EXPECTED_LEDGER) {
        return new ReplaySite(actual, expected, Optional.empty());
      }
      Path ledger = expected.resolve(world ? ".ae-world/jobs/serve-1" : ".ae/jobs/serve-1");
      if (!world) {
        Files.createDirectories(ledger.getParent());
        Files.createFile(ledger);
      }
      return new ReplaySite(actual, expected, Optional.of(ledger));
    }

    void applyDisk(JsonNode disk) throws IOException {
      if (Files.exists(expected.resolve("world.ae"))) {
        var projected = JSON.createObjectNode();
        disk.properties()
            .forEach(
                entry -> projected.set(FixtureWorld.visible(entry.getKey()), entry.getValue()));
        disk = projected;
      }
      LspRuntimeCases.applyDisk(actual, disk);
      LspRuntimeCases.applyDisk(expected, disk);
    }

    void verify() throws IOException {
      var wanted = LspRuntimeCases.contents(expected);
      var received = LspRuntimeCases.contents(actual);
      if (!wanted.equals(received)) {
        throw new IOException("site contents changed; expected " + wanted + ", got " + received);
      }
    }

    @Override
    public void close() throws IOException {
      if (ledger.isPresent()) {
        Files.deleteIfExists(ledger.orElseThrow());
      }
      verify();
    }
  }

  /// Drives all turns against the same front and remembers the lifecycle the fixture has requested.
  private static final class ReplaySession {
    private final LspRuntimeProcess process;
    private final ReplaySite sites;
    private final CompileBarrier barrier;
    private RetainedCheckpoints checkpoints;
    private final String idPrefix;
    private final WorldTranscript projection = new WorldTranscript();
    private boolean firstBarrier = true;
    private boolean exited;
    private boolean shutdown;

    ReplaySession(
        LspRuntimeProcess process,
        ReplaySite sites,
        CompileBarrier barrier,
        RetainedCheckpoints checkpoints,
        String idPrefix) {
      this.process = process;
      this.sites = sites;
      this.barrier = barrier;
      this.checkpoints = checkpoints;
      this.idPrefix = idPrefix;
    }

    void replayTurns(
        Path repository,
        Path fixture,
        JsonNode scenario,
        List<LspRuntimeCases.Turn> turns,
        TurnObserver observer)
        throws IOException, InterruptedException {
      for (int index = 0; index < turns.size(); index++) {
        try {
          replayTurn(repository, scenario, turns.get(index), index, observer);
        } catch (IOException failure) {
          throw new IOException(
              fixture.getFileName() + " turn " + (index + 1) + ": " + failure.getMessage(),
              failure);
        }
      }
    }

    private void replayTurn(
        Path repository,
        JsonNode scenario,
        LspRuntimeCases.Turn turn,
        int index,
        TurnObserver observer)
        throws IOException, InterruptedException {
      sites.applyDisk(turn.disk());
      if (turn.legacyRetained().isPresent()) {
        checkpoints.replace(turn.legacyRetained().orElseThrow(), idPrefix + "legacy_" + index);
      }
      boolean fresh = checkpoints.requiresFreshCompile(turn);
      if (fresh) {
        checkpoints.triggerFreshCompile(sites.actual().resolve("world.lock"));
      }
      boolean exit = hasMethod(turn.client(), "exit");
      if (exit) {
        checkpoints.expectFrontTermination();
      }
      if (Files.exists(sites.expected().resolve("world.ae"))) {
        turn = projection.project(repository, sites.expected(), sites.actual(), scenario, turn);
      }
      process.sendAll(turn.client());
      String initial = expectedInitialSnapshot(repository, scenario, turn);
      List<String> actual = barrier.compareTurn(process, turn, idPrefix + index, initial);
      if (sites.ledger().isPresent()
          && turn.server().stream()
              .anyMatch(line -> JSON.readTree(line).path("result").has("capabilities"))) {
        Path ledger = sites.ledger().orElseThrow();
        if (!Files.exists(ledger)) {
          Files.createDirectories(ledger.getParent());
          Files.createFile(ledger);
        }
        checkpoints = checkpoints.afterInitialization();
      }
      if (fresh) {
        checkpoints.verifyFreshCheckpoint(idPrefix + "fresh_" + index);
      }
      observer.accept(turn, actual);

      shutdown |= hasMethod(turn.client(), "shutdown");
      if (exit && sites.ledger().isPresent()) {
        // The ledger belongs to the live front. Compare its removal only after confirmed exit.
        process.requireExit(exitStatus());
        Files.deleteIfExists(sites.ledger().orElseThrow());
      }
      sites.verify();
      firstBarrier &= !turn.compile();
      exited |= exit;
    }

    private String expectedInitialSnapshot(
        Path repository, JsonNode scenario, LspRuntimeCases.Turn turn) throws IOException {
      if (firstBarrier
          && turn.compile()
          && turn.server().isEmpty()
          && turn.client().size() == 1
          && hasMethod(turn.client(), "initialized")) {
        return LspRuntimeInitialSnapshot.of(
            repository, sites.expected(), LspRuntimeCases.selected(scenario));
      }
      return "";
    }

    void finish() throws IOException, InterruptedException {
      if (!exited) {
        if (!shutdown) {
          String id = idPrefix + "shutdown";
          process.sendAll(List.of(request(id, "shutdown")));
          LspRuntimeComparison.requireEqual(
              "{\"jsonrpc\":\"2.0\",\"id\":\"" + id + "\",\"result\":null}", read(process));
          shutdown = true;
        }
        checkpoints.expectFrontTermination();
        process.sendAll(List.of("{\"jsonrpc\":\"2.0\",\"method\":\"exit\"}"));
      }
      process.requireExit(exitStatus());
    }

    private int exitStatus() {
      return shutdown ? 0 : 1;
    }
  }

  /// Keeps the observed child and the modified checkpoint generation paired until recovery.
  private static final class RetainedCheckpoints {
    private final LspRuntimeProcess process;
    private final Optional<LspOperationObserver.Child> child;
    private final boolean legacy;
    private int modifiedGeneration;

    private RetainedCheckpoints(
        LspRuntimeProcess process, boolean legacy, Optional<LspOperationObserver.Child> child) {
      this.process = process;
      this.legacy = legacy;
      this.child = child;
    }

    RetainedCheckpoints afterInitialization() throws IOException, InterruptedException {
      if (!legacy) return this;
      var child = process.compileControl().awaitChild();
      child.release();
      return new RetainedCheckpoints(process, false, Optional.of(child));
    }

    void replace(LspRuntimeCases.LegacyRetained control, String id)
        throws IOException, InterruptedException {
      var controlledChild = requiredChild();
      controlledChild.holdNextCheckpoint();
      process.sendAll(List.of(request(id, "ae/elements")));
      var checkpoint =
          controlledChild.replaceCheckpoint(
              new LspOperationObserver.Child.Selection(
                  control.bindingNumber(),
                  control.authoringDeclarations(),
                  control.inputsCaptured()));
      modifiedGeneration = checkpoint.generation();
      requireProbeResponse(id, "checkpoint");
    }

    boolean requiresFreshCompile(LspRuntimeCases.Turn turn) {
      return child.isPresent()
          && modifiedGeneration > 0
          && turn.compile()
          && turn.client().isEmpty();
    }

    void triggerFreshCompile(Path lock) throws IOException, InterruptedException {
      var controlledChild = requiredChild();
      controlledChild.holdNextCompilerEntry();
      String uri = JSON.writeValueAsString(lock.toUri().toASCIIString());
      process.sendAll(
          List.of(
              "{\"jsonrpc\":\"2.0\",\"method\":\"workspace/didChangeWatchedFiles\","
                  + "\"params\":{\"changes\":[{\"type\":2,\"uri\":"
                  + uri
                  + "}]}}"));
      controlledChild.awaitCompilerEntry();
    }

    void verifyFreshCheckpoint(String id) throws IOException, InterruptedException {
      var controlledChild = requiredChild();
      controlledChild.holdNextCheckpoint();
      process.sendAll(List.of(request(id, "ae/elements")));
      controlledChild.verifyFreshCheckpoint(modifiedGeneration);
      requireProbeResponse(id, "fresh checkpoint");
      modifiedGeneration = 0;
    }

    void expectFrontTermination() throws IOException, InterruptedException {
      if (child.isPresent()) {
        child.orElseThrow().expectFrontTermination();
      }
    }

    private LspOperationObserver.Child requiredChild() throws IOException {
      return child.orElseThrow(
          () -> new IOException("checkpoint control requires a compile child"));
    }

    private void requireProbeResponse(String id, String probe)
        throws IOException, InterruptedException {
      JsonNode response = JSON.readTree(read(process));
      if (!response.path("id").asString().equals(id) || !response.has("result")) {
        throw new IOException(
            "invalid "
                + probe
                + " probe response: expected result for "
                + id
                + ", got "
                + response);
      }
    }
  }

  /// Pins the exact modular compile command selected by the packaged front.
  static LspOperationObserver.DescendantLaunch compileChild(
      List<String> command, boolean includeWorker) throws IOException {
    if (command.size() < 6
        || !command.get(1).equals("--module-path")
        || !command.get(3).equals("--module")
        || !command.get(5).equals("serve")) {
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
      worker.addAll(
          1,
          List.of("--add-modules", "ALL-DEFAULT", "--enable-native-access=org.assemblyengine.cli"));
      worker.add("worker");
      commands.add(worker);
    }
    return new LspOperationObserver.DescendantLaunch(
        "org.assemblyengine.cli.ChildLauncher#start",
        "org.assemblyengine.cli.ServeChild",
        commands);
  }

  /// Collects fixture output while correlating compile replies to a distinct probe ID.
  private record CompileBarrier(Schema schema, Duration timeout) {
    List<String> compareTurn(
        LspRuntimeProcess process, LspRuntimeCases.Turn turn, String id, String initial)
        throws IOException, InterruptedException {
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
          if (initialPending(validateBarrier(value, probe), initial)) {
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

    private JsonNode validateBarrier(JsonNode message, String id) throws IOException {
      if (!message.isObject()
          || message.size() != 3
          || !message.path("jsonrpc").asString().equals("2.0")
          || !message.path("id").asString().equals(id)
          || !message.has("result")) {
        throw new IOException(
            "invalid barrier response: expected JSON-RPC result for " + id + ", got " + message);
      }
      JsonNode result = message.path("result");
      var violations = schema.validate(result);
      if (!violations.isEmpty()) {
        throw new IOException("invalid barrier result: " + violations);
      }
      return result;
    }

    /// Only the pre-compile result may delay a barrier that requires an initial snapshot.
    private static boolean initialPending(JsonNode result, String initial) throws IOException {
      if (initial.isEmpty()) {
        return false;
      }
      if (result.path("snapshot").isNull()
          && result.path("stale").asBoolean()
          && result.path("versions").isEmpty()
          && result.path("elements").isEmpty()) {
        return true;
      }
      if (!result.path("snapshot").asString().equals(initial)
          || result.path("stale").asBoolean(true)
          || !result.path("versions").isEmpty()) {
        throw new IOException(
            "initial barrier expected clean snapshot " + initial + ", got " + result);
      }
      return false;
    }
  }

  private static String read(LspRuntimeProcess process) throws IOException, InterruptedException {
    return process
        .read()
        .orElseThrow(() -> new IOException("server stdout closed before expected output"));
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

  /// Ignores malformed payloads while looking for valid lifecycle notifications.
  private static boolean hasMethod(List<String> messages, String method) {
    for (String message : messages) {
      try {
        if (JSON.readTree(message).path("method").asString().equals(method)) {
          return true;
        }
      } catch (JacksonException _) {
        // Malformed client messages remain literal protocol inputs.
      }
    }
    return false;
  }
}
