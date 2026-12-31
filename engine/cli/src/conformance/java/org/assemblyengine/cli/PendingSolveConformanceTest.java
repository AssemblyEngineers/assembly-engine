package org.assemblyengine.cli;

import static org.assemblyengine.cli.PendingSolveSession.JSON;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.editor.EditorResult;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/// Runs every pending solve case through a real editor compile, the packaged language server, `ae
/// plan` with and without stages, a standalone `ae solve` and a job of `ae serve`, on a site that
/// realizes the case's premises.
class PendingSolveConformanceTest {
  private static final Path CASES = PendingSolveSite.FIXTURES.resolve("pending-solve");
  private static final String SHARED = "base";
  private static final String TARGET = "route";
  @TempDir Path temp;

  @TestFactory
  Stream<DynamicTest> cases() throws IOException {
    List<Path> cases;
    try (var listed = Files.list(CASES)) {
      cases =
          listed
              .filter(Files::isDirectory)
              .filter(path -> !path.getFileName().toString().equals(SHARED))
              .sorted()
              .toList();
    }
    assertFalse(cases.isEmpty(), "pending solve has no cases");
    return cases.stream()
        .map(path -> dynamicTest(path.getFileName().toString(), () -> check(path)));
  }

  private void check(Path fixture) throws Exception {
    String name = fixture.getFileName().toString();
    var routes = PendingSolveSite.CASES.get(name);
    assertTrue(routes != null, "no site realizes the case " + name);
    JsonNode input = JSON.readTree(Files.readString(fixture.resolve("input.json")));
    JsonNode expected = JSON.readTree(Files.readString(fixture.resolve("expected.json")));

    var previous = Optional.ofNullable(PendingSolveSite.PREVIOUS.get(name));
    var site = PendingSolveSite.install(temp.resolve(name), previous.orElse(routes));
    editor(site, routes, previous.isPresent(), input, expected);

    assertEquals(expected.path("compile").path("findings"), compile(site, input));
    plan(site, expected.path("plan"));
    Optional<List<String>> offered = solved(site, expected.path("solveAdmitted").asBoolean());
    // The findings of these cases leave the route's problem whole, so the server offers on a site
    // the command refuses too.
    List<String> served = served(site, name);
    offered.ifPresent(changes -> assertEquals(changes, served));
  }

  /// A finding of form of another element, here a box that reaches outside the bounds, leaves no
  /// element's problem whole, so the server has nothing to start a solve from.
  @Test
  void servesNoSolveOverAFindingOfFormElsewhere() throws Exception {
    var routes =
        List.of(new PendingSolveSite.Route("route", "mode = 1", PendingSolveSite.Solved.NONE));
    var site = PendingSolveSite.install(temp.resolve("form"), routes);
    Files.writeString(
        site.root().resolve(PendingSolveSite.DESIGN),
        """

        cells far {
          box = {
            min = [16, 64, 0]
            max = [16, 64, 0]
          }
          block = "minecraft:stone"
        }
        """,
        StandardOpenOption.APPEND);
    try (var session = PendingSolveSession.start(site, temp.resolve("form-stderr"))) {
      session.published();
      JsonNode reply = session.reply("ae/job/start", startOfRoute());
      assertEquals(
          "Content modified", reply.path("error").path("message").asString(), reply::toString);
      assertEquals(-32801, reply.path("error").path("code").asInt(), reply::toString);
      session.shutdown();
    }
  }

  /// The server solves from the checkpoint of the last compile that bound, so a design that has
  /// stopped binding is still solved. Its edit waits for the file to read again.
  @Test
  void servesASolveOfTheLastBoundDesign() throws Exception {
    var site =
        PendingSolveSite.install(temp.resolve("unbound"), PendingSolveSite.CASES.get("mixed"));
    try (var session = PendingSolveSession.start(site, temp.resolve("unbound-stderr"))) {
      JsonNode diagnostics = session.published().diagnostics();
      Files.writeString(site.root().resolve(PendingSolveSite.DESIGN), "route {");
      session.changed(site, PendingSolveSite.DESIGN);
      assertNotEquals(diagnostics, session.published().diagnostics());

      JsonNode result = solvedBy(session);
      assertEquals("done", result.path("outcome").asString(), result::toString);
      assertEquals("syntax", result.path("refused").path("reason").asString(), result::toString);
      assertTrue(result.path("edit").isNull(), result::toString);
      session.shutdown();
    }
  }

  /// Compiles in the packaged server, after an earlier solve when the case has one, and compares
  /// the diagnostics, both statuses' counts and the retained element geometry.
  private void editor(
      PendingSolveSite site,
      List<PendingSolveSite.Route> routes,
      boolean earlier,
      JsonNode input,
      JsonNode expected)
      throws Exception {
    try (var session = PendingSolveSession.start(site, temp.resolve("serve-stderr"))) {
      PendingSolveSession.Published published = session.published();
      if (earlier) {
        assertPrevious(session, input.path("geometry"));
        site.design(routes);
        session.changed(
            site, PendingSolveSite.DESIGN, "bay/data/solved/route.answer", StaleBindings.TABLE);
        published = session.published();
      }

      JsonNode counts = expected.path("compile").path("counts");
      assertEquals(counts, published.status().path("counts"), published.status().toString());
      assertEquals(counts, session.request("ae/status").path("counts"));
      assertEquals(expected.path("diagnostics"), diagnostics(published.diagnostics()));
      assertEquals(expected.path("elements"), elements(session, expected.path("elements")));
      session.shutdown();
    }
  }

  /// Requires the earlier solve to have set each cell the case says an element set before.
  private static void assertPrevious(PendingSolveSession session, JsonNode geometry)
      throws Exception {
    JsonNode elements = session.request("ae/elements");
    for (JsonNode premise : geometry) {
      if (!premise.has("previousX")) continue;
      JsonNode runs = runs(session, elements, "bay." + premise.path("name").asString());
      assertEquals(1, runs.size(), runs.toString());
      assertEquals(premise.path("previousX").asInt(), runs.path(0).path("x").asInt());
    }
  }

  /// The diagnostics as the case projects them: a pending root's message, category and steps, and
  /// any diagnostic's standing, beside the fields every diagnostic has.
  private static JsonNode diagnostics(JsonNode published) {
    ArrayNode projected = JSON.createArrayNode();
    for (JsonNode diagnostic : published) {
      JsonNode data = diagnostic.path("data");
      boolean root =
          data.path("standing").asString().equals("pending")
              && diagnostic.path("code").asString().equals("AE3005");
      ObjectNode kept = projected.addObject();
      for (String field : List.of("code", "severity", "source", "range")) {
        kept.set(field, diagnostic.path(field));
      }
      String name = data.path("name").asString();
      String local = SolveStaleConformanceTest.local(name);
      if (root) kept.put("message", diagnostic.path("message").asString().replace(name, local));

      ObjectNode fields = kept.putObject("data");
      List<String> names =
          new ArrayList<>(List.of("catalogMessage", "cause", "name", "line", "column"));
      if (data.has("standing")) names.add("standing");
      if (root) names.addAll(List.of("category", "fixes", "steps"));
      names.forEach(field -> fields.set(field, data.path(field)));
      fields.put("name", local);
      fields.put("catalogMessage", data.path("catalogMessage").asString().replace(name, local));
    }
    return projected;
  }

  /// Each element the case names, with its box and runs as the element and cell replies give them.
  private static JsonNode elements(PendingSolveSession session, JsonNode named) throws Exception {
    JsonNode elements = session.request("ae/elements");
    var declared = new ArrayList<String>();
    elements.path("elements").forEach(element -> declared.add(element.path("name").asString()));
    var listed = new ArrayList<String>();
    named.forEach(element -> listed.add("bay." + element.path("name").asString()));
    assertEquals(listed.stream().sorted().toList(), declared.stream().sorted().toList());

    ArrayNode projected = JSON.createArrayNode();
    for (String name : listed) {
      JsonNode element = element(elements, name);
      ObjectNode kept = projected.addObject().put("name", SolveStaleConformanceTest.local(name));
      kept.set("lowered", element.path("lowered"));
      if (element.has("box")) kept.set("box", element.path("box"));
      kept.set("runs", runs(session, elements, name));
    }
    return projected;
  }

  /// The runs of a lowered element, and none for an element the server says was not lowered.
  private static JsonNode runs(PendingSolveSession session, JsonNode elements, String name)
      throws Exception {
    JsonNode element = element(elements, name);
    var params =
        JSON.createObjectNode()
            .put("path", element.path("path").asString())
            .put("snapshot", elements.path("snapshot").asString());
    params.set("start", element.path("range").path("start"));
    JsonNode reply = session.reply("ae/elementCells", params);
    if (!element.path("lowered").asBoolean()) {
      assertEquals("Element was not lowered", reply.path("error").path("message").asString());
      return JSON.createArrayNode();
    }

    ArrayNode runs = JSON.createArrayNode();
    for (JsonNode run : reply.path("result").path("runs")) {
      ObjectNode kept = runs.addObject();
      for (String field : List.of("x", "y", "z", "length", "role", "block")) {
        if (run.has(field)) kept.set(field, run.path(field));
      }
    }
    return runs;
  }

  private static JsonNode element(JsonNode elements, String name) {
    for (JsonNode element : elements.path("elements")) {
      if (element.path("name").asString().equals(name)) return element;
    }
    throw new AssertionError("no element " + name + " in " + elements);
  }

  /// The findings of an editor compile with their standing, after checking that the site raised one
  /// at each place the case's premises give, in order.
  private static JsonNode compile(PendingSolveSite site, JsonNode input) throws Exception {
    var inputs =
        new EditorInputs(
            Optional.of(new DigestPrefix(site.snapshot())),
            Optional.of(new DigestPrefix(PendingSolveSite.REGISTRY)));
    List<EditorResult.Diagnostic> findings =
        StaleRun.compile(site.root(), inputs).result().findings();

    var premises = new ArrayList<String>();
    input.path("findings").forEach(f -> premises.add(f.path("name").asString() + ":" + line(f)));
    var places = new ArrayList<String>();
    ArrayNode projected = JSON.createArrayNode();
    for (EditorResult.Diagnostic diagnostic : findings) {
      var named = (Finding.Named) diagnostic.finding();
      var at = (Place.Position) named.place();
      places.add(SolveStaleConformanceTest.local(named.name()) + ":" + at.line());
      projected
          .addObject()
          .put("code", named.code().text())
          .put("cause", named.cause().text())
          .put(
              "message",
              named.message().replace(named.name(), SolveStaleConformanceTest.local(named.name())))
          .put("name", SolveStaleConformanceTest.local(named.name()))
          .put("path", at.path().substring("bay/".length()))
          .put("line", at.line())
          .put("column", at.column())
          .put("standing", diagnostic.standing().text());
    }
    assertEquals(premises, places);
    return projected;
  }

  private static int line(JsonNode premise) {
    return premise.path("line").asInt();
  }

  /// Plans with and without stages. A case with a pending root requires the refusal and no plan
  /// directory; any other publishes its plan as before.
  private static void plan(PendingSolveSite site, JsonNode expected) throws Exception {
    var json = new ArrayList<>(List.of("--json", "plan", "--assembly", "bay"));
    json.addAll(site.stored());
    var staged = new ArrayList<>(json);
    staged.addAll(List.of("--stage", "1"));
    Path plans = site.root().resolve(".ae-world/plans");

    if (expected.isNull()) {
      var run = CaseFiles.run(json, site.root());
      assertEquals(ExitCode.FINISHED.status(), run.status(), run.printed());
      JsonNode terminal = JSON.readTree(run.out().lines().toList().getLast());
      assertEquals("finished", terminal.path("event").asString());
      assertFalse(terminal.has("reason"));
      return;
    }

    for (var arguments : List.of(json, staged)) {
      var run = CaseFiles.run(arguments, site.root());
      int exit =
          expected.path(arguments.contains("--stage") ? "stagedExit" : "unstagedExit").asInt();
      assertEquals(exit, run.status(), run.printed());
      assertEquals("", run.err());
      JsonNode terminal =
          JSON.readTree(TerminalAssertions.legacy(run.out()).lines().toList().getLast());
      for (JsonNode entry : terminal.path("findings")) {
        ObjectNode finding = (ObjectNode) entry;
        String name = finding.path("name").asString();
        String local = SolveStaleConformanceTest.local(name);
        finding.put("name", local);
        finding.put("message", finding.path("message").asString().replace(name, local));
        finding.put("path", finding.path("path").asString().substring("bay/".length()));
      }
      assertEquals(expected.path("event"), terminal, run.out());
      JsonNode explained = JSON.readTree(run.out().lines().toList().getLast());
      for (JsonNode entry : explained.path("findings")) {
        String standing =
            entry.has("standing")
                ? entry.path("standing").asString()
                : entry.path("code").asString().equals("AE5007") ? "warning" : "error";
        assertEquals(standing, entry.at("/explanation/standing").asString());
      }
    }

    var text = new ArrayList<>(List.of("plan", "--assembly", "bay"));
    text.addAll(site.stored());
    var run = CaseFiles.run(text, site.root());
    assertEquals(expected.path("text").asString(), run.out().lines().toList().getLast());
    assertEquals(expected.path("published").asBoolean(), Files.exists(plans), plans.toString());
  }

  /// The changes standalone `ae solve` of the route offered, or none when it refused without
  /// starting its worker. The language server the case ran first may have left entries in the job
  /// directory, so a refusal must leave it as it was and an admission must add to it.
  private static Optional<List<String>> solved(PendingSolveSite site, boolean admitted)
      throws Exception {
    var starts = new AtomicInteger();
    var command =
        new SolveCommand((root, selected) -> {
          starts.incrementAndGet();
          return new ChildLauncher(root, selected).startStandalone();
        });
    command.element = TARGET;
    command.assembly = "bay";
    command.component = PendingSolveSite.COMPONENT;
    command.solver = "route";
    command.snapshot = new DigestPrefix(site.snapshot());
    command.registry = new DigestPrefix(PendingSolveSite.REGISTRY);

    var out = new ByteArrayOutputStream();
    var events =
        new EventSink(
            Rendering.JSON,
            InputStream.nullInputStream(),
            new PrintStream(out),
            new PrintStream(new ByteArrayOutputStream()));
    List<String> before = jobs(site);
    ExitCode exit = command.run(site.root(), events);
    String output = out.toString(StandardCharsets.UTF_8);

    boolean finished = exit == ExitCode.FINISHED;
    assertEquals(admitted, finished, output);
    assertEquals(finished ? 1 : 0, starts.get(), output);
    assertEquals(finished, !jobs(site).equals(before), output);
    assertTrue(finished || exit == ExitCode.REFUSED, output);
    if (!finished) return Optional.empty();
    return Optional.of(
        changes(site, JSON.readTree(output.lines().toList().getLast()).path("result")));
  }

  /// The changes `ae serve` offers when it solves the route of the same site.
  private List<String> served(PendingSolveSite site, String name) throws Exception {
    try (var session = PendingSolveSession.start(site, temp.resolve(name + "-job-stderr"))) {
      session.published();
      List<String> changes = changes(site, solvedBy(session));
      session.shutdown();
      return changes;
    }
  }

  /// The parameters that start a solve of the route, the first element of the design.
  private static ObjectNode startOfRoute() {
    var start =
        JSON.createObjectNode().put("component", PendingSolveSite.COMPONENT).put("solver", "route");
    start
        .putObject("target")
        .put("path", PendingSolveSite.DESIGN)
        .putObject("start")
        .put("line", 0)
        .put("character", 0);
    return start;
  }

  /// The result of a job of the session that solves the route.
  private static JsonNode solvedBy(PendingSolveSession session) throws Exception {
    String directory = session.request("ae/job/start", startOfRoute()).path("directory").asString();
    var job =
        JSON.createObjectNode()
            .put("job", directory.substring(".ae-world/jobs/".length(), directory.length() - 1));
    return session.request("ae/job/result", job);
  }

  /// A result's changes with the site's root and the job's id left out, which the two solves differ
  /// in. The server names its site as the directory it runs in, so its URIs hold a `.` part.
  private static List<String> changes(PendingSolveSite site, JsonNode result) throws IOException {
    var offer = new StaleAcceptance.Offer(TARGET, result);
    var review = StaleAcceptance.WorldReview.read(site.root(), List.of(offer));
    assertTrue(review.check().isEmpty(), result::toString);
    String root = WorkerResult.fileUri(site.root()).value();
    String job = result.path("job").asString();
    String fingerprint = SolveGuardConformanceTest.guard(result).path("fingerprint").asString();
    var changes = new ArrayList<String>();
    for (JsonNode change : result.path("edit").path("documentChanges")) {
      String text = change.toString().replace("/./", "/").replace(root, "file:///site");
      changes.add(text.replace(job, "J").replace(fingerprint, "guard"));
    }
    assertFalse(changes.isEmpty(), result.toString());
    return changes;
  }

  /// The entries of the site's job directory, sorted, and none when it is absent.
  private static List<String> jobs(PendingSolveSite site) throws IOException {
    Path jobs = site.root().resolve(".ae-world/jobs");
    if (!Files.isDirectory(jobs)) return List.of();
    try (var listed = Files.list(jobs)) {
      return listed.map(path -> path.getFileName().toString()).sorted().toList();
    }
  }
}
