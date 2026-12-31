package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.editor.DesignChange;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.solve.DesignRewrite;
import org.assemblyengine.serve.ToolBinding;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/// Runs each case of the fixtures of a solve that answers for several solved members: what each job
/// captures, what its offer holds and in which order, what a client leaves once it accepts the set,
/// and what a second run then has to solve.
class SolveSeveralMembersConformanceTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Path ROOT =
      Path.of(System.getProperty("assembly.fixtureRoot"), "solve-several-members");
  private static final String SERVED = "served";
  private static final String PENDING = "pending.txt";

  /// Where the context of a solved file starts, after the magic, the version and its length.
  private static final int CONTEXT = 13;

  @TempDir Path temp;

  /// A saved site of a case and the offers of the run that solved it.
  private record Solved(Path site, List<StaleAcceptance.Offer> offers, JsonNode worldResult) {}

  @TestFactory
  Stream<DynamicTest> cases() throws IOException {
    // `not-solved` holds a case for each name it refuses.
    try (var walk = Files.walk(ROOT)) {
      return walk
          .filter(directory -> Files.exists(directory.resolve("design.ae")))
          .filter(directory -> !directory.endsWith(SERVED))
          .sorted()
          .toList()
          .stream()
          .map(directory ->
              dynamicTest(ROOT.relativize(directory).toString(), () -> check(directory)));
    }
  }

  private void check(Path directory) throws Exception {
    var c = StaleCase.read(directory);
    Path site = prepare(c);
    var run = StaleRun.run(site, Rendering.JSON, StaleRun.Interruption.NONE);
    assertEquals("", run.err());
    var events = events(run.out());

    var findings = new ArrayList<String>();
    for (JsonNode finding : events.getLast().path("findings")) {
      findings.add(SolveStaleConformanceTest.written(finding));
    }
    assertEquals(c.findings(), findings, run::out);

    var actual = new ArrayList<String>();
    var offers = reviewed(c, site, events, actual);
    boolean accepted = !offers.isEmpty() && accept(c, site, offers, actual);
    actual.add("exit " + run.exit().status());
    if (accepted) {
      if (events.getLast().has("pending")) second(c, site, actual);
      else again(site);
    }
    assertEquals(c.run(), actual);

    if (Files.exists(directory.resolve(PENDING))) pending(c);
    if (Files.exists(directory.resolve("block.txt"))) tookBack(c, site, events);
  }

  /// The lines of a run: its jobs, the entries of its offers and the elements it lists as pending.
  private static List<StaleAcceptance.Offer> reviewed(
      StaleCase c, Path site, List<JsonNode> events, List<String> actual) throws IOException {
    jobs(site, events, actual);
    var offers = offers(events);
    for (var offer : offers) {
      assertTrue(OfferEnvelope.Transport.STANDALONE.accepts(offer.result()), offer::toString);
      invariants(c, site, offer);
      describe(site, offer, actual);
    }
    if (events.getLast().has("pending")) {
      var pending = new ArrayList<String>();
      events
          .getLast()
          .path("pending")
          .forEach(name -> pending.add(SolveStaleConformanceTest.local(name.stringValue())));
      actual.add("pending " + String.join(" ", pending));
    }
    return offers;
  }

  /// A second run on a site that the first left with elements to solve, whose solver gives what it
  /// gave and edits no design.
  private static void second(StaleCase c, Path site, List<String> actual) throws Exception {
    try (var control = Files.list(site.resolve(StaleCase.CONTROL))) {
      for (Path file : control.toList()) {
        if (file.getFileName().toString().startsWith("edits.")) Files.delete(file);
      }
    }
    var run = StaleRun.run(site, Rendering.JSON, StaleRun.Interruption.NONE);
    assertEquals("", run.err());
    actual.add("again");
    reviewed(c, site, events(run.out()), actual);
    actual.add("exit " + run.exit().status());
  }

  /// A solver that leaves a member out leaves its element to solve, which the text of a run says.
  @Test
  void theTextOfARunNamesWhatALeftOutMemberLeavesPending() throws Exception {
    Path site = prepare(StaleCase.read(ROOT.resolve("left-absent")));
    var run = StaleRun.run(site, Rendering.TEXT, StaleRun.Interruption.NONE);
    assertTrue(
        run.out()
            .endsWith(
                "pending: bay.cut, bay.span; run `ae solve --stale` again once the set is accepted\n"),
        run.out());
  }

  /// The files of one solve record the same reads, and each is judged by the context that names its
  /// own member, so no solver whose work is done when it returns makes one of them stale alone. The
  /// check of a design edit is therefore handed files made apart, to hold that it puts each into
  /// the edited site and judges each there.
  @Test
  void aDesignEditIsRefusedWhenAnyOneOfTheFilesWouldBeStale() throws Exception {
    var c = StaleCase.read(ROOT.resolve("both"));
    var files = bootstrap(c);
    Path site = Files.createTempDirectory(temp, "check").toRealPath();
    StaleCase.install(site, c.kinds(), c.design(), c.solvers(), true, List.of(), Map.of());
    var captured = StaleRun.compile(site, StaleRun.inputs(site));
    var binding = ToolBinding.read(captured.checkpoint().orElseThrow());
    byte[] solved = files.get("span.solved");
    byte[] formation = files.get("span.formation");

    var current = checked(site, binding, solved, formation);
    assertInstanceOf(DesignRewrite.Written.class, current, current::toString);
    for (var refused :
        List.of(
            checked(site, binding, outdated(solved, "solved"), formation),
            checked(site, binding, solved, outdated(formation, "formation")))) {
      var reason = assertInstanceOf(DesignRewrite.Refused.class, refused, refused::toString);
      assertTrue(reason.reason().contains("would be stale"), reason::reason);
    }
  }

  /// What the engine says to a new guard box beside the two solved files of the bridge.
  private static DesignRewrite checked(
      Path site, ToolBinding binding, byte[] solved, byte[] formation) throws Exception {
    var facts = binding.facts();
    var bridge =
        facts.elements().stream()
            .filter(element -> element.name().equals("bay.span"))
            .findFirst()
            .orElseThrow();
    var files =
        List.of(
            new DesignRewrite.SolvedFile(
                "solved", "data/solved/span.solved", new EditorResult.Source(solved)),
            new DesignRewrite.SolvedFile(
                "formation", "data/solved/span.formation", new EditorResult.Source(formation)));
    var wall =
        new DesignChange.Guard(
            "wall", new EditorResult.Box(0, 70, 0, 3, 72, 3), Optional.empty(), List.of());
    return Engine.rewriteDesign(
        site,
        new DesignRewrite.Request(
            binding.sources(),
            binding.metadata().orElseThrow(),
            facts.load().orElseThrow(),
            facts.authoring().orElseThrow(),
            facts.inputs().orElse(List.of()),
            new DesignRewrite.Origin.Solved(bridge, files),
            Set.of("test.chain"),
            List.of(wall),
            Map.of()));
  }

  /// The solved file as a solve of a wider site would have written it.
  private static byte[] outdated(byte[] file, String member) throws IOException {
    var context = context(file);
    ((ArrayNode) context.at("/bounds/1")).set(0, JSON.getNodeFactory().numberNode(99));
    var payload = Engine.solvedPayload(file, member);
    byte[] bytes = new byte[payload.remaining()];
    payload.get(bytes);
    return Engine.solvedEnvelope(JSON.writeValueAsBytes(context), bytes);
  }

  /// Every solved entry names the version of the open design, which a client checks before it
  /// writes.
  @Test
  void everySolvedEntryOfAServedOfferNamesTheVersionOfTheOpenDesign() throws Exception {
    Path site = prepare(StaleCase.read(ROOT.resolve(SERVED)));
    try (var session = serve(site)) {
      Path design = site.resolve("bay/design.ae");
      var open = JSON.createObjectNode();
      open.putObject("textDocument")
          .put("uri", design.toUri().toString())
          .put("languageId", "ae")
          .put("version", 7)
          .put("text", Files.readString(design));
      session.notify("textDocument/didOpen", open);
      session.status();

      JsonNode result = session.request("ae/job/result", start(session, site));
      var solved = entries(result, "solvedFile");
      assertEquals(2, solved.size(), result::toString);
      for (JsonNode entry : solved) {
        assertEquals(7, entry.path("version").asInt(), entry::toString);
      }
      session.shutdown();
    }
  }

  /// The client refuses an offer whose entries the schema takes in any order.
  @Test
  void theClientRefusesAnOfferInAnotherOrderAlthoughItFitsTheSchema() throws Exception {
    var three = solve("order");
    for (int[] order : List.of(new int[] {0, 2, 1}, new int[] {1, 0, 2}, new int[] {2, 1, 0})) {
      assertRefused("wrong_order", three, reordered(three, order));
    }

    var both = solve("both");
    for (int[] order :
        List.of(
            new int[] {1, 0, 2, 3},
            new int[] {0, 2, 1, 3},
            new int[] {0, 1, 3, 2},
            new int[] {0, 3, 1, 2})) {
      assertRefused("wrong_order", both, reordered(both, order));
    }
  }

  @Test
  void theClientChecksTheGuardOfEveryEntry() throws Exception {
    var solved = solve("both");
    var offer = solved.offers().getFirst();

    var other = (ObjectNode) offer.result().deepCopy();
    ((ObjectNode) other.at("/edit/documentChanges/1"))
        .put("designFingerprint", "sha256:" + "0".repeat(64));
    assertRefused("guard_mismatch", solved, new StaleAcceptance.Offer(offer.element(), other));

    Path staged = path(offer.result().at("/edit/documentChanges/1/oldUri").stringValue());
    Files.write(staged, new byte[] {'x'}, StandardOpenOption.APPEND);
    assertRefused("staged_modified", solved, offer);
  }

  /// A stale sibling leaves the element pending. Damage to the sibling, a changed table or a
  /// damaged proposal still prevents approval of the entire review.
  @Test
  void partialReviewRequiresTheExactSiblingBindingsAndProposedEnvelope() throws Exception {
    Path site = prepare(StaleCase.read(ROOT.resolve("left-stale")));
    var run = StaleRun.run(site, Rendering.JSON, StaleRun.Interruption.NONE);
    var review = offers(events(run.out())).stream().map(StaleAcceptance.Offer::result).toList();
    assertEquals(3, review.size(), run::out);
    var open = JSON.createObjectNode();
    SolveGuardConformanceTest.check(site, review, open, true);
    var sibling = site.resolve("bay/data/solved/span.formation");
    var table = site.resolve(StaleBindings.TABLE);
    var proposed = path(review.get(1).at("/edit/documentChanges/0/oldUri").asString());
    for (var file : List.of(sibling, table, proposed)) {
      byte[] original = Files.readAllBytes(file);
      Files.write(file, new byte[] {0});
      SolveGuardConformanceTest.check(site, review, open, false);
      Files.write(file, original);
    }
    SolveGuardConformanceTest.check(site, review, open, true);
  }

  /// A solve through the server offers what a solve from the command line offers.
  @Test
  void aServedSolveGivesTheOfferOfAStandaloneOne() throws Exception {
    var c = StaleCase.read(ROOT.resolve(SERVED));
    Path standalone = prepare(c);
    var command = new ArrayList<>(List.of("--json", "solve", "--assembly", "bay", "span"));
    command.addAll(List.of("--component", "test.chain", "--solver", "lay"));
    command.addAll(stored(standalone));
    var run = CaseFiles.run(command, standalone);
    assertEquals("", run.err());
    JsonNode expected = events(run.out()).getLast().path("result");

    Path site = prepare(c);
    var actual = new ArrayList<String>();
    // The server removes its job directories when it ends, so the offer is taken while it runs.
    try (var session = serve(site)) {
      JsonNode result = session.request("ae/job/result", start(session, site));
      assertTrue(OfferEnvelope.Transport.SERVE.accepts(result), result::toString);
      StaleAcceptance.WorldReview.read(standalone, List.of(WorldSolverFixture.offer(expected)));
      StaleAcceptance.WorldReview.read(site, List.of(WorldSolverFixture.offer(result)));
      assertEquals(portable(standalone, expected), portable(site, result));

      var offer = new StaleAcceptance.Offer("span", result);
      invariants(c, site, offer);
      describe(site, offer, actual);
      assertTrue(accept(c, site, List.of(offer), actual), actual::toString);
      again(site);
      session.shutdown();
    }
    assertEquals(c.run(), actual);
  }

  /// A served job that cannot stage a file fails as a standalone one does, leaves nothing to take
  /// and leaves the server running, whether it staged one solved file or several. Unlike a
  /// standalone one it empties its directory, of what the solver put in the way too.
  @ParameterizedTest
  @CsvSource({"staging-failed, solution.formation", "staging-failed-alone, solution"})
  void aServedJobThatCannotStageAFileOffersNone(String name, String staged) throws Exception {
    var c = StaleCase.read(ROOT.resolve(name));
    Path site = prepare(c);
    try (var session = serve(site)) {
      JsonNode result = session.request("ae/job/result", start(session, site));
      assertEquals("failed", result.path("outcome").stringValue(), result::toString);
      assertEquals(
          "java.lang.IllegalArgumentException: cannot stage " + staged,
          result.path("report").path("summary").stringValue());
      assertTrue(result.path("edit").isNull(), result::toString);
      assertEquals(0, result.path("files").size(), result::toString);
      Path directory = site.resolve(".ae-world/jobs").resolve(result.path("job").stringValue());
      for (String line : Files.readAllLines(c.directory().resolve("block.txt"))) {
        String entry = line.substring(line.indexOf(' ') + 1);
        assertTrue(Files.notExists(directory.resolve(entry), LinkOption.NOFOLLOW_LINKS), line);
      }
      session.request("ae/job/list");
      session.shutdown();
    }
  }

  /// The job took back what it wrote and nothing else, so beside its log and result its directory
  /// holds what the solver put in its way.
  private static void tookBack(StaleCase c, Path site, List<JsonNode> events) throws IOException {
    String job = events.getLast().path("result").path("job").stringValue();
    Path directory = site.resolve(".ae-world/jobs").resolve(job);
    var left = new ArrayList<String>();
    try (var walk = Files.walk(directory)) {
      for (Path path : walk.filter(path -> !path.equals(directory)).sorted().toList()) {
        String name = relative(directory, path);
        if (name.equals("result.json") || name.equals("worker.log")) continue;
        left.add(Files.isDirectory(path) ? name + "/" : name);
      }
    }
    var taken =
        Files.readAllLines(c.directory().resolve("block.txt")).stream()
            .map(line -> line.substring(line.indexOf(' ') + 1))
            .toList();
    assertEquals(taken, left, c::name);
    for (String entry : taken) {
      if (!entry.endsWith("/")) {
        assertEquals("theirs", Files.readString(directory.resolve(entry)));
      }
    }
  }

  /// `ae/job/pending` names no solver for the element, and refuses a run as the command does.
  private void pending(StaleCase c) throws Exception {
    Path site = prepare(c);
    JsonNode result;
    try (var session = serve(site)) {
      result = session.request("ae/job/pending");
      session.shutdown();
    }
    var listed = new ArrayList<String>();
    for (JsonNode entry : result.path("pending")) {
      listed.add(
          String.join(
              " ",
              SolveStaleConformanceTest.local(entry.path("element").stringValue()),
              entry.path("kind").stringValue(),
              entry.has("component") ? entry.path("component").stringValue() : "-",
              entry.has("solver") ? entry.path("solver").stringValue() : "-",
              entry.path("finding").path("code").stringValue(),
              entry.path("finding").path("cause").stringValue()));
    }
    assertEquals(Files.readAllLines(c.directory().resolve(PENDING)), listed, result::toString);
    var refused = new ArrayList<String>();
    for (JsonNode finding : result.path("refused")) {
      refused.add(SolveStaleConformanceTest.written(finding));
    }
    assertEquals(c.findings(), refused, result::toString);
  }

  /// The case's saved site, with the accepted files and the control files of its solver.
  private Path prepare(StaleCase c) throws Exception {
    var accepted = c.accepted().isEmpty() ? Map.<String, byte[]>of() : bootstrap(c);
    Path site = Files.createTempDirectory(temp, "site").toRealPath();
    StaleCase.install(site, c.kinds(), c.design(), c.solvers(), true, List.of(), Map.of());
    for (String file : c.accepted()) {
      Path target = site.resolve("bay/data/solved").resolve(file);
      Files.createDirectories(target.getParent());
      Files.write(target, accepted.get(file));
      int dot = file.indexOf('.');
      WorldSolverFixture.bind(site, file.substring(0, dot), file.substring(dot + 1));
    }

    var pending = new ArrayList<>(c.plan());
    var found = SolveStaleConformanceTest.plan(site, StaleRun.inputs(site));
    pending.sort(null);
    found.sort(null);
    assertEquals(pending, found, "the compile's findings");

    c.state(site);
    for (String name : List.of("gives", "block", "edits")) {
      control(c.directory().resolve(name + ".txt"), site, name);
    }
    return site;
  }

  /// Writes a control file for each element that a file of the case names, its lines holding what
  /// follows the element's name.
  private static void control(Path file, Path site, String name) throws IOException {
    if (!Files.exists(file)) return;
    var elements = new LinkedHashMap<String, List<String>>();
    for (String line : Files.readAllLines(file)) {
      int space = line.indexOf(' ');
      elements
          .computeIfAbsent(line.substring(0, space), _ -> new ArrayList<>())
          .add(line.substring(space + 1));
    }
    for (var element : elements.entrySet()) {
      Path control = site.resolve(StaleCase.CONTROL).resolve(name + "." + element.getKey());
      Files.write(control, element.getValue());
    }
  }

  /// The solved files of the design before the case's edit, or of the design when there is none:
  /// those of a run on a site of its own, accepted whole, whose solver gives every member and does
  /// what `accepted-edits.txt` says.
  private Map<String, byte[]> bootstrap(StaleCase c) throws Exception {
    Path before = c.directory().resolve("before.ae");
    String design = Files.exists(before) ? Files.readString(before) : c.design();
    var kinds =
        c.kinds()
            .lines()
            .filter(line -> line.startsWith("kind "))
            .map(line -> line.substring("kind ".length()))
            .toList();
    Path site = Files.createTempDirectory(temp, "bootstrap").toRealPath();
    var solvers = Map.of("test.chain", List.of("solver lay " + String.join(" ", kinds)));
    StaleCase.install(site, c.kinds(), design, solvers, true, List.of(), Map.of());
    Files.createDirectories(site.resolve(StaleCase.CONTROL));
    control(c.directory().resolve("accepted-edits.txt"), site, "edits");

    var run = StaleRun.run(site, Rendering.JSON, StaleRun.Interruption.NONE);
    assertEquals(0, run.exit().status(), run.out());
    var set = offers(events(run.out()));
    var review = StaleAcceptance.WorldReview.read(site, set);
    assertTrue(review.check().isEmpty(), run.out());
    review.commit();
    return solvedFiles(site);
  }

  private static Map<String, byte[]> solvedFiles(Path site) throws IOException {
    var files = new TreeMap<String, byte[]>(CodePointOrder.INSTANCE);
    Path directory = site.resolve("bay/data/solved");
    if (!Files.isDirectory(directory)) return files;
    try (var listed = Files.list(directory)) {
      for (Path file : listed.sorted().toList()) {
        files.put(file.getFileName().toString(), Files.readAllBytes(file));
      }
    }
    return files;
  }

  private static List<JsonNode> events(String out) throws IOException {
    var schema = SolveConformanceTest.eventsSchema();
    var events = new ArrayList<JsonNode>();
    for (String line : out.lines().toList()) {
      assertEquals(List.of(), List.copyOf(schema.validate(JSON.readTree(line))), line);
      events.add(JSON.readTree(line));
    }
    return events;
  }

  private static List<StaleAcceptance.Offer> offers(List<JsonNode> events) {
    var elements = new TreeMap<String, String>();
    for (JsonNode event : events) {
      if (event.path("event").stringValue().equals("job")) {
        elements.put(
            event.path("job").stringValue(),
            SolveStaleConformanceTest.local(event.path("element").stringValue()));
      }
    }
    var offers = new ArrayList<StaleAcceptance.Offer>();
    for (JsonNode result : events.getLast().path("review")) {
      offers.add(new StaleAcceptance.Offer(elements.get(result.path("job").stringValue()), result));
    }
    return offers;
  }

  /// The jobs of a run, what each captured of the solved files of the elements it names, and how it
  /// ended.
  private static void jobs(Path site, List<JsonNode> events, List<String> actual)
      throws IOException {
    var proposed = new TreeMap<String, String>();
    for (JsonNode event : events) {
      if (!event.path("event").stringValue().equals("job")) continue;
      String element = SolveStaleConformanceTest.local(event.path("element").stringValue());
      actual.add(
          String.join(
              " ",
              "job",
              element,
              event.path("component").stringValue(),
              event.path("solver").stringValue()));
      Path peers = site.resolve(StaleCase.CONTROL).resolve("peers." + element);
      for (String line : Files.readAllLines(peers)) {
        String[] words = line.split(" ", -1);
        actual.add("capture " + words[0] + " " + classify(site, proposed, words));
      }

      JsonNode result = result(events, event.path("job").stringValue());
      String outcome = result.path("outcome").stringValue();
      if (!outcome.equals("done")) {
        String summary = result.path("report").path("summary").stringValue();
        actual.add("outcome " + element + " " + outcome + " " + summary);
        assertTrue(result.path("edit").isNull(), result::toString);
        continue;
      }
      actual.add("outcome " + element + " " + outcome);
      for (JsonNode change : result.path("edit").path("documentChanges")) {
        if (!change.path("kind").stringValue().equals("solvedFile")) continue;
        String file = fileName(change.path("newUri").stringValue());
        proposed.put(file, payload(path(change.path("oldUri").stringValue()), file));
      }
    }
  }

  private static JsonNode result(List<JsonNode> events, String job) {
    var last = events.getLast();
    for (JsonNode result : last.path("review")) {
      if (result.path("job").stringValue().equals(job)) return result;
    }
    assertEquals(job, last.path("result").path("job").stringValue(), last::toString);
    return last.path("result");
  }

  /// Whether a solved file a job captured is an earlier job's proposal, the accepted file or none.
  private static String classify(Path site, Map<String, String> proposed, String[] words)
      throws IOException {
    if (words[1].equals("absent")) return "absent";
    if (words[1].equals(proposed.get(words[0]))) return "proposal";
    Path accepted = site.resolve("bay/data/solved").resolve(words[0]);
    return words[1].equals(payload(accepted, words[0])) ? "accepted" : "unknown";
  }

  /// The payload of a solved file named by element and member, in hexadecimal.
  private static String payload(Path file, String name) throws IOException {
    var payload =
        Engine.solvedPayload(Files.readAllBytes(file), name.substring(name.lastIndexOf('.') + 1));
    byte[] bytes = new byte[payload.remaining()];
    payload.get(bytes);
    return HexFormat.of().formatHex(bytes);
  }

  private static List<JsonNode> entries(JsonNode result, String kind) {
    var entries = new ArrayList<JsonNode>();
    for (JsonNode change : result.path("edit").path("documentChanges")) {
      if (change.path("kind").stringValue().equals(kind)) entries.add(change);
    }
    return entries;
  }

  /// The entries of the solved files share the guard on the design text and differ in their files.
  /// Each file is among the job's, and records for its member the reads that the others record.
  private static void invariants(StaleCase c, Path site, StaleAcceptance.Offer offer)
      throws IOException {
    var solved = entries(offer.result(), "solvedFile");
    var first = solved.getFirst();
    var files = new ArrayList<String>();
    offer.result().path("files").forEach(file -> files.add(file.stringValue()));
    var distinct = new HashSet<String>();
    var contexts = new HashSet<JsonNode>();
    for (JsonNode entry : solved) {
      for (String guard : List.of("designUri", "version", "designFingerprint")) {
        assertEquals(first.path(guard), entry.path(guard), guard);
      }
      for (String own : List.of("oldUri", "newUri", "solutionFingerprint")) {
        assertTrue(distinct.add(own + entry.path(own)), () -> own + " is in two entries");
      }
      Path staged = path(entry.path("oldUri").stringValue());
      assertTrue(files.contains(relative(site, staged)), files::toString);
      byte[] bytes = Files.readAllBytes(staged);
      assertEquals(entry.path("solutionFingerprint").stringValue(), fingerprint(bytes));

      Path destination = path(entry.path("newUri").stringValue());
      JsonNode previous = entry.path("previousFingerprint");
      assertEquals(
          Files.exists(destination) ? fingerprint(Files.readAllBytes(destination)) : null,
          previous.isNull() ? null : previous.stringValue(),
          destination::toString);

      var context = context(bytes);
      String name = fileName(entry.path("newUri").stringValue());
      assertEquals(
          name.substring(name.lastIndexOf('.') + 1), context.remove("member").stringValue());
      contexts.add(context);
    }
    assertEquals(1, contexts.size(), "the files of one solve record the same reads");
    Path edits = c.directory().resolve("edits.txt");
    if (Files.exists(edits) && Files.readString(edits).contains(" areas")) {
      assertTrue(contexts.iterator().next().has("areas"), contexts::toString);
    }

    for (JsonNode store : entries(offer.result(), "solverStore")) {
      for (String guard : List.of("designFingerprint", "solutionFingerprint")) {
        assertEquals(first.path(guard), store.path(guard), guard);
      }
    }
  }

  private static ObjectNode context(byte[] file) throws IOException {
    int length = ((file[9] & 255) << 24) | ((file[10] & 255) << 16);
    length |= ((file[11] & 255) << 8) | (file[12] & 255);
    return (ObjectNode) JSON.readTree(Arrays.copyOfRange(file, CONTEXT, CONTEXT + length));
  }

  private static String fingerprint(byte[] bytes) {
    return Fingerprint.of(bytes).text();
  }

  /// One line for each entry of an offer, in the offer's order.
  private static void describe(Path site, StaleAcceptance.Offer offer, List<String> actual) {
    for (JsonNode change : offer.result().path("edit").path("documentChanges")) {
      String kind = change.path("kind").stringValue();
      if (kind.equals("solutionBindings") || kind.equals("solveGuard")) continue;
      String what =
          switch (kind) {
            case "solvedFile" ->
                relative(site.resolve("bay"), path(change.path("newUri").stringValue()))
                    + " from "
                    + fileName(change.path("oldUri").stringValue());
            case "solverStore" -> change.path("directory").stringValue().substring("bay/".length());
            default -> relative(site.resolve("bay"), path(change.path("uri").stringValue()));
          };
      actual.add(String.join(" ", "change", offer.element(), kind, what));
    }
  }

  /// Accepts the set whole, or finds it refused and unwritten.
  private static boolean accept(
      StaleCase c, Path site, List<StaleAcceptance.Offer> offers, List<String> actual)
      throws Exception {
    var review = StaleAcceptance.WorldReview.read(site, offers);
    if (c.modified().isPresent()) {
      Path file = site.resolve("bay/data/solved").resolve(c.modified().orElseThrow());
      Files.write(file, new byte[] {'x'}, StandardOpenOption.APPEND);
    }
    var before = SolveStaleConformanceTest.entries(site);
    var held = solvedFiles(site);
    var refusal = review.check();
    if (refusal.isPresent()) {
      var refused = refusal.orElseThrow();
      actual.add("accept refused " + refused.reason() + " " + refused.element());
      assertEquals(before, SolveStaleConformanceTest.entries(site));
      return false;
    }

    review.commit();
    var names = offers.stream().map(StaleAcceptance.Offer::element).toList();
    actual.add("accept " + String.join(" ", names));
    assertEquals(Files.readAllLines(c.directory().resolve("after.txt")), after(site, offers, held));
    return true;
  }

  /// Each file under `data/solved` with the element whose job proposed it, or `accepted` for one
  /// that stands as it did.
  private static List<String> after(
      Path site, List<StaleAcceptance.Offer> offers, Map<String, byte[]> held) throws IOException {
    var sources = new TreeMap<String, String>(CodePointOrder.INSTANCE);
    for (var offer : offers) {
      for (JsonNode entry : entries(offer.result(), "solvedFile")) {
        sources.put(fileName(entry.path("newUri").stringValue()), offer.element());
      }
    }
    var lines = new ArrayList<String>();
    for (var file : solvedFiles(site).entrySet()) {
      String source = sources.getOrDefault(file.getKey(), "accepted");
      if (source.equals("accepted")) {
        assertEquals(
            fingerprint(held.get(file.getKey())), fingerprint(file.getValue()), file.getKey());
      }
      lines.add(file.getKey() + " " + source);
    }
    return lines;
  }

  private static void again(Path site) throws Exception {
    var before = SolveStaleConformanceTest.entries(site);
    var run = StaleRun.run(site, Rendering.JSON, StaleRun.Interruption.NONE);
    assertEquals("", run.err());
    assertEquals(
        """
        {"command":"solve","event":"started","stale":true}
        {"event":"finished","review":[]}
        """,
        run.out());
    assertEquals(0, run.exit().status());
    assertEquals(before, SolveStaleConformanceTest.entries(site));
  }

  /// The run of a case's site, whose offers a test then changes.
  private Solved solve(String name) throws Exception {
    Path site = prepare(StaleCase.read(ROOT.resolve(name)));
    var run = StaleRun.run(site, Rendering.JSON, StaleRun.Interruption.NONE);
    var offers = offers(events(run.out()));
    var review = StaleAcceptance.WorldReview.read(site, offers);
    assertTrue(review.check().isEmpty(), run.out());
    return new Solved(site, review.edits(), review.offers().getFirst().result());
  }

  private static StaleAcceptance.Offer reordered(Solved solved, int[] order) {
    var offer = solved.offers().getFirst();
    var result = (ObjectNode) offer.result().deepCopy();
    var changes = (ArrayNode) result.at("/edit/documentChanges");
    var given = new ArrayList<JsonNode>();
    changes.forEach(given::add);
    assertEquals(order.length, given.size());
    changes.removeAll();
    for (int index : order) changes.add(given.get(index));
    // The old reader checks the ordinary edits. Only the complete world result is a wire offer.
    var wire = solved.worldResult().deepCopy();
    var operations = (ArrayNode) wire.at("/edit/documentChanges");
    assertEquals(order.length + 2, operations.size());
    for (int index = 0; index < order.length; index++) operations.set(index, changes.get(index));
    assertTrue(OfferEnvelope.Transport.STANDALONE.accepts(wire), wire::toString);
    assertFalse(OfferEnvelope.Transport.STANDALONE.accepts(result), result::toString);
    return new StaleAcceptance.Offer(offer.element(), result);
  }

  private static void assertRefused(String reason, Solved solved, StaleAcceptance.Offer offer)
      throws IOException {
    var refusal = StaleAcceptance.refusal(solved.site(), List.of(offer));
    assertEquals(reason, refusal.orElseThrow().reason());
  }

  private List<String> stored(Path site) throws IOException {
    var inputs = StaleRun.inputs(site);
    return List.of(
        "--snapshot",
        inputs.snapshot().orElseThrow().digits(),
        "--registry",
        inputs.registry().orElseThrow().digits());
  }

  private PendingSolveSession serve(Path site) throws Exception {
    var error = Files.createTempFile(temp, "served", ".stderr");
    var session = PendingSolveSession.start(site, stored(site), error);
    session.status();
    return session;
  }

  /// Starts the job that solves the bridge and gives the parameters that name it.
  private static ObjectNode start(PendingSolveSession session, Path site) throws Exception {
    var start = JSON.createObjectNode().put("component", "test.chain").put("solver", "lay");
    var design = Files.readAllLines(site.resolve("bay/design.ae"), StandardCharsets.UTF_8);
    int line = 0;
    while (!design.get(line).endsWith(" span {")) line++;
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

  /// A result's changes with the site's root and the job's id left out, which two solves of one
  /// case differ in. The server names its site as the directory it runs in, so its URIs hold a `.`
  /// part.
  private static List<String> portable(Path site, JsonNode result) {
    String root = WorkerResult.fileUri(site).value();
    var changes = new ArrayList<String>();
    for (JsonNode change : result.path("edit").path("documentChanges")) {
      String text = change.toString().replace("/./", "/").replace(root, "file:///site");
      // The guard covers the original job identifier and is independently verified above.
      if (change.path("kind").asString().equals("solveGuard")) {
        text = text.replace(change.path("fingerprint").asString(), "GUARD");
      }
      changes.add(
          text.replaceAll("jobs/[0-9a-f]{64}", "jobs/J")
              .replaceAll("\"job\":\"[0-9a-f]{64}\"", "\"job\":\"J\""));
    }
    return changes;
  }

  private static String relative(Path site, Path file) {
    return site.relativize(file).toString().replace('\\', '/');
  }

  private static Path path(String uri) {
    return Path.of(URI.create(uri)).normalize();
  }

  private static String fileName(String uri) {
    return uri.substring(uri.lastIndexOf('/') + 1);
  }
}
