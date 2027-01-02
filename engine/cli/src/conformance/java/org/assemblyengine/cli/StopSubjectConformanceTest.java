package org.assemblyengine.cli;

import static org.assemblyengine.cli.StopSubjectProcess.JSON;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.stream.Stream;
import org.assemblyengine.authoring.api.Stop;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.serve.ToolBinding;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/// Replays the stop subject corpus against the authoring values, capture and packaged commands.
class StopSubjectConformanceTest {
  private static final Path FIXTURES = StopSubjectSite.FIXTURES.resolve("solver-stop-subjects");
  @TempDir Path temp;

  @Test
  void marksTheWrittenRowAndItsTemplateChainWithoutChangingTheReport() throws Exception {
    var fixture = StopSubjectSite.FIXTURES.resolve("templates/stops");
    var site = StopSubjectSite.install(temp.resolve("templates"), JSON.createObjectNode());
    var definitions = site.root().resolve("bay/notes.ae");
    Files.copy(fixture.resolve("definitions.txt"), definitions);
    Files.copy(fixture.resolve("written.txt"), site.root().resolve("bay/dawn.ae"));
    var stops = JSON.readTree(Files.readString(fixture.resolve("stops.json")));
    var empty = JSON.createArrayNode();
    site.solve("", "Cannot settle", stops, empty, empty, StopSubjectSite.Release.IMMEDIATE);

    JsonNode live;
    try (var server = StopSubjectProcess.serve(site.root())) {
      server.initialize(site.root());
      live = server.result(server.start("dawn"));
      server.shutdown();
    }
    assertTrue(
        SolveConformanceTest.schema("serve-job.schema.json").validate(live).isEmpty(),
        live.toString());
    var terminal = StopSubjectProcess.solve(site.root(), "dawn", "stopped");
    assertTerminal("stopped", terminal);
    assertEquals(1, terminal.path("findings").size());
    var result = terminal.path("result");
    var saved = jobDirectory(site.root(), result).resolve("result.json");
    assertEquals(result, JSON.readTree(Files.readAllBytes(saved)));
    assertEquals(result.path("report"), live.path("report"));
    var expected = JSON.createObjectNode().put("outcome", "stopped");
    expected.putObject("report").put("summary", "Cannot settle").set("stops", stops);
    expected.putArray("files");
    assertObservation(expected, result, "template stops");

    var evidence = terminal.at("/findings/0/explanation");
    var run = StaleRun.run(site.root(), Rendering.JSON, StaleRun.Interruption.NONE);
    assertEquals(ExitCode.REFUSED, run.exit(), run.out());
    var stale = JSON.readTree(run.out().lines().toList().getLast());
    assertEquals(evidence.path("primary"), stale.at("/findings/0/explanation/primary"));
    assertEquals(evidence.path("related"), stale.at("/findings/0/explanation/related"));
    var places = JSON.createArrayNode().add(evidence.path("primary"));
    evidence.path("related").forEach(places::add);
    assertEquals(JSON.readTree(Files.readString(fixture.resolve("places.json"))), places);
    var links = live.path("stopPlaces");
    int[] marked = {0, 11, 20, 26, 31, 37, 38, 44};
    assertEquals(marked.length, links.size());
    for (int i = 0; i < marked.length; i++) {
      var link = links.get(i);
      var place = places.get(marked[i]);
      assertEquals(i + 1, link.path("index").asInt());
      var source = site.root().resolve(place.path("path").asString());
      assertEquals(
          Fingerprint.of(Files.readAllBytes(source)).digits(), link.path("hash").asString());
      for (String key : java.util.List.of("path", "start", "end")) {
        assertEquals(place.path(key), link.path(key));
      }
    }
  }

  @Test
  void marksTheWrittenFieldsOfTheSecondNestedRowInDirectAndStaleSolves() throws Exception {
    var bindings = fixture("capture.json").path("bindings");
    var site = StopSubjectSite.install(temp.resolve("nested"), bindings);
    String text =
        """
        platform pad {
          rows = [{ base = 1 }, { base = 1 level = 8 }]
          pulse first { level = 8 }
          pulse second { level = 8 }
        }
        """;
    Files.writeString(site.root().resolve("bay/pad.ae"), text);
    var stops =
        JSON.readTree(
            """
            [
              {"reason":"optional","box":{"min":[0,0,0],"max":[0,0,0]},
               "subject":{"element":"pad","member":"rows","row":0,"field":"level"}},
              {"reason":"unaddressed","box":{"min":[0,0,0],"max":[0,0,0]}},
              {"reason":"by name","box":{"min":[0,0,0],"max":[0,0,0]},
               "subject":{"element":"pad","member":"beats","row":1,"field":"key"}},
              {"reason":"by value","box":{"min":[0,0,0],"max":[0,0,0]},
               "subject":{"element":"pad","member":"beats","row":1,"field":"level"}},
              {"reason":"same value","box":{"min":[0,0,0],"max":[0,0,0]},
               "subject":{"element":"pad","member":"beats","row":1,"field":"level"}},
              {"reason":"inline","box":{"min":[0,0,0],"max":[0,0,0]},
               "subject":{"element":"pad","member":"rows","row":1,"field":"level"}},
              {"reason":"whole row","box":{"min":[0,0,0],"max":[0,0,0]},
               "subject":{"element":"pad","member":"rows","row":1}}
            ]
            """);
    var empty = JSON.createArrayNode();
    site.solve("", "Cannot settle", stops, empty, empty, StopSubjectSite.Release.IMMEDIATE);
    var direct = StopSubjectProcess.solve(site.root(), "pad", "stopped");
    assertTerminal("stopped", direct);
    assertEquals(
        "Cannot settle", direct.at("/result/report/summary").asString(), direct.toString());
    var run = StaleRun.run(site.root(), Rendering.JSON, StaleRun.Interruption.NONE);
    assertEquals(ExitCode.REFUSED, run.exit(), run.out());
    var stale = JSON.readTree(run.out().lines().toList().getLast());
    var evidence = direct.at("/findings/0/explanation");
    assertEquals(evidence.path("primary"), stale.at("/findings/0/explanation/primary"));
    assertEquals(evidence.path("related"), stale.at("/findings/0/explanation/related"));
    assertEquals("[4,9]", evidence.at("/primary/start").toString());
    assertEquals("[4,15]", evidence.at("/primary/end").toString());
    assertEquals("[4,26]", evidence.at("/related/0/start").toString());
    assertEquals("[4,27]", evidence.at("/related/0/end").toString());
    assertEquals(evidence.at("/related/0/start"), evidence.at("/related/1/start"));
    assertEquals("same value", evidence.at("/related/1/message").asString());
    assertEquals(4, evidence.path("related").size());
    assertEquals("[2,44]", evidence.at("/related/2/start").toString());
    assertEquals("[2,45]", evidence.at("/related/2/end").toString());
    assertEquals("[2,25]", evidence.at("/related/3/start").toString());
    assertEquals("[2,47]", evidence.at("/related/3/end").toString());
  }

  /// Enumerates the corpus rather than selecting known cases.
  @TestFactory
  Stream<DynamicTest> stopSubjects() throws Exception {
    JsonNode scenarios = fixture("scenarios.json");
    JsonNode expected = fixture("expected.json");
    JsonNode bindings = fixture("capture.json").path("bindings");
    assertFalse(scenarios.isEmpty(), "solver stop subject fixtures have no scenarios");
    assertEquals(expected.propertyNames(), scenarios.propertyNames());
    var capture = StopSubjectSite.install(temp.resolve("capture"), bindings).binding();

    return scenarios.properties().stream()
        .map(entry ->
            dynamicTest(
                entry.getKey(),
                () -> {
                  String name = entry.getKey();
                  check(name, entry.getValue(), expected.path(name), bindings, capture);
                }));
  }

  /// Applies the fixture to the surface it observes: a record, binding, job, or editor association.
  private void check(
      String name, JsonNode scenario, JsonNode expected, JsonNode bindings, ToolBinding capture)
      throws Exception {
    if (scenario.has("reason")) {
      assertEquals(expected, construct(scenario));
    } else if (scenario.has("returned")) {
      results(name, scenario, expected, bindings);
    } else if (scenario.has("bindings")) {
      editor(name, scenario, expected, bindings);
    } else {
      var resolution = StopSubjects.resolve(subject(scenario), capture);
      assertEquals(expected.asString(), resolution.name().toLowerCase(Locale.ROOT));
    }
  }

  /// Compares the live job, terminal event and saved result to the same golden report
  /// independently.
  private void results(String name, JsonNode scenario, JsonNode expected, JsonNode bindings)
      throws Exception {
    String target = scenario.path("target").asString();
    String outcome = expected.path("outcome").asString();
    var live = StopSubjectSite.install(temp.resolve(name + "-live"), bindings);
    configure(live, scenario);
    JsonNode links;
    try (var server = StopSubjectProcess.serve(live.root())) {
      server.initialize(live.root());
      JsonNode result = server.result(server.start(target));
      assertTrue(
          SolveConformanceTest.schema("serve-job.schema.json").validate(result).isEmpty(),
          result.toString());
      assertObservation(expected, result, "ae/job/result");
      links = result.path("stopPlaces");
      assertArtifacts(live.root(), result, expected);
      server.shutdown();
    }

    var standalone = StopSubjectSite.install(temp.resolve(name + "-standalone"), bindings);
    configure(standalone, scenario);
    JsonNode terminal = StopSubjectProcess.solve(standalone.root(), target, outcome);
    assertTerminal(outcome, terminal);
    JsonNode result = terminal.path("result");
    assertObservation(expected, result, "terminal result");
    Path directory = jobDirectory(standalone.root(), result);
    byte[] bytes = Files.readAllBytes(directory.resolve("result.json"));
    JsonNode saved = JSON.readTree(bytes);
    assertObservation(expected, saved, "saved result");
    assertEquals(result, saved, "the event and the saved result carry the same full object");
    assertFalse(saved.has("stopPlaces"));
    if (outcome.equals("stopped")) comparePlaces(links, terminal);
    int end = bytes.length - 1;
    assertTrue(bytes[end] == '\n', "saved result ends with a newline");
    assertInstanceOf(ReadResult.Accepted.class, CanonicalJson.read(Arrays.copyOf(bytes, end)));
    assertArtifacts(standalone.root(), saved, expected);
  }

  private static void comparePlaces(JsonNode links, JsonNode terminal) {
    var explanation = terminal.at("/findings/0/explanation");
    var places = JSON.createArrayNode();
    if (!explanation.path("primary").isNull()) places.add(explanation.path("primary"));
    explanation.path("related").forEach(places::add);
    assertEquals(links.size(), places.size());
    for (int i = 0; i < links.size(); i++) {
      var link = links.get(i);
      var place = places.get(i);
      for (String key : java.util.List.of("path", "start", "end")) {
        assertEquals(link.path(key), place.path(key));
      }
      var stop = terminal.at("/result/report/stops").get(link.path("index").asInt());
      assertEquals(stop.path("reason"), place.path("message"));
    }
  }

  private static void configure(StopSubjectSite site, JsonNode scenario) throws IOException {
    String member = scenario.path("returned").asString().equals("SOLUTION") ? "answer" : "";
    site.solve(
        member,
        scenario.path("summary").asString(),
        scenario.path("stops"),
        scenario.path("diagnostics"),
        scenario.path("stage"),
        StopSubjectSite.Release.IMMEDIATE);
  }

  /// The retained result cannot publish a solver failure as a successful or ordinary stopped job.
  private static void assertTerminal(String outcome, JsonNode terminal) {
    if (outcome.equals("done")) {
      assertEquals("finished", terminal.path("event").asString(), terminal.toString());
      return;
    }
    assertEquals("refused", terminal.path("event").asString(), terminal.toString());
    JsonNode finding = terminal.path("findings").get(0);
    assertEquals("AE8026", finding.path("code").asString());
    assertEquals(
        outcome.equals("failed") ? "solver_failed" : "stopped", finding.path("cause").asString());
  }

  /// Compares the job-relative file names and the exact stop order and optional wire keys.
  private static void assertObservation(JsonNode expected, JsonNode result, String surface) {
    var observed = JSON.createObjectNode().put("outcome", result.path("outcome").asString());
    var report = result.path("report").deepCopy();
    for (var stop : report.path("stops")) {
      if (stop.has("subject")) localSubject((ObjectNode) stop.path("subject"));
    }
    observed.set("report", report);
    var files = observed.putArray("files");
    String prefix = ".ae-world/jobs/" + result.path("job").asString() + "/";
    assertTrue(result.path("files").isArray(), result.toString());
    for (JsonNode file : result.path("files")) {
      assertTrue(file.asString().startsWith(prefix), file.toString());
      files.add(file.asString().substring(prefix.length()));
    }
    var world = (ObjectNode) expected.deepCopy();
    if (expected.path("outcome").asString().equals("done")) {
      var inventory = world.putArray("files");
      inventory.add("bindings.json").add("evidence.json");
      expected.path("files").forEach(inventory::add);
    }
    assertEquals(world, observed, surface);
  }

  /// Report subjects cross the editor boundary with the owning assembly attached.
  private static void localSubject(ObjectNode subject) {
    subject.put("element", SolveStaleConformanceTest.local(subject.path("element").asString()));
  }

  /// Checks the on-disk outcome as well as the claimed files and absence of an applied edit.
  private static void assertArtifacts(Path root, JsonNode result, JsonNode expected) {
    Path directory = jobDirectory(root, result);
    assertTrue(Files.isDirectory(directory), directory.toString());
    for (JsonNode file : expected.path("files")) {
      assertTrue(Files.isRegularFile(directory.resolve(file.asString())), file.toString());
    }
    assertTrue(Files.notExists(root.resolve("bay/data/solved/pad.answer")));

    if (!expected.path("outcome").asString().equals("done")) {
      assertTrue(result.path("edit").isNull(), result.toString());
      assertTrue(Files.notExists(directory.resolve("solution")));
      assertTrue(Files.notExists(directory.resolve("store")));
    }
  }

  private static Path jobDirectory(Path root, JsonNode result) {
    String job = result.path("job").asString();
    assertTrue(job.matches("[0-9a-f]{64}"), result.toString());
    return root.resolve(".ae-world/jobs").resolve(job);
  }

  /// Finishes a pinned solve after a fresh view removes a row, then resolves only surviving
  /// targets.
  private void editor(String name, JsonNode scenario, JsonNode expected, JsonNode bindings)
      throws Exception {
    var site = StopSubjectSite.install(temp.resolve(name), bindings);
    var empty = JSON.createArrayNode();
    var pad = site.root().resolve("bay/pad.ae");
    String original = Files.readString(pad).replace("\n", "\r\n") + "# 😀\r\n";
    Files.writeString(pad, original);
    String hash = Fingerprint.of(Files.readAllBytes(pad)).digits();
    site.solve(
        "",
        "held for a new binding",
        scenario.path("stops"),
        empty,
        empty,
        StopSubjectSite.Release.AFTER_REBIND);
    try (var server = StopSubjectProcess.serve(site.root())) {
      String pinned = server.initialize(site.root());
      String job = server.start("pad");
      server.awaitProgress(job);
      site.design(scenario.path("bindings"));
      server.reopen(site.root().resolve("bay/pad.ae"));
      assertNotEquals(pinned, server.currentSnapshot());
      site.release();

      JsonNode result = server.result(job);
      assertEquals("stopped", result.path("outcome").asString(), result.toString());
      assertEquals(expected, associations(result.path("report").path("stops"), site.binding()));
      var places = result.path("stopPlaces");
      assertEquals(3, places.size());
      assertEquals(0, places.get(0).path("index").asInt());
      var field = places.get(1);
      assertEquals(2, field.path("index").asInt());
      assertEquals("bay/pad.ae", field.path("path").asString());
      assertEquals(hash, field.path("hash").asString());
      assertEquals(1, field.at("/start/0").asInt());
      assertEquals(1, field.at("/end/0").asInt());
      assertEquals(
          "-59",
          original
              .lines()
              .toList()
              .getFirst()
              .substring(field.at("/start/1").asInt() - 1, field.at("/end/1").asInt() - 1));
      assertEquals(3, places.get(2).path("index").asInt());
      server.shutdown();
    }
  }

  /// Keeps every report row; only the engine-resolvable subjects become setting associations.
  private static JsonNode associations(JsonNode stops, ToolBinding view) {
    var rows = JSON.createArrayNode();
    for (JsonNode stop : stops) {
      ObjectNode row = ((ObjectNode) stop).deepCopy();
      JsonNode target = row.remove("subject");
      if (target != null) localSubject((ObjectNode) target);
      if (target != null
          && StopSubjects.resolve(subject(target), view) == StopSubjects.Resolution.ACCEPTED) {
        row.set("setting", target);
      }
      rows.add(row);
    }
    return rows;
  }

  /// Calls the public overloads directly, including the overload that refuses a missing subject.
  private static JsonNode construct(JsonNode scenario) {
    try {
      JsonNode bounds = scenario.path("box");
      Box box =
          bounds.isNull() ? null : new Box(point(bounds.path("min")), point(bounds.path("max")));
      JsonNode target = scenario.path("subject");
      String reason = scenario.path("reason").stringValue();
      var stop =
          target.isMissingNode()
              ? new Stop(reason, box)
              : new Stop(reason, box, target.isNull() ? null : subject(target));
      return JSON.readTree(CanonicalJson.write(JobReport.stop(stop)));
    } catch (IllegalArgumentException | NullPointerException invalid) {
      return JSON.getNodeFactory().stringNode(invalid.getClass().getSimpleName());
    }
  }

  /// Uses each subject overload unless the input deliberately supplies a field with no row.
  private static StopSubject subject(JsonNode target) {
    Name element = name(target.path("element"));
    Name member = name(target.path("member"));
    JsonNode row = target.path("row");
    JsonNode field = target.path("field");
    if (row.isMissingNode()) {
      return field.isMissingNode()
          ? new StopSubject(element, member)
          : new StopSubject(element, member, OptionalInt.empty(), Optional.of(name(field)));
    }
    return field.isMissingNode()
        ? new StopSubject(element, member, row.intValue())
        : new StopSubject(element, member, row.intValue(), name(field));
  }

  private static Name name(JsonNode node) {
    return node.isNull() ? null : new Name(node.asString());
  }

  private static Position point(JsonNode node) {
    return new Position(
        node.path(0).longValue(), node.path(1).longValue(), node.path(2).longValue());
  }

  private static JsonNode fixture(String leaf) throws IOException {
    return JSON.readTree(Files.readString(FIXTURES.resolve(leaf), StandardCharsets.UTF_8));
  }
}
