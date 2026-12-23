package org.assemblyengine.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.workspace.BoundSnapshot;
import org.assemblyengine.workspace.CheckpointCodec;
import org.assemblyengine.workspace.EditorContext;
import org.assemblyengine.workspace.Workspace;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The language server as the compile process of `ae serve`: it begins from the parameters of an
/// `initialize` the front answered and writes no answer to it, answers every other request as `ae
/// lsp` does, and tells the front when each compile starts and ends, what a bound compile retains,
/// and whether the open documents wait for their text.
class CompileProcessTest {
  private static final Path FIXTURE =
      Path.of(System.getProperty("assembly.fixtureRoot"), "plan-directory", "one-box");
  private static final int WAIT_SECONDS = 10;

  @TempDir Path site;

  private final Channel channel = new Channel();
  private final ExecutorService sessionThreads = Executors.newSingleThreadExecutor();
  private FutureTask<Integer> status;

  /// The front's end of the pipe, as the test plays it: inputs it hands, and what it was sent and
  /// told, in order.
  private static final class Channel implements CompileChannel {
    // Each element is one input, or none for the end of the pipe.
    private final BlockingQueue<List<Input>> inputs = new LinkedBlockingQueue<>();
    private final List<String> events = new CopyOnWriteArrayList<>();
    private final List<String> identities = new CopyOnWriteArrayList<>();
    private final List<JsonObject> snapshots = new CopyOnWriteArrayList<>();
    private final Object activity = new Object();

    private void record(String event) {
      synchronized (activity) {
        events.add(event);
        activity.notifyAll();
      }
    }

    private void processEnded() {
      synchronized (activity) {
        activity.notifyAll();
      }
    }

    @Override
    public Optional<Input> take() throws IOException {
      try {
        return inputs.take().stream().findFirst();
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        throw new IOException(interrupted);
      }
    }

    @Override
    public void close() {
      inputs.add(List.of());
    }

    @Override
    public void send(JsonObject message) {
      record("send " + json(message));
    }

    @Override
    public void compileStarted(CompileChannel.Started started) {
      synchronized (activity) {
        started.identity().ifPresent(identities::add);
        record(
            "started "
                + started.run()
                + " "
                + new TreeMap<>(started.versions())
                + (started.identity().isPresent() ? " identified" : ""));
      }
    }

    @Override
    public void compileEnded(int run) {
      record("ended " + run);
    }

    @Override
    public void compiled(int compile) {
      record("compiled " + compile);
    }

    @Override
    public void published(String path, Diagnostics diagnostics) {
      record("published " + path + " " + diagnostics);
    }

    @Override
    public void prepareBound(int compile, String snapshot, JsonObject retained) {
      recordSnapshot("prepare " + compile + " " + snapshot.length(), retained);
    }

    @Override
    public void resourceFailed(int compile, String snapshot, Map<String, Integer> versions) {
      record("resource " + compile + " " + snapshot + " " + new TreeMap<>(versions));
    }

    @Override
    public void bound(int compile, String snapshot, JsonObject retained) {
      recordSnapshot("bound " + compile + " " + snapshot.length(), retained);
    }

    private void recordSnapshot(String event, JsonObject retained) {
      // A test that sees the report must also see the corresponding retained data.
      synchronized (activity) {
        snapshots.add(retained);
        record(event);
      }
    }

    @Override
    public void accepted(JsonObject buffer) {
      record("accepted " + json(buffer));
    }

    @Override
    public void closed(String path) {
      record("closed " + path);
    }

    @Override
    public void context(JsonObject context) {
      record("context " + json(context));
    }

    @Override
    public void unblocked() {
      record("unblocked");
    }

    @Override
    public void resynchronization(Resynchronization state) {
      record("resynchronization " + state);
    }

    @Override
    public void resynchronizationTaken(Resynchronization state) {
      record("resynchronization " + state);
    }
  }

  @Test
  void preparationReportsCapturedVersionsAndAbortsBeforeTransfer() {
    var snapshot = new BoundSnapshot("B", Map.of("a.ae", 7), Map.of(), List.of());
    var reports =
        new CompileProcess.Reports(
            channel,
            _ -> {
              throw new CheckpointCodec.ResourceFailure();
            });

    assertThrows(CheckpointCodec.ResourceFailure.class, () -> reports.prepareBound(2, snapshot));
    assertEquals(List.of("resource 2 B {a.ae=7}"), channel.events);
    assertTrue(channel.snapshots.isEmpty());
  }

  @Test
  void invalidCheckpointIsNotReportedAsResourceFailure() {
    var snapshot = new BoundSnapshot("B", Map.of(), Map.of(), List.of());
    var reports =
        new CompileProcess.Reports(
            channel,
            _ -> {
              throw new IllegalStateException("invalid checkpoint");
            });
    assertThrows(IllegalStateException.class, () -> reports.prepareBound(2, snapshot));
    assertTrue(channel.events.isEmpty());
  }

  private static String json(JsonValue value) {
    return new String(CanonicalJson.write(value), StandardCharsets.UTF_8);
  }

  @BeforeEach
  void copySite() throws IOException {
    Files.copy(FIXTURE.resolve("site.ae"), site.resolve("site.ae"));
    Files.copy(FIXTURE.resolve("floor.ae"), site.resolve("floor.ae"));
  }

  private void startProcess(Callable<Integer> run) {
    status =
        new FutureTask<>(run) {
          @Override
          protected void done() {
            channel.processEnded();
          }
        };
    sessionThreads.execute(status);
  }

  @AfterEach
  void stopProcess() throws Exception {
    try {
      endThePipe();
    } finally {
      sessionThreads.shutdownNow();
      assertTrue(
          sessionThreads.awaitTermination(WAIT_SECONDS, TimeUnit.SECONDS),
          "compile session did not terminate");
    }
  }

  private void endThePipe() throws Exception {
    if (status != null) {
      FutureTask<Integer> ending = status;
      status = null;
      channel.close();
      ending.get(WAIT_SECONDS, TimeUnit.SECONDS);
    }
  }

  private void hand(String message) {
    channel.inputs.add(
        List.of(new CompileChannel.Message(message.getBytes(StandardCharsets.UTF_8))));
  }

  /// Whether the client had sent `initialized` when the session began.
  private enum Begun {
    INITIALIZED,
    NOT_INITIALIZED
  }

  private void begin(Begun started) {
    begin(started, JsonNull.NULL);
  }

  /// Begins the session from a seed, or from none for a JSON null.
  private void begin(Begun started, JsonValue seed) {
    String params = "{\"rootUri\":\"" + site.toUri().toString().replaceAll("/$", "") + "\"}";
    sendBegin(new CompileChannel.Begin(value(params), started == Begun.INITIALIZED, seed));
  }

  private void sendBegin(CompileChannel.Begin begin) {
    if (status == null) {
      startProcess(() -> LspServer.compile(channel, EditorInputs.NONE));
    }
    channel.inputs.add(List.of(begin));
  }

  @Test
  void compileNumberIsReportedBeforeStatusIsSent() throws Exception {
    String params =
        "{\"rootUri\":\""
            + site.toUri().toString().replaceAll("/$", "")
            + "\",\"capabilities\":{\"experimental\":{\"ae\":{\"status\":true}}}}";
    sendBegin(new CompileChannel.Begin(value(params), true, JsonNull.NULL));
    List<String> events = await("send {\"jsonrpc\":\"2.0\",\"method\":\"ae/status\"");
    int compiled = events.indexOf("compiled 1");
    int sent =
        events.indexOf(
            events.stream()
                .filter(e -> e.contains("\"method\":\"ae/status\""))
                .findFirst()
                .orElseThrow());
    assertTrue(compiled >= 0 && compiled < sent, events.toString());
  }

  private static JsonValue value(String text) {
    return ((ReadResult.Accepted) CanonicalJson.readValue(text.getBytes(StandardCharsets.UTF_8)))
        .value();
  }

  /// Waits until an event that starts with `prefix` has been recorded, and returns every event.
  private List<String> await(String prefix) throws Exception {
    return awaitEvent(event -> event.startsWith(prefix), "starts with " + prefix);
  }

  private List<String> awaitEvent(Predicate<String> wanted, String description) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
    synchronized (channel.activity) {
      while (true) {
        List<String> events = List.copyOf(channel.events);
        if (status.isDone()) {
          throw new AssertionError(
              "compile session ended with status "
                  + status.get()
                  + " waiting for "
                  + description
                  + ": "
                  + events);
        }
        if (events.stream().anyMatch(wanted)) {
          return events;
        }
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0) {
          throw new AssertionError("no event " + description + ": " + events);
        }
        TimeUnit.NANOSECONDS.timedWait(channel.activity, remaining);
      }
    }
  }

  @Test
  void aBegunSessionWritesNoInitializeAnswerAndReportsItsCompileBeforeAnswering() throws Exception {
    begin(Begun.INITIALIZED);

    hand("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ae/elements\"}");

    List<String> events = await("send {\"id\":1,");
    assertFalse(
        events.stream().anyMatch(event -> event.contains("capabilities")), events.toString());
    int answer =
        events.indexOf(
            events.stream().filter(e -> e.startsWith("send {\"id\":1,")).findFirst().orElseThrow());
    assertEquals(
        List.of("started 1 {} identified", "ended 1", "prepare 1 64", "compiled 1"),
        events.subList(0, 4));
    assertTrue(answer > 3, events.toString());
  }

  @Test
  void printIgnoresUnknownTargetAndPositionMembers() throws Exception {
    begin(Begun.INITIALIZED);
    hand(
        print(
            1,
            "{\"path\":\"floor.ae\",\"start\":{\"line\":0,\"character\":0}}",
            "block",
            "\"minecraft:stone\"",
            ""));
    hand(
        print(
            2,
            "{\"path\":\"floor.ae\",\"start\":{\"line\":0,\"character\":0,\"future\":true},\"future\":1}",
            "block",
            "\"minecraft:stone\"",
            ""));
    hand(print(3, "{\"group\":\"missing\"}", "x", "null", ""));
    hand(print(4, "{\"group\":\"missing\",\"future\":true}", "x", "null", ""));

    List<String> events = await("send {\"id\":2,");
    String ordinary =
        events.stream()
            .filter(event -> event.startsWith("send {\"id\":1,"))
            .findFirst()
            .orElseThrow();
    String extended =
        events.stream()
            .filter(event -> event.startsWith("send {\"id\":2,"))
            .findFirst()
            .orElseThrow();

    assertEquals(ordinary.replace("\"id\":1,", "\"id\":2,"), extended);
    assertPrintError(3, "Unknown group", "{\"group\":\"missing\"}");
    assertPrintError(4, "Unknown group", "{\"group\":\"missing\"}");
  }

  @Test
  void printRejectsChangedFileBeforeUnknownElement() throws Exception {
    begin(Begun.INITIALIZED);
    hand("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ae/elements\"}");
    await("send {\"id\":1,");
    hand(
        "{\"jsonrpc\":\"2.0\",\"method\":\"textDocument/didOpen\",\"params\":{\"textDocument\":{\"uri\":\""
            + site.resolve("floor.ae").toUri()
            + "\",\"languageId\":\"ae\",\"version\":2,\"text\":\"cells floor {\\n\"}}}");
    hand(
        "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ae/workspace/print\",\"params\":{\"target\":{\"path\":\"floor.ae\",\"start\":{\"line\":9,\"character\":0}},\"member\":\"missing\",\"value\":null}}");
    assertPrintError(2, "Content modified");
  }

  @Test
  void printReturnsCanonicalEditAndRefusals() throws Exception {
    begin(Begun.INITIALIZED);
    hand(
        "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ae/workspace/print\",\"params\":{\"target\":{\"path\":\"floor.ae\",\"start\":{\"line\":0,\"character\":0}},\"member\":\"block\",\"value\":\"minecraft:stone\"}}");
    hand(
        "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ae/workspace/print\",\"params\":{\"target\":{\"group\":\"missing\"},\"member\":\"x\",\"value\":null}}");
    List<String> events = await("send {\"id\":1,");
    assertTrue(
        events.stream()
            .anyMatch(event ->
                event.contains("\"id\":1,")
                    && event.contains("\"documentChanges\"")
                    && event.contains("\"text\":\"\\\"minecraft:stone\\\"\"")
                    && event.contains("\"version\":null")),
        events.toString());
    assertPrintError(2, "Unknown group", "{\"group\":\"missing\"}");
  }

  @Test
  void printValidatesParametersBeforeSnapshotAndMemberRefusals() throws Exception {
    begin(Begun.INITIALIZED);
    String target = "{\"path\":\"floor.ae\",\"start\":{\"line\":0,\"character\":0}}";
    hand(print(1, target, "block", "null", ",\"snapshot\":null"));
    hand(print(2, target, "block", "null", ",\"snapshot\":\"wrong\""));
    hand(print(3, target, "missing", "null", ""));
    hand(print(4, target, "block", "null", ""));
    hand(print(5, target, "block", "17", ""));
    hand(
        print(
            6,
            "{\"path\":\"floor.ae\",\"start\":{\"line\":9,\"character\":0}}",
            "missing",
            "null",
            ""));
    assertPrintError(1, "Invalid params");
    assertPrintError(2, "Content modified");
    assertPrintError(3, "Unknown member", "{\"member\":\"missing\"}");
    assertPrintError(4, "Required member", "{\"member\":\"block\"}");
    assertPrintError(5, "Invalid value", "{\"member\":\"block\",\"type\":\"RESOURCE_ID\"}");
    assertPrintError(6, "Unknown element");
    assertTrue(
        channel.events.stream()
            .anyMatch(event ->
                event.contains("\"id\":3,") && event.contains("\"data\":{\"member\":\"missing\"}")),
        channel.events.toString());
    assertTrue(
        channel.events.stream()
            .anyMatch(event ->
                event.contains("\"id\":5,")
                    && event.contains("\"data\":{\"member\":\"block\",\"type\":\"RESOURCE_ID\"}")),
        channel.events.toString());
  }

  @Test
  void printRejectsMalformedParameterFormsBeforeLookingUpTargets() throws Exception {
    begin(Begun.INITIALIZED);
    List<String> parameters =
        List.of(
            "{}",
            "{\"target\":{},\"member\":\"x\",\"value\":null}",
            "{\"target\":{\"group\":42},\"member\":\"x\",\"value\":null}",
            "{\"target\":{\"group\":\"x\",\"path\":\"floor.ae\"},\"member\":\"x\",\"value\":null}",
            "{\"target\":{\"path\":\"floor.ae\",\"start\":{\"line\":-1,\"character\":0}},\"member\":\"x\",\"value\":null}",
            "{\"target\":{\"group\":\"x\"},\"member\":1,\"value\":null}",
            "{\"target\":{\"group\":\"x\"},\"member\":\"x\"}",
            "{\"target\":{\"group\":\"x\"},\"member\":\"x\",\"value\":null,\"snapshot\":1}");
    for (int i = 0; i < parameters.size(); i++) {
      hand(
          "{\"jsonrpc\":\"2.0\",\"id\":"
              + (i + 1)
              + ",\"method\":\"ae/workspace/print\",\"params\":"
              + parameters.get(i)
              + "}");
    }
    for (int id = 1; id <= parameters.size(); id++) assertPrintError(id, "Invalid params");
  }

  @Test
  void printWithoutAnyBindingRefusesBeforeUnknownTarget() throws Exception {
    Files.writeString(site.resolve("floor.ae"), "cells floor {\n");
    begin(Begun.INITIALIZED);
    hand(print(1, "{\"group\":\"missing\"}", "missing", "null", ""));
    assertPrintError(1, "Content modified");
  }

  @Test
  void printEditUsesOpenVersionAndRecompilesToTheRequestedValue() throws Exception {
    String original = Files.readString(site.resolve("floor.ae"));
    begin(Begun.INITIALIZED);
    hand(
        "{\"jsonrpc\":\"2.0\",\"method\":\"textDocument/didOpen\",\"params\":{\"textDocument\":{\"uri\":\""
            + site.resolve("floor.ae").toUri()
            + "\",\"languageId\":\"ae\",\"version\":7,\"text\":"
            + json(new JsonString(original))
            + "}}}");
    String target = "{\"path\":\"floor.ae\",\"start\":{\"line\":0,\"character\":0}}";
    hand(print(1, target, "block", "\"minecraft:dirt\"", ""));
    List<String> events = await("send {\"id\":1,");
    String response =
        events.stream()
            .filter(event -> event.startsWith("send {\"id\":1,"))
            .findFirst()
            .orElseThrow();
    JsonObject result =
        (JsonObject) ((JsonObject) value(response.substring(5))).members().get("result");
    assertEquals(value("1"), result.members().get("compile"));
    assertEquals(value("false"), result.members().get("stale"));
    assertEquals(value("{\"floor.ae\":7}"), result.members().get("versions"));
    assertTrue(result.members().get("snapshot") instanceof JsonString);
    JsonObject edit = (JsonObject) result.members().get("edit");
    JsonObject change =
        (JsonObject) ((JsonArray) edit.members().get("documentChanges")).elements().getFirst();
    assertEquals(
        value("7"), ((JsonObject) change.members().get("textDocument")).members().get("version"));
    JsonObject replacement =
        (JsonObject) ((JsonArray) change.members().get("edits")).elements().getFirst();
    assertEquals(
        value("{\"start\":{\"line\":0,\"character\":0},\"end\":{\"line\":6,\"character\":1}}"),
        replacement.members().get("range"));
    String text = ((JsonString) replacement.members().get("newText")).value() + "\n";
    hand(
        "{\"jsonrpc\":\"2.0\",\"method\":\"textDocument/didChange\",\"params\":{\"textDocument\":{\"uri\":\""
            + site.resolve("floor.ae").toUri()
            + "\",\"version\":8},\"contentChanges\":[{\"text\":"
            + json(new JsonString(text))
            + "}]}}");
    hand(
        "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ae/workspace/members\",\"params\":{\"path\":\"floor.ae\",\"start\":{\"line\":0,\"character\":0}}}");
    events = await("send {\"id\":2,");
    assertTrue(
        events.stream()
            .anyMatch(event ->
                event.contains("\"id\":2,")
                    && event.contains("\"value\":\"minecraft:dirt\"")
                    && event.contains("\"floor.ae\":8")),
        events.toString());
  }

  @Test
  void printUsesTheNegotiatedUtf32Range() throws Exception {
    String source = "# 😀\n" + Files.readString(site.resolve("floor.ae"));
    Files.writeString(site.resolve("floor.ae"), source);
    String params =
        "{\"rootUri\":\""
            + site.toUri()
            + "\",\"capabilities\":{\"general\":{\"positionEncodings\":[\"utf-32\"]}}}";
    sendBegin(new CompileChannel.Begin(value(params), true, JsonNull.NULL));
    String target = "{\"path\":\"floor.ae\",\"start\":{\"line\":1,\"character\":0}}";
    hand(print(1, target, "block", "\"minecraft:dirt\"", ""));
    List<String> events = await("send {\"id\":1,");
    assertTrue(
        events.stream()
            .anyMatch(event ->
                event.contains("\"id\":1,")
                    && event.contains(
                        "\"range\":{\"end\":{\"character\":1,\"line\":7},\"start\":{\"character\":0,\"line\":1}}")),
        events.toString());
  }

  @Test
  void printRetainsDataAcceptanceAcrossFailureRestartAndWatchedChange() throws Exception {
    Path component =
        Path.of(System.getProperty("assembly.fixtureRoot"), "components", "shapes-optional-choice");
    Files.copy(component.resolve("ae.lock"), site.resolve("ae.lock"));
    Path components = Files.createDirectories(site.resolve(".ae/components"));
    try (var jars = Files.list(component.resolve(".ae/components"))) {
      for (Path jar : jars.toList()) Files.copy(jar, components.resolve(jar.getFileName()));
    }
    Files.writeString(
        site.resolve("site.ae"),
        Files.readString(site.resolve("site.ae"))
            .replace("  bounds = {", "  uses = [\"fixture.declared\"]\n  bounds = {"));
    Files.writeString(site.resolve("route.ae"), "route alpha {\n  mode = tunnel\n}\n");
    Path data = Files.createDirectory(site.resolve("data"));
    Files.writeString(data.resolve("old"), "old");
    begin(Begun.INITIALIZED);
    String target = "{\"path\":\"route.ae\",\"start\":{\"line\":0,\"character\":0}}";
    hand(print(1, target, "solved", "\"old\"", ""));
    await("send {\"id\":1,");
    String retained = json(channel.snapshots.getLast());
    endThePipe();
    Files.delete(data.resolve("old"));
    Files.writeString(data.resolve("new"), "new");
    channel.events.clear();
    String buffers = "[{\"path\":\"floor.ae\",\"text\":\"cells floor {\\n\",\"version\":2}]";
    String restart =
        seed(buffers, "[]", "null", 1, "null", "[]")
            .replace("\"retained\":null", "\"retained\":" + retained);
    begin(Begun.INITIALIZED, value(restart));
    channel.inputs.add(List.of(new CompileChannel.Activate()));
    hand(print(2, target, "solved", "\"old\"", ""));
    hand(print(3, target, "solved", "\"new\"", ""));
    List<String> stale = await("send {\"id\":2,");
    assertTrue(
        stale.stream()
            .anyMatch(event ->
                event.contains("\"id\":2,")
                    && event.contains("\"compile\":1")
                    && event.contains("\"stale\":true")),
        stale.toString());
    assertPrintError(3, "Invalid value", "{\"member\":\"solved\",\"type\":\"DATA_FILE\"}");
    hand(
        "{\"jsonrpc\":\"2.0\",\"method\":\"textDocument/didClose\",\"params\":{\"textDocument\":{\"uri\":\""
            + site.resolve("floor.ae").toUri()
            + "\"}}}");
    hand(
        "{\"jsonrpc\":\"2.0\",\"method\":\"workspace/didChangeWatchedFiles\",\"params\":{\"changes\":[{\"uri\":\""
            + data.resolve("new").toUri()
            + "\",\"type\":1}]}}");
    hand(print(4, target, "solved", "\"new\"", ""));
    hand(print(5, target, "solved", "\"old\"", ""));
    List<String> current = await("send {\"id\":4,");
    assertTrue(
        current.stream()
            .anyMatch(event -> event.contains("\"id\":4,") && !event.contains("\"compile\":1")),
        current.toString());
    assertPrintError(5, "Invalid value", "{\"member\":\"solved\",\"type\":\"DATA_FILE\"}");
  }

  @Test
  void printSettingsRejectsChangedFileBeforeUnknownMember() throws Exception {
    copySite(Path.of(System.getProperty("assembly.fixtureRoot"), "plan-determinism", "site"));
    begin(Begun.INITIALIZED);
    hand("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ae/elements\"}");
    await("send {\"id\":1,");
    hand(
        "{\"jsonrpc\":\"2.0\",\"method\":\"textDocument/didOpen\",\"params\":{\"textDocument\":{\"uri\":\""
            + site.resolve("settings.ae").toUri()
            + "\",\"languageId\":\"ae\",\"version\":2,\"text\":\"settings corridor {\\n\"}}}");
    hand(print(2, "{\"group\":\"corridor\"}", "missing", "null", ""));
    assertPrintError(2, "Content modified");
  }

  @Test
  void printSettingsUsesTheCapturedBlockAndRefusesAnAbsentBlock() throws Exception {
    Path fixture = Path.of(System.getProperty("assembly.fixtureRoot"), "plan-determinism", "site");
    copySite(fixture);
    begin(Begun.INITIALIZED);
    String target = "{\"group\":\"corridor\"}";
    hand(print(1, target, "slope", "\"6/8\"", ""));
    List<String> events = await("send {\"id\":1,");
    assertTrue(
        events.stream()
            .anyMatch(event ->
                event.contains("\"id\":1,")
                    && event.contains("settings.ae")
                    && event.contains("\"text\":\"3/4\"")),
        events.toString());
    hand(print(2, target, "clearance", "null", ""));
    assertPrintError(2, "Required member", "{\"member\":\"clearance\"}");
    hand(print(4, target, "style", "null", ""));
    events = await("send {\"id\":4,");
    assertTrue(
        events.stream()
            .anyMatch(event ->
                event.contains("\"id\":4,")
                    && event.contains("\"text\":null")
                    && !event.contains("style =")),
        events.toString());
    String deck = "{\"path\":\"decks.ae\",\"start\":{\"line\":0,\"character\":0}}";
    hand(print(5, deck, "piers", "[{\"at\":4,\"height\":2}]", ""));
    hand(print(6, deck, "grade", "\"" + "1".repeat(257) + "\"", ""));
    assertPrintError(5, "Invalid value", "{\"member\":\"piers\",\"type\":\"RECORDS\"}");
    assertPrintError(6, "Invalid value", "{\"member\":\"grade\",\"type\":\"NUMBER\"}");
    Files.delete(site.resolve("settings.ae"));
    hand(
        "{\"jsonrpc\":\"2.0\",\"method\":\"workspace/didChangeWatchedFiles\",\"params\":{\"changes\":[{\"uri\":\""
            + site.resolve("settings.ae").toUri()
            + "\",\"type\":3}]}}");
    hand(print(3, target, "missing", "null", ""));
    assertPrintError(3, "No settings block", "{\"group\":\"corridor\"}");
  }

  @Test
  void firstSettingOffersAnAppendWithoutChangingTheExistingFile() throws Exception {
    Path fixtures = Path.of(System.getProperty("assembly.fixtureRoot"));
    copySite(fixtures.resolve("plan-determinism/site"));
    overlaySite(fixtures.resolve("components/settings-declared"));
    overlaySite(fixtures.resolve("serve/settings-groups/site"));
    Path file = site.resolve("settings.ae");
    String original = Files.readString(file);
    begin(Begun.INITIALIZED);

    hand(print(1, "{\"group\":\"transport\"}", "min_radius", "4", ""));
    List<String> events = await("send {\"id\":1,");

    assertTrue(
        events.stream()
            .anyMatch(event ->
                event.startsWith("send {\"id\":1,")
                    && event.contains(
                        "\"newText\":\"\\nsettings transport {\\n  min_radius = 4\\n}\\n\"")
                    && event.contains("\"text\":\"4\"")
                    && !event.contains("\"kind\":\"create\"")),
        events.toString());
    assertEquals(original, Files.readString(file));
  }

  @Test
  void printSupportsPartSlotDeclarations() throws Exception {
    Path fixture = Path.of(System.getProperty("assembly.fixtureRoot"), "lowering", "base", "site");
    copySite(fixture);
    Files.writeString(
        site.resolve("parts.ae"),
        "bollard post {\n  block = \"minecraft:stone\"\n  mode = 1\n  on = missing_host\n  slot = rail_2\n}\n");
    begin(Begun.INITIALIZED);
    String target = "{\"path\":\"parts.ae\",\"start\":{\"line\":0,\"character\":0}}";
    hand(print(1, target, "slot", "\"other_slot\"", ""));
    hand(print(2, target, "slot", "\"Bad-name\"", ""));
    List<String> events = await("send {\"id\":1,");
    assertTrue(
        events.stream()
            .anyMatch(event -> event.contains("\"id\":1,") && event.contains("other_slot")),
        events.toString());
    assertPrintError(2, "Invalid value", "{\"member\":\"slot\",\"type\":\"SLOT\"}");
  }

  /// Replaces the minimal fixture with a complete site and its locked components.
  private void copySite(Path fixture) throws IOException {
    Files.delete(site.resolve("floor.ae"));
    overlaySite(fixture);
  }

  /// Copies a fixture's files over the site.
  private void overlaySite(Path fixture) throws IOException {
    try (var paths = Files.walk(fixture)) {
      for (Path source : paths.toList()) {
        Path target = site.resolve(fixture.relativize(source));
        if (Files.isDirectory(source)) Files.createDirectories(target);
        else Files.copy(source, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
      }
    }
  }

  @Test
  void settingsRequestsRetainDeclaredOrderAfterFailureAndRestart() throws Exception {
    settingsFixture("members", 9, false, true);
  }

  @Test
  void settingsRequestsKeepGroupAndMemberOrder() throws Exception {
    settingsFixture("settings-groups", 2, true, false);
  }

  @Test
  void settingsRequestsKeepMemberOrder() throws Exception {
    settingsFixture("members", 9, false, false);
  }

  @Test
  void settingsGroupsRetainDeclaredOrderAfterFailureAndRestart() throws Exception {
    settingsFixture("settings-groups", 2, true, true);
  }

  /// Checks recorded settings groups on the first compile or after a failed compile and a restart.
  private void settingsFixture(String name, int expectedId, boolean twoGroups, boolean restart)
      throws Exception {
    Path fixtures = Path.of(System.getProperty("assembly.fixtureRoot"));
    copySite(fixtures.resolve("plan-determinism/site"));
    if (twoGroups) overlaySite(fixtures.resolve("components/settings-declared"));
    Path fixture = fixtures.resolve("serve").resolve(name);
    overlaySite(fixture.resolve("site"));
    JsonObject expected =
        (JsonObject) value(Files.readAllLines(fixture.resolve("server.jsonl")).get(expectedId - 1));
    JsonValue groups = ((JsonObject) expected.members().get("result")).members().get("groups");

    begin(Begun.INITIALIZED);
    hand("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ae/workspace/settings\"}");
    List<String> before = await("send {\"id\":1,");
    if (!restart) {
      assertEquals(groups, settingsGroups(before, 1));
      return;
    }
    String retained = json(channel.snapshots.getLast());
    endThePipe();
    channel.events.clear();

    String buffers =
        "[{\"path\":\"settings.ae\",\"text\":\"settings corridor {\\n\",\"version\":2}]";
    String seed =
        seed(buffers, "[]", "null", 1, "null", "[]")
            .replace("\"retained\":null", "\"retained\":" + retained);
    begin(Begun.INITIALIZED, value(seed));
    channel.inputs.add(List.of(new CompileChannel.Activate()));
    hand("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ae/workspace/settings\"}");
    List<String> after = await("send {\"id\":2,");
    assertTrue(after.contains("compiled 2"), after.toString());
    assertTrue(
        after.stream()
            .anyMatch(
                event -> event.startsWith("send {\"id\":2,") && event.contains("\"stale\":true")),
        after.toString());
    assertEquals(groups, settingsGroups(after, 2));
  }

  /// Reads the groups from a settings response.
  private static JsonValue settingsGroups(List<String> events, int id) {
    String response =
        events.stream()
            .filter(event -> event.startsWith("send {\"id\":" + id + ","))
            .findFirst()
            .orElseThrow();
    var envelope = (JsonObject) value(response.substring(5));
    return ((JsonObject) envelope.members().get("result")).members().get("groups");
  }

  @Test
  void printRefusesLockedLibraryBeforeUnknownMember() throws Exception {
    byte[] declaration = "{\"uses\": []}\n".getBytes(StandardCharsets.UTF_8);
    byte[] shared = Files.readAllBytes(site.resolve("floor.ae"));
    var digest =
        Fingerprint.of(
            new JsonArray(
                List.of(
                    new JsonArray(
                        List.of(
                            new JsonString("library.json"),
                            new JsonString(Fingerprint.of(declaration).text()))),
                    new JsonArray(
                        List.of(
                            new JsonString("shared.ae"),
                            new JsonString(Fingerprint.of(shared).text()))))));
    String library = ".ae/libraries/" + digest.digits();
    Files.createDirectories(site.resolve(library));
    Files.write(site.resolve(library).resolve("library.json"), declaration);
    Files.write(site.resolve(library).resolve("shared.ae"), shared);
    Files.delete(site.resolve("floor.ae"));
    Files.writeString(
        site.resolve("ae.lock"),
        "{\"components\":{},\"libraries\":{\"fixture.halls\":\"sha256:" + digest.digits() + "\"}}");
    begin(Begun.INITIALIZED);
    String path = library + "/shared.ae";
    String target = "{\"path\":\"" + path + "\",\"start\":{\"line\":0,\"character\":0}}";
    hand(print(1, target, "missing", "null", ""));
    assertPrintError(1, "Locked library", "{\"path\":\"" + path + "\"}");
    assertTrue(
        channel.events.stream()
            .anyMatch(event ->
                event.contains("\"code\":-32803") && event.contains("\"path\":\"" + path + "\"")),
        channel.events.toString());
  }

  /// Constructs a print request with a complete target and an optional extra member.
  private static String print(int id, String target, String member, String value, String extra) {
    return "{\"jsonrpc\":\"2.0\",\"id\":"
        + id
        + ",\"method\":\"ae/workspace/print\",\"params\":{\"target\":"
        + target
        + ",\"member\":\""
        + member
        + "\",\"value\":"
        + value
        + extra
        + "}}";
  }

  /// Waits for a response and checks its refusal rather than another request's response.
  private void assertPrintError(int id, String message) throws Exception {
    assertPrintError(id, message, null);
  }

  private void assertPrintError(int id, String message, String data) throws Exception {
    Predicate<String> matching = responseFor(id);
    List<String> events = awaitEvent(matching, message + " response for request " + id);
    String response = events.stream().filter(matching).findFirst().orElseThrow();
    JsonObject envelope = (JsonObject) value(response.substring(5));
    JsonObject error =
        assertInstanceOf(JsonObject.class, envelope.members().get("error"), response);
    int code =
        switch (message) {
          case "Content modified" -> -32801;
          case "Locked library" -> -32803;
          default -> -32602;
        };
    assertEquals(new JsonInteger(code), error.members().get("code"), response);
    assertEquals(new JsonString(message), error.members().get("message"), response);
    assertEquals(data == null ? null : value(data), error.members().get("data"), response);
  }

  private static Predicate<String> responseFor(int id) {
    String member = "\"id\":" + id + ",\"jsonrpc\":\"2.0\"";
    return event -> event.startsWith("send {") && event.contains(member);
  }

  @Test
  void workspaceRequestsUseRetainedMetadataAfterRestartAndFailedCompile() throws Exception {
    begin(Begun.INITIALIZED);
    hand(
        "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ae/workspace/members\",\"params\":{\"path\":\"floor.ae\",\"start\":{\"line\":0,\"character\":0}}}");
    List<String> before = await("send {\"id\":1,");
    assertTrue(
        before.stream()
            .anyMatch(
                event -> event.contains("\"compile\":1") && event.contains("\"name\":\"box\"")),
        before.toString());
    String retained = json(channel.snapshots.getLast());
    endThePipe();
    channel.events.clear();
    String buffers = "[{\"path\":\"floor.ae\",\"text\":\"cells floor {\\n\",\"version\":2}]";
    String restart =
        seed(buffers, "[]", "null", 1, "null", "[]")
            .replace("\"retained\":null", "\"retained\":" + retained);
    begin(Begun.INITIALIZED, value(restart));
    channel.inputs.add(List.of(new CompileChannel.Activate()));
    hand(
        "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ae/workspace/members\",\"params\":{\"path\":\"floor.ae\",\"start\":{\"line\":0,\"character\":0}}}");
    hand("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"ae/workspace/settings\"}");
    List<String> after = await("send {\"id\":3,");
    assertTrue(
        after.stream()
            .anyMatch(event ->
                event.startsWith("send {\"id\":2,")
                    && event.contains("\"compile\":1")
                    && event.contains("\"stale\":true")
                    && event.contains("\"name\":\"box\"")),
        after.toString());
    assertTrue(
        after.stream()
            .anyMatch(event ->
                event.startsWith("send {\"id\":3,")
                    && event.contains("\"compile\":1")
                    && event.contains("\"stale\":true")),
        after.toString());
    assertTrue(
        after.indexOf("compiled 2")
            < after.indexOf(
                after.stream()
                    .filter(event -> event.startsWith("send {\"id\":2,"))
                    .findFirst()
                    .orElseThrow()),
        after.toString());
  }

  @Test
  void legacyBindingWithoutCompileIsRefusedThroughRequests() throws Exception {
    legacyBindingIsRefused("compile");
  }

  @Test
  void legacyBindingRefusesSceneRequestsAfterEarlierChecks() throws Exception {
    begin(Begun.INITIALIZED);
    hand("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ae/workspace/settings\"}");
    await("send {\"id\":1,");
    var fields = new java.util.HashMap<>(channel.snapshots.getLast().members());
    String identity = json(fields.get("id"));
    fields.remove("design");
    String retained = json(new JsonObject(fields));
    endThePipe();
    channel.events.clear();
    String buffers = "[{\"path\":\"floor.ae\",\"text\":\"cells floor {\\n\",\"version\":2}]";
    String restart =
        seed(buffers, "[]", "null", 1, "null", "[]")
            .replace("\"retained\":null", "\"retained\":" + retained);
    begin(Begun.INITIALIZED, value(restart));
    channel.inputs.add(List.of(new CompileChannel.Activate()));
    hand(
        "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ae/scene/designCells\",\"params\":{\"compile\":"
            + identity
            + ",\"region\":{\"min\":[0,0,0],\"max\":[15,15,15]}}}");
    hand(
        "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"ae/scene/designCells\",\"params\":{\"compile\":"
            + identity
            + ",\"region\":{\"min\":[1,0,0],\"max\":[0,0,0]}}}");
    awaitEvent(responseFor(2), "response for the legacy compile");
    List<String> events = awaitEvent(responseFor(3), "response for the invalid region");
    assertTrue(
        events.stream()
            .anyMatch(event -> event.contains("\"id\":2,") && event.contains("\"code\":-32801")),
        events.toString());
    assertTrue(
        events.stream()
            .anyMatch(
                event -> event.contains("\"id\":3,") && event.contains("\"cause\":\"region\"")),
        events.toString());
    assertTrue(Files.notExists(site.resolve(".ae/scene")));
  }

  @Test
  void legacyBindingWithoutMetadataIsRefusedThroughRequests() throws Exception {
    legacyBindingIsRefused("metadata");
  }

  @Test
  void legacyBindingWithoutInputsIsRefusedForPrint() throws Exception {
    legacyBindingIsRefused("inputs");
  }

  private void legacyBindingIsRefused(String missing) throws Exception {
    begin(Begun.INITIALIZED);
    hand("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ae/workspace/settings\"}");
    await("send {\"id\":1,");
    var fields = new java.util.HashMap<>(channel.snapshots.getLast().members());
    fields.remove(missing);
    fields.remove("registeredLoad");
    fields.remove("authoring");
    String retained = json(new JsonObject(fields));
    endThePipe();
    channel.events.clear();
    String buffers = "[{\"path\":\"floor.ae\",\"text\":\"cells floor {\\n\",\"version\":2}]";
    String restart =
        seed(buffers, "[]", "null", 1, "null", "[]")
            .replace("\"retained\":null", "\"retained\":" + retained);
    begin(Begun.INITIALIZED, value(restart));
    channel.inputs.add(List.of(new CompileChannel.Activate()));
    hand(
        "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ae/workspace/members\",\"params\":{\"path\":\"floor.ae\",\"start\":{\"line\":0,\"character\":0}}}");
    hand("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"ae/workspace/settings\"}");
    hand(
        "{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"ae/workspace/settings\",\"params\":{\"snapshot\":null}}");
    hand(print(5, "{\"group\":\"missing\"}", "missing", "null", ""));
    if (!missing.equals("inputs")) {
      assertPrintError(2, "Content modified");
      assertPrintError(3, "Content modified");
    }
    List<String> events =
        await("send {\"error\":{\"code\":-32602,\"message\":\"Invalid params\"},\"id\":4,");
    assertTrue(
        events.stream()
            .anyMatch(event -> event.contains("\"id\":4,") && event.contains("\"code\":-32602")),
        events.toString());
    assertPrintError(5, "Content modified");
  }

  @Test
  void aSessionBegunBeforeInitializedCompilesOnceItArrives() throws Exception {
    try (var timer = new ScheduledThreadPoolExecutor(1);
        var workers = Executors.newSingleThreadExecutor()) {
      startProcess(() -> {
        var threads = new Workspace.Threads(timer, workers);
        var reports = new CompileProcess.Reports(channel);
        try (var editor =
            new EditorOperations(
                EditorContext.start(EditorInputs.NONE),
                threads,
                reports,
                EditorOperations.Mode.SERVE)) {
          return new LspSession(
                  new CompileProcess.Relay(channel), new CompileProcess.Watched(editor, channel))
              .run();
        }
      });
      try {
        begin(Begun.NOT_INITIALIZED);
        hand("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"textDocument/hover\",\"params\":{}}");

        // The response proves the reader handled Begin. Count dispatched and pending debounce work
        // so an early compile fails the test even if its timer has not fired.
        awaitEvent(responseFor(1), "response before initialized");
        assertEquals(0, timer.getTaskCount(), channel.events.toString());
        hand("{\"jsonrpc\":\"2.0\",\"method\":\"initialized\",\"params\":{}}");

        assertTrue(await("started 1").contains("started 1 {} identified"));
      } finally {
        endThePipe();
      }
    }
  }

  @Test
  void anUnreadableBodyMakesDocumentsWaitWithoutRepeatingTheFrontsAnswer() throws Exception {
    begin(Begun.INITIALIZED);
    String uri = site.resolve("floor.ae").toUri().toString();
    String text =
        Files.readString(site.resolve("floor.ae"))
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n");
    hand(
        "{\"jsonrpc\":\"2.0\",\"method\":\"textDocument/didOpen\",\"params\":{\"textDocument\":{\"uri\":\""
            + uri
            + "\",\"languageId\":\"ae\",\"version\":1,\"text\":\""
            + text
            + "\"}}}");

    channel.inputs.add(List.of(new CompileChannel.Unreadable()));
    List<String> events = await("resynchronization WAITING");
    hand(
        "{\"jsonrpc\":\"2.0\",\"method\":\"textDocument/didChange\",\"params\":{\"textDocument\":{\"uri\":\""
            + uri
            + "\",\"version\":2},\"contentChanges\":[{\"text\":\""
            + text
            + "\"}]}}");

    assertFalse(
        events.stream()
            .anyMatch(event -> event.contains("Parse error") || event.contains("ae/resync")));
    List<String> told =
        await("resynchronization DONE").stream()
            .filter(event -> event.startsWith("resynchronization"))
            .toList();
    assertEquals(List.of("resynchronization WAITING", "resynchronization DONE"), told);
  }

  @Test
  void theFrontIsToldAfterAnUnreadableBodyEvenWhenNoDocumentWaits() throws Exception {
    begin(Begun.INITIALIZED);

    channel.inputs.add(List.of(new CompileChannel.Unreadable()));

    List<String> events = await("resynchronization DONE");
    assertEquals(
        List.of("resynchronization DONE"),
        events.stream().filter(event -> event.startsWith("resynchronization")).toList());
  }

  @Test
  void aBeginWithParametersTheLanguageServerRefusesIsAFaultOfTheFront() {
    var other = new Channel();
    other.inputs.add(
        List.of(
            new CompileChannel.Begin(value("{\"rootUri\":\"relative\"}"), true, JsonNull.NULL)));
    begin(Begun.INITIALIZED);

    assertThrows(IllegalStateException.class, () -> new CompileProcess.Relay(other).read());
  }

  @Test
  void aSeedTheFrontCannotHaveBeenGivenIsAFaultOfTheFront() {
    var other = new Channel();
    String params = "{\"rootUri\":\"" + site.toUri().toString().replaceAll("/$", "") + "\"}";
    other.inputs.add(
        List.of(new CompileChannel.Begin(value(params), true, value("{\"buffers\":[]}"))));
    begin(Begun.INITIALIZED);

    assertThrows(IllegalStateException.class, () -> new CompileProcess.Relay(other).read());
  }

  @Test
  void aSeedWithDuplicateBuffersIsRefusedByTheRelay() {
    var other = new Channel();
    String params = "{\"rootUri\":\"" + site.toUri().toString().replaceAll("/$", "") + "\"}";
    String buffers =
        "[{\"path\":\"a.ae\",\"text\":\"first\",\"version\":1},"
            + "{\"path\":\"a.ae\",\"text\":\"second\",\"version\":2}]";
    other.inputs.add(
        List.of(
            new CompileChannel.Begin(
                value(params), true, value(seed(buffers, "[]", "null", 1, "null", "[]")))));

    assertThrows(IllegalStateException.class, () -> new CompileProcess.Relay(other).read());
  }

  private String floorUri() {
    return site.resolve("floor.ae").toUri().toString();
  }

  private String text(String design) {
    return json(new JsonString(design));
  }

  private void open(int version, String design) {
    hand(
        "{\"jsonrpc\":\"2.0\",\"method\":\"textDocument/didOpen\",\"params\":{\"textDocument\":{\"uri\":\""
            + floorUri()
            + "\",\"languageId\":\"ae\",\"version\":"
            + version
            + ",\"text\":"
            + text(design)
            + "}}}");
  }

  private void change(int version, String design) {
    hand(
        "{\"jsonrpc\":\"2.0\",\"method\":\"textDocument/didChange\",\"params\":{\"textDocument\":{\"uri\":\""
            + floorUri()
            + "\",\"version\":"
            + version
            + "},\"contentChanges\":[{\"text\":"
            + text(design)
            + "}]}}");
  }

  @Test
  void theFrontIsToldOfAPathWithDiagnosticsBeforeTheyAreSentAndOfItsClearingAfter()
      throws Exception {
    begin(Begun.INITIALIZED);
    String design = Files.readString(site.resolve("floor.ae"));

    open(1, "this is not a design {");
    // The send is the later of the two events, so awaiting it leaves both in the list.
    List<String> broken =
        await("send {\"jsonrpc\":\"2.0\",\"method\":\"textDocument/publishDiagnostics\"");
    change(2, design);
    // The clearing send is the later of the two events, so awaiting it leaves both in the list.
    List<String> fixed =
        awaitEvent(
            e ->
                e.startsWith(
                        "send {\"jsonrpc\":\"2.0\",\"method\":\"textDocument/publishDiagnostics\"")
                    && e.contains("floor.ae")
                    && e.contains("\"diagnostics\":[]"),
            "sends the clearing publishDiagnostics");

    int told = broken.indexOf("published floor.ae SYNTAX");
    String sent =
        broken.stream()
            .filter(e ->
                e.startsWith(
                    "send {\"jsonrpc\":\"2.0\",\"method\":\"textDocument/publishDiagnostics\""))
            .findFirst()
            .orElseThrow();
    assertTrue(told >= 0 && told < broken.indexOf(sent), broken.toString());
    assertTrue(sent.contains("floor.ae"), sent);
    int cleared = fixed.indexOf("published floor.ae NONE");
    int clearing =
        fixed.indexOf(
            fixed.stream()
                .filter(e -> e.contains("floor.ae") && e.contains("\"diagnostics\":[]"))
                .findFirst()
                .orElseThrow());
    assertTrue(cleared >= 0 && cleared > fixed.indexOf(sent), fixed.toString());
    assertTrue(cleared < clearing, fixed.toString());
  }

  @Test
  void theFrontIsToldOfEachBufferAcceptedAndEachClose() throws Exception {
    begin(Begun.INITIALIZED);
    String design = Files.readString(site.resolve("floor.ae"));

    open(1, design);
    change(1, design + " ");
    change(3, design);
    hand(
        "{\"jsonrpc\":\"2.0\",\"method\":\"textDocument/didClose\",\"params\":{\"textDocument\":{\"uri\":\""
            + floorUri()
            + "\"}}}");

    List<String> told =
        await("closed").stream()
            .filter(event -> event.startsWith("accepted") || event.startsWith("closed"))
            .toList();
    // The change that did not advance the version is not accepted, so the front hears nothing.
    assertEquals(
        List.of(
            "accepted {\"path\":\"floor.ae\",\"text\":" + text(design) + ",\"version\":1}",
            "accepted {\"path\":\"floor.ae\",\"text\":" + text(design) + ",\"version\":3}",
            "closed floor.ae"),
        told);
  }

  /// A seed as the front composes it from what an ended process reported.
  private static String seed(
      String buffers,
      String awaiting,
      String context,
      int compile,
      String blocked,
      String published) {
    return "{\"awaiting\":"
        + awaiting
        + ",\"blocked\":"
        + blocked
        + ",\"buffers\":"
        + buffers
        + ",\"compile\":"
        + compile
        + ",\"context\":"
        + context
        + ",\"published\":"
        + published
        + ",\"retained\":null}";
  }

  @Test
  void aReplacementAppliesCarriedChangesBeforeItsFirstCompile() throws Exception {
    String design = Files.readString(site.resolve("floor.ae"));
    String buffer = "[{\"path\":\"floor.ae\",\"text\":" + text(design) + ",\"version\":7}]";
    begin(Begun.INITIALIZED, value(seed(buffer, "[]", "null", 0, "null", "[]")));
    change(8, design + " ");
    change(9, design + "  ");

    List<String> replayed =
        await("accepted {\"path\":\"floor.ae\",\"text\":" + text(design + "  "));
    assertFalse(replayed.stream().anyMatch(e -> e.startsWith("started")), replayed.toString());
    channel.inputs.add(List.of(new CompileChannel.Activate()));

    List<String> started = await("started");
    assertTrue(
        started.stream().anyMatch(e -> e.startsWith("started 1 {floor.ae=9}")), started.toString());
  }

  @Test
  void aSeededSessionNumbersOnFromTheSeedCompilesItsBuffersAndClearsWhatWasPublished()
      throws Exception {
    String design = Files.readString(site.resolve("floor.ae"));
    String buffer = "[{\"path\":\"floor.ae\",\"text\":" + text(design) + ",\"version\":7}]";
    String context =
        "{\"generation\":4,\"registry\":null,\"snapshot\":{\"origin\":\"client\",\"selector\":\"abcd\"}}";
    begin(Begun.INITIALIZED, value(seed(buffer, "[]", context, 41, "null", "[\"gone.ae\"]")));
    channel.inputs.add(List.of(new CompileChannel.Activate()));

    hand("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ae/status\"}");
    List<String> events = await("send {\"id\":1,");
    hand(
        "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ae/setContext\",\"params\":{\"snapshot\":null}}");

    String status =
        events.stream().filter(e -> e.startsWith("send {\"id\":1,")).findFirst().orElseThrow();
    assertTrue(status.contains("\"compile\":42"), status);
    assertTrue(status.contains("\"context\":4"), status);
    assertTrue(status.contains("\"versions\":{\"floor.ae\":7}"), status);
    // The path the ended process published is cleared, as the first compile of one process would.
    assertTrue(events.contains("published gone.ae NONE"), events.toString());
    assertTrue(
        events.stream()
            .anyMatch(e ->
                e.startsWith(
                        "send {\"jsonrpc\":\"2.0\",\"method\":\"textDocument/publishDiagnostics\"")
                    && e.contains("gone.ae")
                    && e.contains("\"diagnostics\":[]")),
        events.toString());
    assertTrue(events.contains("compiled 42"), events.toString());
    assertTrue(
        await("context").contains("context {\"generation\":5,\"registry\":null,\"snapshot\":null}"),
        channel.events.toString());
    hand(
        "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"ae/setContext\",\"params\":{\"snapshot\":null}}");
    List<String> afterUnchanged = await("send {\"id\":3,");
    assertEquals(1, afterUnchanged.stream().filter(e -> e.startsWith("context ")).count());
  }

  @Test
  void aSeededBufferThatStillWaitsForItsTextHoldsTheFirstCompileUntilItArrives() throws Exception {
    String design = Files.readString(site.resolve("floor.ae"));
    String buffer = "[{\"path\":\"floor.ae\",\"text\":" + text(design) + ",\"version\":7}]";
    begin(Begun.INITIALIZED, value(seed(buffer, "[\"floor.ae\"]", "null", 0, "null", "[]")));
    channel.inputs.add(List.of(new CompileChannel.Activate()));

    hand("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ae/elements\"}");
    List<String> refused = await("send {\"error\":{\"code\":-32801");
    assertFalse(refused.stream().anyMatch(e -> e.startsWith("started")), refused.toString());
    change(8, design);

    // The front already knew the documents waited, so it hears only that they no longer do.
    // The compile starts on the worker and the report comes from the session thread, with no
    // order between them, so both are awaited.
    await("started");
    List<String> events = await("resynchronization DONE");
    assertEquals(
        List.of("resynchronization DONE"),
        events.stream().filter(e -> e.startsWith("resynchronization")).toList());
  }

  @Test
  void aSessionSeededWithTheBlockedIdentityRefusesWhatNeedsACompileUntilAChangeGivesAnother()
      throws Exception {
    String design = Files.readString(site.resolve("floor.ae"));
    beginWithBlockedIdentity(design);

    List<BlockedQuery> queries = blockedQueries();
    for (BlockedQuery query : queries) {
      hand(query.request());
    }
    List<String> answers =
        awaitEvent(responseFor(11), "settings response from the blocked process");
    queries.forEach(query -> query.assertAnswer(answers));
    assertFalse(answers.stream().anyMatch(e -> e.startsWith("started")), answers.toString());

    change(2, design);

    List<String> after = await("started");
    int unblocked = after.indexOf("unblocked");
    int started =
        after.indexOf(
            after.stream().filter(e -> e.startsWith("started")).findFirst().orElseThrow());
    assertTrue(unblocked >= 0 && unblocked < started, after.toString());
  }

  private void beginWithBlockedIdentity(String design) throws Exception {
    begin(Begun.INITIALIZED);
    open(1, design);
    hand("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ae/elements\"}");
    await("send {\"id\":1,");
    String blocked = channel.identities.getLast();
    endThePipe();
    channel.events.clear();

    String buffer = "[{\"path\":\"floor.ae\",\"text\":" + text(design) + ",\"version\":1}]";
    begin(
        Begun.INITIALIZED,
        value(seed(buffer, "[]", "null", 1, json(new JsonString(blocked)), "[]")));
    channel.inputs.add(List.of(new CompileChannel.Activate()));
  }

  private List<BlockedQuery> blockedQueries() {
    String document = "\"textDocument\":{\"uri\":" + json(new JsonString(floorUri())) + "}";
    String origin = "{\"line\":0,\"character\":0}";
    String position = "{" + document + ",\"position\":" + origin + "}";
    String target = "\"path\":\"floor.ae\",\"start\":" + origin;
    return List.of(
        new BlockedQuery(2, "ae/elements", "", BlockedAnswer.COMPILE_STOPPED),
        new BlockedQuery(
            3,
            "textDocument/formatting",
            "{" + document + ",\"options\":{\"tabSize\":2,\"insertSpaces\":true}}",
            BlockedAnswer.TOLERANT_RESULT),
        new BlockedQuery(4, "textDocument/completion", position, BlockedAnswer.TOLERANT_RESULT),
        new BlockedQuery(5, "textDocument/hover", position, BlockedAnswer.TOLERANT_RESULT),
        new BlockedQuery(6, "ae/status", "", BlockedAnswer.COMPILE_STOPPED),
        new BlockedQuery(
            7,
            "textDocument/codeAction",
            "{" + document + ",\"range\":{\"start\":" + origin + ",\"end\":" + origin + "}}",
            BlockedAnswer.COMPILE_STOPPED),
        new BlockedQuery(
            8,
            "ae/elementCells",
            "{" + target + ",\"snapshot\":\"abc\"}",
            BlockedAnswer.COMPILE_STOPPED),
        new BlockedQuery(9, "textDocument/definition", position, BlockedAnswer.COMPILE_STOPPED),
        new BlockedQuery(
            10, "ae/workspace/members", "{" + target + "}", BlockedAnswer.COMPILE_STOPPED),
        new BlockedQuery(12, "ae/workspace/kit", "{\"text\":\"\"}", BlockedAnswer.TOLERANT_RESULT),
        new BlockedQuery(
            13,
            "ae/workspace/paint",
            "{\"text\":\"kit k { version = 1 roles = {} legend = {} }\",\"sections\":[]}",
            BlockedAnswer.TOLERANT_RESULT),
        new BlockedQuery(
            14,
            "ae/workspace/section",
            "{\"text\":\"kit k { version = 1 roles = {} legend = {} }"
                + " section s { bay = 1 at = [0, 0] rows = [\\\".\\\"] }\",\"section\":\"s\"}",
            BlockedAnswer.TOLERANT_RESULT),
        new BlockedQuery(11, "ae/workspace/settings", "", BlockedAnswer.COMPILE_STOPPED));
  }

  /// A request that either needs a compile or can use the tolerant parse of the same inputs.
  private record BlockedQuery(int id, String method, String params, BlockedAnswer expected) {
    String request() {
      return "{\"jsonrpc\":\"2.0\",\"id\":"
          + id
          + ",\"method\":\""
          + method
          + "\""
          + (params.isEmpty() ? "" : ",\"params\":" + params)
          + "}";
    }

    void assertAnswer(List<String> answers) {
      var diagnosis = method + " (id " + id + "): " + answers;
      if (expected == BlockedAnswer.TOLERANT_RESULT) {
        String result = "send {\"id\":" + id + ",\"jsonrpc\":\"2.0\",\"result\":";
        assertTrue(answers.stream().anyMatch(event -> event.startsWith(result)), diagnosis);
      } else {
        String stopped =
            "send {\"error\":{\"code\":-32803,\"data\":{\"reason\":\"time_limit\"},\"message\":\"Compile stopped\"},\"id\":"
                + id
                + ",\"jsonrpc\":\"2.0\"}";
        assertTrue(answers.contains(stopped), diagnosis);
      }
    }
  }

  /// The outcome a query must return while recompilation of its inputs is blocked.
  private enum BlockedAnswer {
    TOLERANT_RESULT,
    COMPILE_STOPPED
  }
}
