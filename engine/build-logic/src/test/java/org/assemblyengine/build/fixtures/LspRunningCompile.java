package org.assemblyengine.build.fixtures;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/// Proves a superseded real packaged compile cannot displace the current changed document.
final class LspRunningCompile {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Duration TIMEOUT = LspRuntimeConformance.TIMEOUT;
  private static final String DOCUMENT = "bay/running.ae";
  private static final String A = cells("baseline_a", 2, "stone");
  private static final String B =
      cells("obsolete_b", 4, "stone")
          + cells("obsolete_conflict", 4, "dirt")
          + "protection guard {\n  box = { min = [4, 0, 1] max = [4, 0, 1] }\n}\n";
  private static final String C = cells("current_c", 3, "stone");
  private static final String CURRENT_FILE = "bay/current.ae";
  private static final String MARKER_FILE = "bay/data/marker.txt";
  private static final String MARKER = "unused marker input\n";
  private static final String REFUSED_C = "cells current_c {\n";

  /// The intended source, version and single-cell element identity.
  private record Design(String name, String source, int version, int x) {}

  /// Holds the independent inputs shared by both current compile outcomes.
  private record RunningCase(
      Path fixture,
      Path reference,
      Path site,
      String initial,
      Map<String, String> intended,
      ObjectNode expectedA) {}

  private LspRunningCompile() {}

  /// Characterizes B separately before pausing its actual compilation in another process. Uses
  /// packaged modules and kernel inputs independently of extension loading.
  static void verify(Path engine, Path temporary) throws Exception {
    Path fixture = FixtureRoots.fromEngine(engine).resolve("lsp/lifecycle");
    Path reference = temporary.resolve("reference");
    Path site = temporary.resolve("site");
    LspRuntimeCases.materialize(FixtureRoots.fromEngine(engine), fixture, reference);
    LspRuntimeCases.materialize(FixtureRoots.fromEngine(engine), fixture, site);
    Files.delete(reference.resolve("floor.ae"));
    Files.delete(site.resolve("floor.ae"));
    FixtureWorld.stage(reference);
    FixtureWorld.stage(site);

    Map<String, String> intended = LspRuntimeCases.contents(site);
    List<String> command = LspRuntimeConformance.command(engine, fixture);
    String initial = LspRuntimeInitialSnapshot.of(engine.getParent(), reference);
    ObjectNode expectedA = expected(engine, reference, new Design("baseline_a", A, 1, 2));
    JsonNode expectedB = expectedB(engine, reference);
    JsonNode expectedC = expected(engine, reference, new Design("current_c", C, 3, 3));
    var runningCase = new RunningCase(fixture, reference, site, initial, intended, expectedA);
    System.out.println(
        "Expected snapshots: A="
            + expectedA.path("snapshot").asString()
            + " B="
            + expectedB.path("snapshot").asString()
            + " C="
            + expectedC.path("snapshot").asString());

    try (var process =
        new LspRuntimeProcess(command, site, TIMEOUT, LspRuntimeProcess.Observation.REQUIRED)) {
      start(process, fixture, site, initial);
      process.sendAll(List.of(open(site, A)));
      requireResult(process, "a", expectedA);
      process.sendAll(List.of(change(site, B, 2)));
      var diagnostics = new ArrayList<JsonNode>();
      JsonNode result = query(process, "b", diagnostics);
      requireEqual(expectedB, result);
      if (diagnostics.size() != 1) {
        throw new IOException(
            "B must publish one distinguishable diagnostic frame: " + diagnostics);
      }

      JsonNode publication = diagnostics.getFirst().path("params");
      if (publication.path("version").asInt() != 2
          || publication.path("diagnostics").size() != 2
          || !publication
              .path("uri")
              .asString()
              .equals(site.resolve(DOCUMENT).toUri().toString())) {
        throw new IOException("B diagnostic identity is incorrect: " + publication);
      }
      for (JsonNode finding : publication.path("diagnostics")) {
        if (!finding.path("code").asString().equals("AE5001")
            || !finding.path("message").asString().contains("obsolete_")) {
          throw new IOException(
              "B did not produce the intended bound planning finding: " + finding);
        }
      }
      stop(process);
    }
    requireEqual(intended, LspRuntimeCases.contents(site));
    System.out.println(
        "B independently bound with exact version 2 snapshot and two obsolete AE5001 findings");

    verifySuccessfulCurrent(command, runningCase, expectedC);
    verifyRefusedCurrent(command, runningCase);
    verifyDidOpen(command, engine, freshCase(engine, temporary.resolve("did-open")));
    verifyDidSave(command, engine, freshCase(engine, temporary.resolve("did-save")));
    verifyDidClose(command, engine, freshCase(engine, temporary.resolve("did-close")));
    verifyWatchedChange(command, engine, freshCase(engine, temporary.resolve("watched-change")));
    requireEqual(intended, LspRuntimeCases.contents(site));
  }

  private static RunningCase freshCase(Path engine, Path root) throws IOException {
    Files.createDirectories(root);

    Path fixture = FixtureRoots.fromEngine(engine).resolve("lsp/lifecycle");
    Path reference = root.resolve("reference");
    Path site = root.resolve("site");
    LspRuntimeCases.materialize(FixtureRoots.fromEngine(engine), fixture, reference);
    LspRuntimeCases.materialize(FixtureRoots.fromEngine(engine), fixture, site);

    Files.delete(reference.resolve("floor.ae"));
    Files.delete(site.resolve("floor.ae"));
    FixtureWorld.stage(reference);
    FixtureWorld.stage(site);
    return new RunningCase(
        fixture,
        reference,
        site,
        LspRuntimeInitialSnapshot.of(engine.getParent(), reference),
        LspRuntimeCases.contents(site),
        expected(engine, reference, new Design("baseline_a", A, 1, 2)));
  }

  /// Requires a successful current compile to survive an interrupted obsolete compile.
  private static void verifySuccessfulCurrent(
      List<String> command, RunningCase runningCase, JsonNode expectedC) throws Exception {
    try (var process =
        new LspRuntimeProcess(
            command, runningCase.site(), TIMEOUT, LspRuntimeProcess.Observation.REQUIRED)) {
      openBaseline(process, runningCase);
      var control = holdObsoleteCompile(process, runningCase.site());

      process.sendAll(List.of(change(runningCase.site(), C, 3)));
      requireResult(process, "c_before", expectedC);
      control.requireHeldCompileInterrupted();
      requireEqual(runningCase.intended(), LspRuntimeCases.contents(runningCase.site()));
      System.out.println(
          "B held at real compiler ARETURN; didChange C current with exact version 3 snapshot; B interrupted");

      control.releaseCompileAndAwaitExit();
      requireResult(process, "c_after", expectedC);
      requireEqual(runningCase.intended(), LspRuntimeCases.contents(runningCase.site()));
      stop(process);
    }
    requireEqual(runningCase.intended(), LspRuntimeCases.contents(runningCase.site()));
    System.out.println(
        "B normal compiler and FutureTask.run exits observed; exact C retained; no B diagnostics through EOF; site unchanged");
  }

  /// Requires syntax refusal to retain A while the obsolete compiler exits normally.
  private static void verifyRefusedCurrent(List<String> command, RunningCase runningCase)
      throws Exception {
    var retainedA = runningCase.expectedA().deepCopy().put("stale", true);
    JsonNode diagnostic = refusedDiagnostic(runningCase.site());

    try (var process =
        new LspRuntimeProcess(
            command, runningCase.site(), TIMEOUT, LspRuntimeProcess.Observation.REQUIRED)) {
      openBaseline(process, runningCase);
      var control = holdObsoleteCompile(process, runningCase.site());

      process.sendAll(List.of(change(runningCase.site(), REFUSED_C, 3)));
      requireEqual(diagnostic, findings(JSON.readTree(read(process))));
      requireResult(process, "refused_before", retainedA);
      control.requireHeldCompileInterrupted();
      requireEqual(runningCase.intended(), LspRuntimeCases.contents(runningCase.site()));
      System.out.println(
          "C syntax refusal published exact AE1001 version 3 diagnostic; retained exact A as stale");

      control.releaseCompileAndAwaitExit();
      requireResult(process, "refused_after", retainedA);
      requireEqual(runningCase.intended(), LspRuntimeCases.contents(runningCase.site()));
      stop(process);
    }
    requireEqual(runningCase.intended(), LspRuntimeCases.contents(runningCase.site()));
    System.out.println(
        "B normal compiler and FutureTask.run exits observed; exact stale A retained; no late diagnostics through EOF; site unchanged");
  }

  /// Keeps an unsaved second document in the current binding while B finishes late.
  private static void verifyDidOpen(List<String> command, Path engine, RunningCase runningCase)
      throws Exception {
    String source = cells("opened_c", 3, "stone");
    var buffers =
        Map.of(
            DOCUMENT,
            new LspRuntimeInitialSnapshot.Buffer(B, 2),
            CURRENT_FILE,
            new LspRuntimeInitialSnapshot.Buffer(source, 1));
    List<JsonNode> elements =
        List.of(
            element("opened_c", CURRENT_FILE, 3, 0),
            element("obsolete_b", DOCUMENT, 4, 0),
            element("obsolete_conflict", DOCUMENT, 4, 4));
    var input =
        new CurrentEvent(
            "didOpen",
            new CurrentInputs(buffers, elements, Map.of()),
            conflictDiagnostic(runningCase.site()),
            open(runningCase.site(), CURRENT_FILE, source));

    verifyCurrentEvent(command, engine, runningCase, input);
  }

  /// Saves B's exact bytes so the current snapshot includes the new disk digest.
  private static void verifyDidSave(List<String> command, Path engine, RunningCase runningCase)
      throws Exception {
    var buffers = Map.of(DOCUMENT, new LspRuntimeInitialSnapshot.Buffer(B, 2));
    var input =
        new CurrentEvent(
            "didSave",
            new CurrentInputs(buffers, obsoleteElements(), Map.of(DOCUMENT, B)),
            conflictDiagnostic(runningCase.site()),
            didSave(runningCase.site()));

    verifyCurrentEvent(command, engine, runningCase, input);
  }

  /// Closes the only open source and requires the original empty binding to remain current.
  private static void verifyDidClose(List<String> command, Path engine, RunningCase runningCase)
      throws Exception {
    var input =
        new CurrentEvent(
            "didClose",
            new CurrentInputs(Map.of(), List.of(), Map.of()),
            null,
            didClose(runningCase.site()));

    verifyCurrentEvent(command, engine, runningCase, input);
  }

  /// Adds an unused regular data input and requires its digest in the current identity.
  private static void verifyWatchedChange(
      List<String> command, Path engine, RunningCase runningCase) throws Exception {
    var buffers = Map.of(DOCUMENT, new LspRuntimeInitialSnapshot.Buffer(B, 2));
    var input =
        new CurrentEvent(
            "watched change",
            new CurrentInputs(buffers, obsoleteElements(), Map.of(MARKER_FILE, MARKER)),
            conflictDiagnostic(runningCase.site()),
            watchedChange(runningCase.site()));

    verifyCurrentEvent(command, engine, runningCase, input);
  }

  /// Runs one accepted input event against a real held compile and checks both publication points.
  private static void verifyCurrentEvent(
      List<String> command, Path engine, RunningCase runningCase, CurrentEvent input)
      throws Exception {
    Map<String, String> intended = runningCase.intended();
    try (var process =
        new LspRuntimeProcess(
            command, runningCase.site(), TIMEOUT, LspRuntimeProcess.Observation.REQUIRED)) {
      openBaseline(process, runningCase);
      var control = holdObsoleteCompile(process, runningCase.site());

      requireEqual(runningCase.intended(), LspRuntimeCases.contents(runningCase.site()));
      requireEqual(runningCase.intended(), LspRuntimeCases.contents(runningCase.reference()));
      applyInputs(runningCase.reference(), input.inputs().diskWrites());
      intended = LspRuntimeCases.contents(runningCase.reference());
      applyInputs(runningCase.site(), input.inputs().diskWrites());
      requireEqual(intended, LspRuntimeCases.contents(runningCase.site()));
      JsonNode expected =
          input.inputs().buffers().isEmpty()
              ? emptyBinding(runningCase.initial())
              : expectedInputs(
                  engine,
                  runningCase.reference(),
                  input.inputs().buffers(),
                  input.inputs().elements());

      process.sendAll(List.of(input.notification()));
      requireEventResult(process, input.name() + "_before", expected, input.diagnostic());
      control.requireHeldCompileInterrupted();
      requireEqual(intended, LspRuntimeCases.contents(runningCase.site()));
      System.out.println(
          "B held; " + input.name() + " current with exact snapshot; interruption observed");

      control.releaseCompileAndAwaitExit();
      requireEventResult(process, input.name() + "_after", expected, null);
      requireEqual(intended, LspRuntimeCases.contents(runningCase.site()));
      stop(process);
    }
    requireEqual(intended, LspRuntimeCases.contents(runningCase.site()));
    System.out.println(
        "B compiler and FutureTask.run exits observed; exact "
            + input.name()
            + " retained; no extra diagnostics through EOF");
  }

  private record CurrentInputs(
      Map<String, LspRuntimeInitialSnapshot.Buffer> buffers,
      List<JsonNode> elements,
      Map<String, String> diskWrites) {}

  private record CurrentEvent(
      String name, CurrentInputs inputs, JsonNode diagnostic, String notification) {}

  /// Applies only explicit client-owned disk inputs to an independently tracked tree.
  private static void applyInputs(Path site, Map<String, String> writes) throws IOException {
    for (var write : writes.entrySet()) {
      Path target = site.resolve(write.getKey());
      Files.createDirectories(target.getParent());
      Files.writeString(target, write.getValue(), StandardCharsets.UTF_8);
    }
  }

  /// Requires only the current result and the independently specified diagnostic frames.
  private static void requireEventResult(
      LspRuntimeProcess process, String id, JsonNode expected, JsonNode diagnostic)
      throws IOException, InterruptedException {
    var diagnostics = new ArrayList<JsonNode>();
    JsonNode actual = query(process, id, diagnostics);
    requireEqual(expected, actual);
    List<JsonNode> publications = diagnostic == null ? List.of() : List.of(diagnostic);
    requireEqual(publications, diagnostics.stream().map(LspRunningCompile::findings).toList());
  }

  /// A diagnostics notification reduced to the findings it publishes: each diagnostic's code,
  /// cause, place, range, severity and catalog message, without the explanation written for a
  /// reader, which the diagnostic review corpus judges.
  private static JsonNode findings(JsonNode publication) {
    ObjectNode reduced = (ObjectNode) publication.deepCopy();
    for (JsonNode diagnostic : reduced.path("params").path("diagnostics")) {
      ((ObjectNode) diagnostic).remove(List.of("message", "relatedInformation"));
      ((ObjectNode) diagnostic.path("data"))
          .retain("cause", "column", "line", "member", "name", "catalogMessage");
    }
    return reduced;
  }

  /// Establishes A before an independently held B compile is started.
  private static void openBaseline(LspRuntimeProcess process, RunningCase runningCase)
      throws IOException, InterruptedException {
    start(process, runningCase.fixture(), runningCase.site(), runningCase.initial());
    process.sendAll(List.of(open(runningCase.site(), A)));
    requireResult(process, "a", runningCase.expectedA());
  }

  /// Holds B at the real compiler return used by the supersession proof.
  private static LspOperationObserver holdObsoleteCompile(LspRuntimeProcess process, Path site)
      throws IOException, InterruptedException {
    var control = process.compileControl();
    control.holdNextCompile();
    process.sendAll(List.of(change(site, B, 2)));
    control.awaitHeldCompile();
    return control;
  }

  /// Describes the complete syntax refusal notification independently of server output.
  private static JsonNode refusedDiagnostic(Path site) throws IOException {
    String expected =
        """
        {"jsonrpc":"2.0","method":"textDocument/publishDiagnostics","params":{
          "uri":"%s","version":3,"diagnostics":[{"code":"AE1001",
            "data":{"cause":"unexpected_end","column":17,"line":1,"member":null,"name":null,
              "catalogMessage":"The file cannot be read as the .ae language: unexpected_end."},
            "range":{"start":{"line":0,"character":16},"end":{"line":0,"character":17}},
            "severity":1,"source":"ae"}]}}
        """
            .formatted(site.resolve(DOCUMENT).toUri());
    return JSON.readTree(expected);
  }

  /// Derives a complete successful response from independent effective bytes and source ranges.
  private static ObjectNode expected(Path engine, Path reference, Design design)
      throws IOException {
    var buffer = new LspRuntimeInitialSnapshot.Buffer(design.source(), design.version());
    String snapshot =
        LspRuntimeInitialSnapshot.of(engine.getParent(), reference, Map.of(DOCUMENT, buffer));
    var result = JSON.createObjectNode().put("snapshot", snapshot).put("stale", false);
    result.set("versions", JSON.valueToTree(Map.of(DOCUMENT, design.version())));
    result.putArray("elements").add(element(design.name(), design.x(), 0));
    return result;
  }

  /// Derives a complete binding from explicit overlay bytes and independently named elements.
  private static JsonNode expectedInputs(
      Path engine,
      Path site,
      Map<String, LspRuntimeInitialSnapshot.Buffer> buffers,
      List<JsonNode> elements)
      throws IOException {
    String snapshot = LspRuntimeInitialSnapshot.of(engine.getParent(), site, buffers);
    var versions = new TreeMap<String, Integer>();
    buffers.forEach((path, buffer) -> versions.put(path, buffer.version()));
    var result = JSON.createObjectNode().put("snapshot", snapshot).put("stale", true);
    result.set("versions", JSON.valueToTree(versions));
    result.set("elements", JSON.valueToTree(elements));
    return result;
  }

  private static JsonNode emptyBinding(String initial) throws IOException {
    String expected =
        "{\"snapshot\":\"" + initial + "\",\"stale\":false,\"versions\":{},\"elements\":[]}";
    return JSON.readTree(expected);
  }

  private static List<JsonNode> obsoleteElements() throws IOException {
    return List.of(
        element("obsolete_b", DOCUMENT, 4, 0), element("obsolete_conflict", DOCUMENT, 4, 4));
  }

  /// Pins the complete obsolete planning publication independently of a live server response. The
  /// two overlapping elements of one file no longer conflict, so a protection over their cell is
  /// the finding that both get.
  private static JsonNode conflictDiagnostic(Path site) throws IOException {
    String expected =
        """
        {"jsonrpc":"2.0","method":"textDocument/publishDiagnostics","params":{
          "uri":"%s","version":2,"diagnostics":[
            {"code":"AE5001",
             "data":{"cause":"protected","column":7,"line":1,"member":null,"name":"bay.obsolete_b",
               "catalogMessage":"The cells of bay.obsolete_b cannot be planned: protected."},
             "range":{"start":{"line":0,"character":6},"end":{"line":0,"character":16}},
             "severity":1,"source":"ae"},
            {"code":"AE5001",
             "data":{"cause":"protected","column":7,"line":5,"member":null,"name":"bay.obsolete_conflict",
               "catalogMessage":"The cells of bay.obsolete_conflict cannot be planned: protected."},
             "range":{"start":{"line":4,"character":6},"end":{"line":4,"character":23}},
             "severity":1,"source":"ae"}]}}
        """
            .formatted(site.resolve(DOCUMENT).toUri());
    return JSON.readTree(expected);
  }

  private static JsonNode expectedB(Path engine, Path reference) throws IOException {
    var result = expected(engine, reference, new Design("obsolete_b", B, 2, 4));
    result.put("stale", true);
    result.withArray("elements").add(element("obsolete_conflict", 4, 4));
    return result;
  }

  /// Keeps element expectations literal while names, positions and exact identities differ.
  private static JsonNode element(String name, int x, int line) throws IOException {
    return element(name, DOCUMENT, x, line);
  }

  private static JsonNode element(String name, String path, int x, int line) throws IOException {
    String template =
        """
        {"component":"kernel","kind":"cells","lowered":true,"name":"%s","path":"%s",
         "box":{"min":[%d,0,1],"max":[%d,0,1]},
         "range":{"start":{"line":%d,"character":0},"end":{"line":%d,"character":1}}%s}
        """;
    // The later of two elements that set the same cell in one file takes it from the earlier.
    String taken =
        name.equals("obsolete_b")
            ? ",\"taken\":[{\"by\":\"bay.obsolete_conflict\",\"cells\":1}]"
            : "";
    return JSON.readTree(template.formatted("bay." + name, path, x, x, line, line + 3, taken));
  }

  /// Establishes an independently identified disk baseline before opening any overlay.
  private static void start(LspRuntimeProcess process, Path fixture, Path site, String initial)
      throws IOException, InterruptedException {
    process.sendAll(
        List.of(
            WorldTranscript.initialize(
                LspRuntimeCases.lines(fixture.resolve("client.jsonl"), site).getFirst(), "hall")));
    LspRuntimeComparison.requireEqual(
        LspRuntimeCases.lines(fixture.resolve("server.jsonl"), site).getFirst(), read(process));
    process.sendAll(List.of("{\"jsonrpc\":\"2.0\",\"method\":\"initialized\",\"params\":{}}"));
    long deadline = System.nanoTime() + TIMEOUT.toNanos();
    JsonNode result;
    do {
      result = query(process, "initial", new ArrayList<>());
      if (System.nanoTime() - deadline >= 0) {
        throw new IOException("initial compiler did not establish a bound snapshot");
      }
    } while (result.path("snapshot").isNull());
    String expected =
        "{\"snapshot\":\"" + initial + "\",\"stale\":false,\"versions\":{},\"elements\":[]}";
    requireEqual(JSON.readTree(expected), result);
  }

  /// Rejects every notification while awaiting a current result, including obsolete diagnostics.
  private static void requireResult(LspRuntimeProcess process, String id, JsonNode expected)
      throws IOException, InterruptedException {
    var diagnostics = new ArrayList<JsonNode>();
    JsonNode result = query(process, id, diagnostics);
    if (!diagnostics.isEmpty()) {
      throw new IOException("unexpected diagnostics while awaiting " + id + ": " + diagnostics);
    }
    requireEqual(expected, result);
  }

  /// Accepts only the requested response and explicit diagnostic notifications.
  private static JsonNode query(LspRuntimeProcess process, String id, List<JsonNode> diagnostics)
      throws IOException, InterruptedException {
    process.sendAll(List.of(request(id, "ae/elements")));
    long deadline = System.nanoTime() + TIMEOUT.toNanos();
    while (System.nanoTime() - deadline < 0) {
      JsonNode message = JSON.readTree(read(process));
      if (message.path("id").asString().equals(id)
          && message.size() == 3
          && message.path("jsonrpc").asString().equals("2.0")
          && message.has("result")) {
        return message.path("result");
      }
      if (message.path("method").asString().equals("textDocument/publishDiagnostics")) {
        diagnostics.add(message);
      } else {
        throw new IOException("unexpected server frame: " + message);
      }
    }
    throw new IOException("current result timed out: " + id);
  }

  /// Drains the shutdown response and requires no remaining frame through process EOF.
  private static void stop(LspRuntimeProcess process) throws IOException, InterruptedException {
    process.sendAll(List.of(request("shutdown", "shutdown")));
    LspRuntimeComparison.requireEqual(
        "{\"jsonrpc\":\"2.0\",\"id\":\"shutdown\",\"result\":null}", read(process));
    process.sendAll(List.of("{\"jsonrpc\":\"2.0\",\"method\":\"exit\"}"));
    process.requireExit(0);
  }

  private static String read(LspRuntimeProcess process) throws IOException, InterruptedException {
    return process
        .read()
        .orElseThrow(() -> new IOException("server closed before the expected frame"));
  }

  private static void requireEqual(Object expected, Object actual) throws IOException {
    if (!expected.equals(actual)) {
      throw new IOException("expected " + expected + ", got " + actual);
    }
  }

  private static String request(String id, String method) {
    return "{\"jsonrpc\":\"2.0\",\"id\":\"" + id + "\",\"method\":\"" + method + "\"}";
  }

  private static String open(Path site, String source) throws IOException {
    return open(site, DOCUMENT, source);
  }

  private static String open(Path site, String path, String source) throws IOException {
    var params = JSON.createObjectNode();
    params
        .putObject("textDocument")
        .put("uri", site.resolve(path).toUri().toString())
        .put("languageId", "ae")
        .put("version", 1)
        .put("text", source);
    return notification("textDocument/didOpen", params);
  }

  private static String didSave(Path site) throws IOException {
    var params = JSON.createObjectNode();
    params.putObject("textDocument").put("uri", site.resolve(DOCUMENT).toUri().toString());
    return notification("textDocument/didSave", params);
  }

  private static String didClose(Path site) throws IOException {
    var params = JSON.createObjectNode();
    params.putObject("textDocument").put("uri", site.resolve(DOCUMENT).toUri().toString());
    return notification("textDocument/didClose", params);
  }

  private static String watchedChange(Path site) throws IOException {
    var params = JSON.createObjectNode();
    params
        .putArray("changes")
        .addObject()
        .put("type", 1)
        .put("uri", site.resolve(MARKER_FILE).toUri().toString());
    return notification("workspace/didChangeWatchedFiles", params);
  }

  private static String change(Path site, String source, int version) throws IOException {
    var params = JSON.createObjectNode();
    params
        .putObject("textDocument")
        .put("uri", site.resolve(DOCUMENT).toUri().toString())
        .put("version", version);
    params.putArray("contentChanges").addObject().put("text", source);
    return notification("textDocument/didChange", params);
  }

  private static String notification(String method, JsonNode params) throws IOException {
    var message = JSON.createObjectNode().put("jsonrpc", "2.0").put("method", method);
    message.set("params", params);
    return JSON.writeValueAsString(message);
  }

  private static String cells(String name, int x, String block) {
    return """
    cells %s {
      box = { min = [%d, 0, 1] max = [%d, 0, 1] }
      block = "minecraft:%s"
    }
    """
        .formatted(name, x, x, block);
  }
}
