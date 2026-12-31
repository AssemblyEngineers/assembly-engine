package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Finding;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/// Runs each case of the design edit fixtures against the command: the offer each solve makes, the
/// refusal of a solution, the design files a client leaves once it accepts the offers, and what the
/// accepted site then has to solve.
class SolveDesignEditsConformanceTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Path ROOT =
      Path.of(System.getProperty("assembly.fixtureRoot"), "solve-design-edits");
  private static final String SERVED = "served";
  private static final List<String> MODIFIED = List.of("refused content_modified");
  @TempDir Path temp;

  @TestFactory
  Stream<DynamicTest> cases() throws IOException {
    try (var listed = Files.list(ROOT)) {
      return listed
          .filter(Files::isDirectory)
          .filter(directory -> !directory.getFileName().toString().startsWith(SERVED))
          .sorted()
          .toList()
          .stream()
          .map(
              directory -> dynamicTest(directory.getFileName().toString(), () -> check(directory)));
    }
  }

  /// An open document's version and a file on disk are what the offer of a served job is guarded
  /// by, so a change to any of them after the solve refuses the result.
  @Test
  void refusesAServedResultWhenADesignFileItEditsHasChanged() throws Exception {
    Path site = site(StaleCase.read(ROOT.resolve(SERVED)), temp.resolve(SERVED));
    Path walls = site.resolve("bay/walls.ae");
    Path fresh = site.resolve("bay/fresh.ae");
    String captured = Files.readString(walls);

    try (var session = serve(site)) {
      var job = start(session, site);

      var offered = List.of("fresh.ae null create", "walls.ae null edit");
      assertEquals(offered, offeredFiles(session.request("ae/job/result", job)));

      Files.writeString(walls, captured + "\n// changed\n");
      assertEquals(MODIFIED, offeredFiles(session.request("ae/job/result", job)));
      Files.writeString(walls, captured);
      assertEquals(offered, offeredFiles(session.request("ae/job/result", job)));
      Files.writeString(fresh, "");
      assertEquals(MODIFIED, offeredFiles(session.request("ae/job/result", job)));
      Files.delete(fresh);
      // A buffer that nothing has saved takes the path as a file does.
      open(session, fresh, 1, "");
      assertEquals(MODIFIED, offeredFiles(session.request("ae/job/result", job)));
      var close = JSON.createObjectNode();
      close.putObject("textDocument").put("uri", fresh.toUri().toString());
      session.notify("textDocument/didClose", close);
      assertEquals(offered, offeredFiles(session.request("ae/job/result", job)));

      open(session, walls, 7, captured);
      var versioned = List.of("fresh.ae null create", "walls.ae 7 edit");
      assertEquals(versioned, offeredFiles(session.request("ae/job/result", job)));

      var change = JSON.createObjectNode();
      change.putObject("textDocument").put("uri", walls.toUri().toString()).put("version", 8);
      change.putArray("contentChanges").addObject().put("text", captured + "\n// open\n");
      session.notify("textDocument/didChange", change);
      assertEquals(MODIFIED, offeredFiles(session.request("ae/job/result", job)));
      session.shutdown();
    }
  }

  /// The projected edit first names a kit that is broken on disk but repaired in the editor.
  @Test
  void aProposedKitUsesThePinnedOpenTextAndTheReviewUsesTheCurrentText() throws Exception {
    var fixture = StaleCase.read(ROOT.resolve("served-kits"));
    var site = temp.toRealPath().resolve("projected");
    var kinds = fixture.kinds().replace(StaleComponents.DESIGNS, StaleComponents.PROJECTED);
    StaleCase.install(site, kinds, fixture.design(), fixture.solvers(), true, List.of(), Map.of());
    copy(fixture, site, relative -> relative.startsWith("data"));
    var control = Files.createDirectories(site.resolve(StaleCase.CONTROL));
    Files.write(
        control.resolve("edits.mended"),
        Files.readAllLines(fixture.directory().resolve("edits.txt")).stream()
            .filter(line -> line.startsWith("mended "))
            .map(line -> line.substring(7))
            .toList());
    String path = "data/draft.aekit";
    String text = Files.readString(fixture.directory().resolve("open").resolve(path));
    try (var session = serve(site)) {
      open(session, site.resolve("bay").resolve(path), 1, text);
      session.status();
      var result = session.request("ae/job/result", start(session, site, "mended"));
      assertEquals("done", result.path("outcome").asString(), result::toString);
      SolveGuardConformanceTest.guard(result);
      var buffers = JSON.createObjectNode();
      buffers.putObject("bay/" + path).put("version", 1).put("text", text);
      SolveGuardConformanceTest.check(site, List.of(result), buffers, true);
      SolveGuardConformanceTest.check(site, List.of(result), JSON.createObjectNode(), false);
      session.shutdown();
    }
  }

  /// A kit that an edit names for the first time is judged by the text the editor shows, as an
  /// editor compile judges it. A document with no file yet is no kit that a member can name, and
  /// the open text of a kit whose file is not UTF-8 does not stand for it.
  @Test
  void judgesAKitThatAnEditNamesByItsOpenText() throws Exception {
    var c = StaleCase.read(ROOT.resolve("served-kits"));
    Path site = site(c, temp.resolve(c.name()));
    Files.write(site.resolve("bay/data/latin.aekit"), new byte[] {(byte) 0xff});
    Path open = c.directory().resolve("open");

    try (var session = serve(site)) {
      try (var walk = Files.walk(open)) {
        for (Path file : walk.filter(Files::isRegularFile).sorted().toList()) {
          open(
              session,
              site.resolve("bay").resolve(open.relativize(file)),
              1,
              Files.readString(file));
        }
      }
      // A job started before the editor's texts are taken would be judged without them.
      session.status();
      var actual = new ArrayList<String>();
      for (String line : c.run()) {
        if (!line.startsWith("solve ")) continue;
        String element = line.substring("solve ".length());
        actual.add(line);
        var job = start(session, site, element);
        if (element.equals("deleted")) {
          // The solver is held before it proposes, so its job captured a file that is now gone.
          Path control = site.resolve(StaleCase.CONTROL);
          await(control.resolve("holding"));
          Files.delete(site.resolve("bay/data/deleted.aekit"));
          Files.createFile(control.resolve("release"));
        }
        JsonNode result = session.request("ae/job/result", job);
        String outcome = result.path("outcome").stringValue();
        actual.add("outcome " + outcome);
        if (outcome.equals("done")) {
          describe(site, element, result, actual);
        } else {
          actual.add("summary " + result.path("report").path("summary").stringValue());
        }
      }
      assertEquals(worldTrace(c), actual);
      session.shutdown();
    }
  }

  /// A result asked for while the job runs is judged by the design as it was asked, as the solved
  /// element's own file is. A client that finds the file changed since then refuses the offer by
  /// its guard.
  @Test
  void judgesAResultAskedForWhileTheJobRunsByTheTextThenHeld() throws Exception {
    Path site = site(StaleCase.read(ROOT.resolve("served-held")), temp.resolve("served-held"));
    Path walls = site.resolve("bay/walls.ae");

    try (var session = serve(site)) {
      var job = start(session, site);
      String changed = Files.readString(walls) + "\n# changed\n";
      JsonNode answer = answeredAfterWriting(session, site, job, walls, changed);

      assertEquals(MODIFIED, offeredFiles(answer));
      assertEquals(MODIFIED, offeredFiles(session.request("ae/job/result", job)));
      assertEquals(changed, Files.readString(walls));
      assertFalse(Files.exists(site.resolve("bay/fresh.ae")));
      assertFalse(Files.exists(site.resolve(StaleBindings.TABLE)));
      session.shutdown();
    }
  }

  /// The edits are printed when the job ends, against the files the site then has, so a file
  /// written meanwhile where one is to be created fails the job, even for a result already asked
  /// for.
  @Test
  void failsAJobWhenAFileItWouldCreateAppearsWhileItRuns() throws Exception {
    Path site = site(StaleCase.read(ROOT.resolve("served-held")), temp.resolve("served-held"));

    try (var session = serve(site)) {
      var job = start(session, site);
      JsonNode answer = answeredAfterWriting(session, site, job, site.resolve("bay/fresh.ae"), "");

      assertEquals("failed", answer.path("outcome").stringValue());
      assertTrue(answer.path("edit").isNull(), answer::toString);
      assertEquals(
          "java.lang.IllegalArgumentException: refused design edit, new post far: fresh.ae collides"
              + " with another file when letter case and composition are ignored",
          answer.path("report").path("summary").stringValue());
      session.shutdown();
    }
  }

  /// Asks for the result of a job while its solver is held, writes a file while the answer waits,
  /// lets the solver go and gives the answer.
  private static JsonNode answeredAfterWriting(
      PendingSolveSession session, Path site, ObjectNode job, Path file, String text)
      throws Exception {
    Path control = site.resolve(StaleCase.CONTROL);
    await(control.resolve("holding"));
    int asked = session.send("ae/job/result", job);
    // Messages are taken in order, so the answer to this one shows the result request was taken.
    session.reply("ae/job/result", JSON.createObjectNode().put("job", "none"));
    Files.writeString(file, text);
    Files.createFile(control.resolve("release"));
    return session.reply(asked).path("result");
  }

  /// The server on a case's site with its stored files, once it has compiled it.
  private PendingSolveSession serve(Path site) throws Exception {
    var inputs = StaleRun.inputs(site);
    var stored =
        List.of(
            "--snapshot",
            inputs.snapshot().orElseThrow().digits(),
            "--registry",
            inputs.registry().orElseThrow().digits());
    var session = PendingSolveSession.start(site, stored, temp.resolve("served.stderr"));
    session.status();
    return session;
  }

  private static ObjectNode start(PendingSolveSession session, Path site) throws Exception {
    return start(session, site, "trunk");
  }

  /// Start at the exact declaration of the target in the saved design.
  private static ObjectNode start(PendingSolveSession session, Path site, String element)
      throws Exception {
    var start = JSON.createObjectNode().put("component", "test.chain").put("solver", "lay");
    var design = Files.readAllLines(site.resolve("bay/design.ae"));
    int line = 0;
    while (!design.get(line).endsWith(" " + element + " {")) line++;
    start
        .putObject("target")
        .put("path", "bay/design.ae")
        .putObject("start")
        .put("line", line)
        .put("character", 0);
    String directory = session.request("ae/job/start", start).path("directory").asString();
    return JSON.createObjectNode()
        .put("job", directory.substring(".ae-world/jobs/".length(), directory.length() - 1));
  }

  private static void open(PendingSolveSession session, Path file, int version, String text)
      throws IOException {
    var open = JSON.createObjectNode();
    open.putObject("textDocument")
        .put("uri", file.toUri().toString())
        .put("languageId", "ae")
        .put("version", version)
        .put("text", text);
    session.notify("textDocument/didOpen", open);
  }

  private static void await(Path file) throws InterruptedException {
    for (int attempt = 0; attempt < 6000 && !Files.exists(file); attempt++) Thread.sleep(10);
    assertTrue(Files.exists(file), () -> "nothing wrote " + file);
  }

  /// The path, version and guard of each design file a result offers, or why it offers none.
  private static List<String> offeredFiles(JsonNode result) {
    if (result.path("edit").isNull()) {
      return List.of(
          "refused " + result.path("refused").path("reason").asString(result.toString()));
    }
    var files = new ArrayList<String>();
    for (JsonNode change : result.path("edit").path("documentChanges")) {
      if (!change.path("kind").asString().equals("designFile")) continue;
      String uri = change.path("uri").stringValue();
      files.add(
          uri.substring(uri.lastIndexOf('/') + 1)
              + " "
              + change.path("version")
              + (change.path("fingerprint").isNull() ? " create" : " edit"));
    }
    return files;
  }

  /// A case's site with its other design and data files and the edits its solvers propose.
  private Path site(StaleCase c, Path root) throws Exception {
    // The data files are there before the compile that checks what the case says is pending, and
    // the other design files are not, so that it reads `design.ae` alone.
    copy(c, root, relative -> relative.startsWith("data"));
    Path site = SolveStaleConformanceTest.prepare(temp, c, root);
    copy(
        c,
        site,
        relative ->
            relative.toString().endsWith(".ae")
                && !relative.toString().equals("design.ae")
                && !relative.startsWith("after"));
    var edits = new TreeMap<String, List<String>>(CodePointOrder.INSTANCE);
    for (String line : Files.readAllLines(c.directory().resolve("edits.txt"))) {
      int space = line.indexOf(' ');
      edits
          .computeIfAbsent(line.substring(0, space), _ -> new ArrayList<>())
          .add(line.substring(space + 1));
    }
    Path control = Files.createDirectories(site.resolve(StaleCase.CONTROL));
    for (var element : edits.entrySet()) {
      var lines = element.getValue();
      lines = lines.stream().map(line -> line.replace("file=site.ae", "file=assembly.ae")).toList();
      if (!c.locked().isEmpty()) {
        String library = lockedLibrary(site);
        lines = lines.stream().map(line -> line.replace("{library}", library)).toList();
      }
      Files.write(control.resolve("edits." + element.getKey()), lines);
    }
    return site;
  }

  private static void copy(StaleCase c, Path site, Predicate<Path> chosen) throws IOException {
    try (var walk = Files.walk(c.directory())) {
      for (Path file : walk.filter(Files::isRegularFile).sorted().toList()) {
        Path relative = c.directory().relativize(file);
        if (!chosen.test(relative)) continue;
        Path target = site.resolve("bay").resolve(relative);
        Files.createDirectories(target.getParent());
        Files.copy(file, target);
      }
    }
  }

  /// The path of the site's one locked library, as its design files are spelled.
  private static String lockedLibrary(Path site) throws IOException {
    try (var listed = Files.list(site.resolve(".ae-world/libraries"))) {
      return ".ae-world/libraries/" + listed.findFirst().orElseThrow().getFileName();
    }
  }

  /// Performs the steps of `run.txt`, each of which adds the lines that follow it. A line that is
  /// not a step is what an earlier step printed.
  private void check(Path directory) throws Exception {
    var c = StaleCase.read(directory);
    Path site = site(c, temp.resolve(c.name()));
    var actual = new ArrayList<String>();
    var offers = new ArrayList<StaleAcceptance.Offer>();
    for (String line : c.run()) {
      String[] words = line.split(" ", -1);
      switch (words[0]) {
        case "solve" -> {
          actual.add(line);
          offers.clear();
          offers.addAll(solve(site, words[1], actual));
        }
        case "stale" -> {
          actual.add(line);
          offers.clear();
          offers.addAll(stale(site, actual));
        }
        case "accept" -> accept(c, site, offers, actual);
        case "reject" -> actual.add("reject");
        case "plan" -> {
          actual.add("plan");
          actual.addAll(plan(site));
        }
        default -> {}
      }
    }
    assertEquals(worldTrace(c), actual);
    if (Files.exists(directory.resolve("stdout.txt"))) text(c);
  }

  /// Keep the original golden trace, translating only the world-visible identifiers and paths.
  private static List<String> worldTrace(StaleCase c) {
    return c.run().stream()
        .map(line ->
            line.replace("member edits of ", "member edits of bay.")
                .replace("protection allowing ", "protection allowing bay.")
                .replace(
                    "an edit does not fit the declaration of ",
                    "an edit does not fit the declaration of bay.")
                .replace(".ae/libraries/", ".ae-world/libraries/")
                .replace("site.ae/x.ae", "assembly.ae/x.ae")
                .replace(
                    "site.ae is no design file that the site has or could have",
                    "the file is outside the editable assembly designs"))
        .toList();
  }

  /// The text a run prints, with each job's id left out.
  private void text(StaleCase c) throws Exception {
    Path site = site(c, temp.resolve(c.name() + "-text"));
    var arguments = new ArrayList<>(command(site, "--stale"));
    arguments.remove("--json");
    var run = CaseFiles.run(arguments, site);
    assertEquals("", run.err());
    assertEquals(
        Files.readString(c.directory().resolve("stdout.txt")),
        run.out()
            .replaceAll("[0-9a-f]{64}", "JOB")
            .replace(".ae-world/jobs/", ".ae/jobs/")
            .replace("bay.", ""));
  }

  /// The files a person's design and solves live in, by path and content.
  private static Map<String, String> authored(Path site) throws IOException {
    var files = new TreeMap<String, String>(SolveStaleConformanceTest.entries(site));
    files.keySet().removeIf(path -> path.startsWith(".ae") && !path.equals(StaleBindings.TABLE));
    return files;
  }

  private List<String> command(Path site, String... arguments) throws IOException {
    var inputs = StaleRun.inputs(site);
    var command = new ArrayList<>(List.of("--json", "solve", "--assembly", "bay"));
    command.addAll(List.of(arguments));
    command.add("--snapshot");
    command.add(inputs.snapshot().orElseThrow().digits());
    command.add("--registry");
    command.add(inputs.registry().orElseThrow().digits());
    return command;
  }

  /// The events of one run of the command, which changes no file of the design or the solves.
  private List<JsonNode> events(Path site, List<String> arguments) throws Exception {
    var before = authored(site);
    var run = CaseFiles.run(arguments, site);
    assertEquals("", run.err());
    assertEquals(before, authored(site), "a solve writes nothing outside .ae");
    var schema = SolveConformanceTest.eventsSchema();
    var events = new ArrayList<JsonNode>();
    for (String line : run.out().lines().toList()) {
      assertEquals(List.of(), List.copyOf(schema.validate(JSON.readTree(line))), line);
      events.add(JSON.readTree(line));
    }
    return events;
  }

  private List<StaleAcceptance.Offer> solve(Path site, String element, List<String> actual)
      throws Exception {
    String component =
        Files.readString(site.resolve("world.lock")).contains("\"test.other\"")
            ? "test.other"
            : "test.chain";
    var solvedBefore = staged(site);
    var events = events(site, command(site, element, "--component", component, "--solver", "lay"));
    JsonNode result = events.getLast().path("result");
    assertTrue(result.isObject(), () -> events.getLast().toString());
    String outcome = result.path("outcome").stringValue();
    actual.add("outcome " + outcome);
    if (!outcome.equals("done")) {
      actual.add("summary " + result.path("report").path("summary").stringValue());
      assertFalse(result.path("edit").isObject(), result::toString);
      assertEquals(solvedBefore, staged(site), "a refused solve stages no solved file");
      return List.of();
    }
    describe(site, element, result, actual);
    return List.of(new StaleAcceptance.Offer(element, result));
  }

  /// The solved files that jobs have staged.
  private static List<Path> staged(Path site) throws IOException {
    Path jobs = site.resolve(".ae-world/jobs");
    if (!Files.isDirectory(jobs)) return List.of();
    try (var walk = Files.walk(jobs)) {
      return walk.filter(file -> file.endsWith("solution")).sorted().toList();
    }
  }

  private List<StaleAcceptance.Offer> stale(Path site, List<String> actual) throws Exception {
    var events = events(site, command(site, "--stale"));
    var elements = new TreeMap<String, String>();
    var offers = new ArrayList<StaleAcceptance.Offer>();
    for (JsonNode event : events) {
      if (event.path("event").stringValue().equals("job")) {
        var element = SolveStaleConformanceTest.local(event.path("element").stringValue());
        elements.put(event.path("job").stringValue(), element);
        actual.add("job " + element);
      }
    }
    var terminal = events.getLast();
    if (!terminal.path("event").stringValue().equals("finished")) {
      actual.add("failed " + terminal.path("result").path("report").path("summary").stringValue());
      return offers;
    }
    for (JsonNode result : terminal.path("review")) {
      String element = elements.get(result.path("job").stringValue());
      describe(site, element, result, actual);
      offers.add(new StaleAcceptance.Offer(element, result));
    }
    if (terminal.has("pending")) {
      var names = new ArrayList<String>();
      terminal
          .path("pending")
          .forEach(name -> names.add(SolveStaleConformanceTest.local(name.stringValue())));
      actual.add("pending " + String.join(" ", names));
    }
    return offers;
  }

  /// One line for each change of an offer, in the offer's order.
  private static void describe(Path site, String element, JsonNode result, List<String> actual)
      throws IOException {
    for (JsonNode change : result.path("edit").path("documentChanges")) {
      String kind = change.path("kind").stringValue();
      if (kind.equals("solutionBindings") || kind.equals("solveGuard")) continue;
      if (!kind.equals("designFile")) {
        actual.add("change " + element + " " + kind);
        continue;
      }
      Path file = Path.of(URI.create(change.path("uri").stringValue()));
      assertEquals(true, change.path("version").isNull(), change::toString);
      actual.add(
          "change "
              + element
              + " designFile "
              + site.resolve("bay").relativize(file.toAbsolutePath()).toString().replace('\\', '/')
              + (change.path("fingerprint").isNull() ? " create" : " edit"));
    }
    var refusal = result.path("refused");
    if (refusal.isString()) actual.add("refused " + refusal.stringValue());
  }

  /// Refuses a set that holds a kind of change it does not know, then accepts the set whole and
  /// compares each design file it edited with the case's `after` file.
  private void accept(
      StaleCase c, Path site, List<StaleAcceptance.Offer> offers, List<String> actual)
      throws IOException {
    if (offers.isEmpty()) {
      actual.add("accept refused no_offer");
      return;
    }
    var unknown = new ArrayList<StaleAcceptance.Offer>();
    for (var offer : offers) {
      var result = offer.result().deepCopy();
      // A job that offered nothing has no changes, and the lines compared later say so.
      if (result.path("edit").path("documentChanges")
          instanceof tools.jackson.databind.node.ArrayNode changes) {
        changes.addObject().put("kind", "another");
      }
      unknown.add(new StaleAcceptance.Offer(offer.element(), result));
    }
    assertEquals("unknown_change", StaleAcceptance.refusal(site, unknown).orElseThrow().reason());

    if (offers.stream().anyMatch(offer -> offer.result().path("edit").isNull())) {
      var refusal = StaleAcceptance.refusal(site, offers).orElseThrow();
      actual.add("accept refused " + refusal.reason());
      return;
    }
    var review = StaleAcceptance.WorldReview.read(site, offers);
    var refusal = review.check();
    if (refusal.isPresent()) {
      actual.add("accept refused " + refusal.orElseThrow().reason());
      return;
    }
    var before = authored(site);
    var edited = new ArrayList<String>();
    for (var offer : offers) {
      for (JsonNode change : offer.result().path("edit").path("documentChanges")) {
        if (!change.path("kind").stringValue().equals("designFile")) continue;
        Path file = Path.of(URI.create(change.path("uri").stringValue()));
        String path =
            site.resolve("bay").relativize(file.toAbsolutePath()).toString().replace('\\', '/');
        if (!edited.contains(path)) edited.add(path);
      }
    }

    var undo = review.commit();
    for (String path : edited) {
      assertEquals(
          Files.readString(c.directory().resolve("after").resolve(path), StandardCharsets.UTF_8),
          Files.readString(site.resolve("bay").resolve(path), StandardCharsets.UTF_8),
          path);
    }
    var accepted = authored(site);
    undo.run();
    var restored = authored(site);
    restored.keySet().removeIf(path -> path.endsWith("/") && !before.containsKey(path));
    assertEquals(before, restored);
    review.commit();
    assertEquals(accepted, authored(site));
    actual.add("accept");
  }

  /// The compile's pending and error findings that name an element.
  private static List<String> plan(Path site) throws Exception {
    var lines = new ArrayList<String>();
    var inputs = StaleRun.inputs(site);
    for (var diagnostic : StaleRun.compile(site, inputs).result().findings()) {
      if (diagnostic.standing() == Finding.Standing.WARNING) continue;
      var finding = diagnostic.finding();
      lines.add(
          finding.code().text()
              + " "
              + finding.cause().text()
              + (finding instanceof Finding.Named named
                  ? " " + SolveStaleConformanceTest.local(named.name())
                  : "")
              + " "
              + diagnostic.standing().name().toLowerCase(Locale.ROOT));
    }
    lines.sort(CodePointOrder.INSTANCE);
    return lines;
  }
}
