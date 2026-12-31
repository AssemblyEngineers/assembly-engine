package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;
import org.assemblyengine.canonical.json.Fingerprint;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/// Runs the `broken-text` fixtures: a component that hands over half of a surrogate pair, one way
/// for each element, seen through `ae plan`, `ae lsp`, `ae serve` and `ae solve`.
class BrokenTextConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "broken-text");
  private static final String TEXTS = "fixture.brokentext";
  private static final String SOUND = "post sound { mode = 0 at = 20 }\n";

  @TempDir Path temp;

  @Test
  void planGivesEveryTextItsFinding() throws Exception {
    Site site = site(design("plan"), texts());
    var run = CaseFiles.run(site.arguments("--json", "plan"), site.root());

    assertEquals("", run.err());
    assertEquals(ExitCode.FINISHED.status(), run.status(), run.out());
    var findings = new ArrayList<String>();
    var messages = new ArrayList<String>();
    List<String> design = design("plan").lines().toList();
    for (JsonNode finding : findings(run.out())) {
      String element = design.get(finding.path("line").asInt() - 1).split(" ", -1)[1];
      findings.add(
          finding.path("code").asString() + " " + finding.path("cause").asString() + " " + element);
      messages.add(finding.path("message").asString());
    }
    assertEquals(sorted(golden("plan/findings.txt")), sorted(findings), run.out());
    assertEquals(sorted(golden("plan/messages.txt")), sorted(messages), run.out());

    String report = report(site);
    assertTrue(report.contains("\"whole\":\"whole 😀\""), report);
    assertTrue(!report.contains("worded") && !report.contains("keyed"), report);
    assertTrue(!report.contains("listed"), report);
  }

  @Test
  void lspPublishesEveryFindingAndGoesOn() throws Exception {
    servedDiagnostics("lsp");
  }

  @Test
  void servePublishesEveryFindingAndGoesOn() throws Exception {
    servedDiagnostics("serve");
  }

  @Test
  void aBrokenConditionRefusesItsRegistration() throws Exception {
    Site site =
        site(
            "",
            component("fixture.brokenwall", "wall", "Wall", false),
            component("fixture.brokenfloor", "floor", "Floor", false));
    var run = CaseFiles.run(site.arguments("--json", "plan"), site.root());

    var findings = new ArrayList<String>();
    for (JsonNode finding : findings(run.out())) {
      String message = finding.path("message").asString();
      String name = message.contains("wall") ? "wall" : "floor";
      findings.add(
          finding.path("code").asString() + " " + finding.path("cause").asString() + " " + name);
      assertEquals("The component cannot register " + name + ": malformed_block.", message);
    }
    assertEquals(sorted(golden("conditions/findings.txt")), sorted(findings), run.printed());

    for (String server : List.of("lsp", "serve")) {
      try (var session = session(server, site)) {
        List<String> published = published(session);
        assertEquals(2, published.size(), published::toString);
        assertTrue(published.stream().allMatch(text -> text.contains("malformed_block")));
        session.shutdown();
      }
    }
  }

  @Test
  void anExceptionKeepsTheRestOfItsMessage() throws Exception {
    Site site = site("post thrown { mode = 99 at = 0 }\n", texts());
    var run = CaseFiles.run(site.arguments("--json", "plan"), site.root());

    assertEquals(ExitCode.ENGINE_FAULT.status(), run.status(), run.printed());
    assertTrue(run.out().contains("broke �"), run.printed());
  }

  @Test
  void aSolveWithABrokenTextEndsFailed() throws Exception {
    Site site = site(design("solve"), texts());
    var outcomes = new ArrayList<String>();
    for (String line : design("solve").lines().toList()) {
      String element = line.split(" ", -1)[1];
      var arguments = site.arguments("--json", "solve", element);
      arguments.addAll(List.of("--component", TEXTS, "--solver", "answer"));
      var run = CaseFiles.run(arguments, site.root());
      JsonNode terminal = PendingSolveSession.JSON.readTree(run.out().lines().toList().getLast());
      outcomes.add(outcome(element, terminal.path("result")));
    }
    assertEquals(golden("solve/outcomes.txt"), outcomes);

    var served = new ArrayList<String>();
    try (var session = session("serve", site)) {
      published(session);
      int number = 0;
      for (String line : design("solve").lines().toList()) {
        String element = line.split(" ", -1)[1];
        served.add(outcome(element, solve(session, number++)));
      }
      session.shutdown();
    }
    assertEquals(golden("solve/outcomes.txt"), served);
  }

  @Test
  void aToolProposalWithABrokenTextIsRefused() throws Exception {
    Site site = site("post sound { mode = 0 at = 0 }\n", texts());
    try (var session = session("serve", site)) {
      published(session);

      JsonNode refused = session.reply("ae/tool/begin", tool("noted"));
      assertTrue(refused.has("error"), refused::toString);

      JsonNode begun = session.request("ae/tool/begin", tool("whole"));
      assertTrue(begun.has("session"), begun::toString);
      session.shutdown();
    }
  }

  /// The diagnostics of the design of the `plan` case through a server, then none once the design
  /// holds only a sound element.
  private void servedDiagnostics(String server) throws Exception {
    Site site = site(design("plan"), texts());
    try (var session = session(server, site)) {
      assertEquals(sorted(golden("plan/messages.txt")), sorted(published(session)));

      Files.writeString(site.root().resolve(PendingSolveSite.DESIGN), SOUND);
      changed(session, site);
      assertEquals(List.of(), published(session));
      session.shutdown();
    }
  }

  private static ObjectNode tool(String name) {
    var params = PendingSolveSession.JSON.createObjectNode();
    params.put("component", TEXTS).put("tool", name);
    var target = params.putObject("target").put("path", PendingSolveSite.DESIGN);
    target.putObject("start").put("line", 0).put("character", 0);
    return params;
  }

  private static JsonNode solve(PendingSolveSession session, int line) throws Exception {
    var start = PendingSolveSession.JSON.createObjectNode();
    start.put("component", TEXTS).put("solver", "answer");
    var target = start.putObject("target").put("path", PendingSolveSite.DESIGN);
    target.putObject("start").put("line", line).put("character", 0);
    String directory = session.request("ae/job/start", start).path("directory").asString();
    var job =
        PendingSolveSession.JSON
            .createObjectNode()
            .put("job", directory.substring(".ae-world/jobs/".length(), directory.length() - 1));
    return session.request("ae/job/result", job);
  }

  private static String outcome(String element, JsonNode result) {
    return element
        + " "
        + result.path("outcome").asString()
        + " "
        + result.path("report").path("summary").asString();
  }

  private PendingSolveSession session(String server, Site site) throws Exception {
    return PendingSolveSession.start(
        server, site.root(), site.stored(), Files.createTempFile(temp, server, ".err"));
  }

  private static void changed(PendingSolveSession session, Site site) throws IOException {
    var changes = PendingSolveSession.JSON.createArrayNode();
    changes
        .addObject()
        .put("uri", site.root().resolve(PendingSolveSite.DESIGN).toUri().toString())
        .put("type", 2);
    session.notify(
        "workspace/didChangeWatchedFiles",
        PendingSolveSession.JSON.createObjectNode().set("changes", changes));
  }

  /// The finding message of each error and warning a compile published, up to the status of the
  /// first compile that read the stored snapshot. A diagnostic's own message explains it instead.
  private static List<String> published(PendingSolveSession session) throws Exception {
    JsonNode status;
    do {
      status = session.status();
    } while (!status.path("snapshot").path("state").asString().equals("loaded"));
    var messages = new ArrayList<String>();
    for (JsonNode notification : session.taken("textDocument/publishDiagnostics")) {
      for (JsonNode diagnostic : notification.path("params").path("diagnostics")) {
        messages.add(diagnostic.path("data").path("catalogMessage").asString());
      }
    }
    return messages;
  }

  /// The findings of every event a JSON run printed.
  private static List<JsonNode> findings(String out) {
    var findings = new ArrayList<JsonNode>();
    for (String line : out.lines().toList()) {
      PendingSolveSession.JSON.readTree(line).path("findings").forEach(findings::add);
    }
    return findings;
  }

  /// The one report file of the one plan the site holds.
  private static String report(Site site) throws IOException {
    try (var files = Files.walk(site.root().resolve(".ae-world/plans"))) {
      Path report =
          files
              .filter(path -> path.getFileName().toString().equals("brokentext.note.json"))
              .findFirst()
              .orElseThrow();
      return Files.readString(report, StandardCharsets.UTF_8);
    }
  }

  private static List<String> sorted(List<String> lines) {
    var sorted = new ArrayList<>(lines);
    Collections.sort(sorted);
    return sorted;
  }

  private static List<String> golden(String file) throws IOException {
    return Files.readAllLines(FIXTURES.resolve(file), StandardCharsets.UTF_8).stream()
        .map(line ->
            line.contains(" cannot be lowered:")
                ? "bay." + line
                : line.replace("span of ", "span of bay.")
                    .replace("member edits of ", "member edits of bay."))
        .toList();
  }

  private static String design(String name) throws IOException {
    return Files.readString(FIXTURES.resolve(name).resolve("routes.ae"));
  }

  /// A site of the components with the design and the stored files.
  private record Site(Path root, List<String> stored) {
    /// The command's words, then those that select the stored files.
    List<String> arguments(String... words) {
      var arguments = new ArrayList<>(List.of(words));
      arguments.addAll(List.of("--assembly", "bay"));
      arguments.addAll(stored);
      return arguments;
    }
  }

  /// A component jar before it is written.
  private record Jar(String id, List<FixtureZip.Entry> entries) {}

  private static Jar texts() throws IOException, URISyntaxException {
    return component(TEXTS, "engine", "Entry", true);
  }

  private Site site(String design, Jar... jars) throws IOException {
    Path root = Files.createTempDirectory(temp, "site").toRealPath();
    Path components = Files.createDirectories(root.resolve(".ae-world/components"));
    var locked = new ArrayList<String>();
    var uses = new ArrayList<String>();
    for (Jar jar : jars) {
      byte[] bytes = FixtureZip.write(jar.entries());
      Fingerprint fingerprint = Fingerprint.of(bytes);
      Files.write(components.resolve(fingerprint.digits() + ".jar"), bytes);
      locked.add("\"" + jar.id() + "\":\"" + fingerprint.text() + "\"");
      uses.add("\"" + jar.id() + "\"");
    }
    Collections.sort(locked);
    Files.writeString(
        root.resolve("world.lock"),
        "{\"components\":{" + String.join(",", locked) + "},\"libraries\":{}}");
    PendingSolveSite.installWorld(root, String.join(", ", uses));
    Files.writeString(root.resolve(PendingSolveSite.DESIGN), design, StandardCharsets.UTF_8);
    String snapshot = StaleRun.inputs(root).snapshot().orElseThrow().digits();
    return new Site(root, List.of("--snapshot", snapshot, "--registry", PendingSolveSite.REGISTRY));
  }

  /// A locked component jar of the classes of one fixture package, with an authoring part when
  /// asked.
  private static Jar component(String id, String part, String entry, boolean authoring)
      throws IOException, URISyntaxException {
    String entries = "fixture.brokentext." + part + "." + entry;
    var files = new ArrayList<>(classes(part));
    String descriptor =
        "{\"id\":\""
            + id
            + "\",\"api\":\"0.5.25\",\"requires\":[],\"exports\":[],\"entry\":\""
            + entries
            + "\"";
    if (authoring) {
      descriptor +=
          ",\"authoring\":{\"api\":\"0.2.6\",\"entry\":\"fixture.brokentext.authoring.Entry\","
              + "\"exports\":[]}";
      files.add(
          new FixtureZip.Entry(
              "META-INF/assembly/authoring.jar",
              new FixtureZip.Bytes(FixtureZip.write(classes("authoring")))));
    }
    files.add(
        new FixtureZip.Entry(
            "component.json",
            new FixtureZip.Bytes((descriptor + "}").getBytes(StandardCharsets.UTF_8))));
    return new Jar(id, files);
  }

  /// The class files of a fixture package.
  private static List<FixtureZip.Entry> classes(String part)
      throws IOException, URISyntaxException {
    String directory = "fixture/brokentext/" + part;
    var location =
        Objects.requireNonNull(
            BrokenTextConformanceTest.class.getClassLoader().getResource(directory), directory);
    try (var files = Files.list(Path.of(location.toURI()))) {
      var names =
          files
              .map(path -> path.getFileName().toString())
              .filter(name -> name.endsWith(".class"))
              .sorted()
              .collect(Collectors.toList());
      var entries = new ArrayList<FixtureZip.Entry>();
      for (String name : names) {
        entries.add(
            new FixtureZip.Entry(
                directory + "/" + name,
                new FixtureZip.Bytes(Files.readAllBytes(Path.of(location.toURI()).resolve(name)))));
      }
      return entries;
    }
  }
}
