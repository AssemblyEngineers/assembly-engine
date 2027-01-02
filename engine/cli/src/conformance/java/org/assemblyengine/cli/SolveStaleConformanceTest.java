package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorInputs;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// Runs each case of the stale solve fixtures against the command: the order of the jobs, what each
/// captured, the outcomes, the files saved and removed, the review set accepted whole by a
/// reference client, the findings, the events and the text, and a second run that changes no file.
class SolveStaleConformanceTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static byte[] donor;
  @TempDir Path temp;

  @TestFactory
  Stream<DynamicTest> cases() throws IOException {
    try (var listed = Files.list(StaleCase.ROOT)) {
      return listed
          .filter(Files::isDirectory)
          .filter(directory -> !directory.getFileName().toString().equals("command-line"))
          .sorted()
          .toList()
          .stream()
          .map(directory ->
              dynamicTest(
                  directory.getFileName().toString(), () -> check(StaleCase.read(directory))));
    }
  }

  /// Without the stored files nothing is lowered, so an empty review set says nothing about what
  /// waits, and a person must not read it as a site with nothing to solve.
  @Test
  void saysItCannotTellWhatWaitsWithoutTheStoredFiles() throws IOException {
    Path site = temp.resolve("unstored");
    LinkSite.layWorld(site, "line beta {}\nline alpha {}\n", "");

    var run = CaseFiles.run(List.of("solve", "--assembly", "bay", "--stale"), site);

    assertEquals(0, run.status(), run.printed());
    assertEquals(
        """
        cannot tell what waits for a solve without --snapshot <digest> and --registry <digest>
        not checked: bay.alpha, bay.beta
        """,
        run.out());
  }

  @TestFactory
  Stream<DynamicTest> usage() throws IOException {
    Path file = StaleCase.ROOT.resolve("command-line/usage.txt");
    return Files.readAllLines(file).stream()
        .map(line -> line.split("\\|", -1))
        .map(fields -> dynamicTest(fields[0], () -> usage(fields)));
  }

  private void usage(String[] fields) throws IOException {
    var arguments = new ArrayList<>(List.of("solve"));
    arguments.addAll(List.of("--assembly", "bay"));
    arguments.addAll(List.of(fields[0].split(",", -1)));
    if (fields[1].equals("accepted")) {
      var run = assertInstanceOf(Invocation.Run.class, Invocation.parse(arguments));
      assertTrue(((SolveCommand) run.command()).stale);
      return;
    }
    Path site = Files.createDirectories(temp.resolve("usage"));
    var run = CaseFiles.run(arguments, site);
    arguments.addFirst("--json");
    var canonical = CaseFiles.run(arguments, site);
    assertEquals(2, run.status());
    assertEquals("", run.out());
    assertTrue(run.err().startsWith("error[AE1003]: "), run.err());
    assertTrue(canonical.err().contains("AE1003 " + fields[1] + ":"), canonical.err());
    try (var entries = Files.list(site)) {
      assertEquals(0, entries.count());
    }
  }

  @Test
  void helpIsTheContractsText() throws IOException {
    var run = CaseFiles.run(List.of("solve", "--help"), Files.createDirectories(temp.resolve("h")));
    assertEquals(0, run.status());
    String expected =
        Files.readString(StaleCase.ROOT.resolve("command-line/help.txt"))
            .replace("(<element>", "([--assembly <name>] <element>")
            .replace("| --stale)", "| --assembly <name> --stale)")
            .replace(
                "      --component",
                "      --assembly <name>  Required for a local element name or --stale.\n      --component");
    assertEquals(expected, run.out());
  }

  /// A misspelled store directory that appears once the compile has bound the site reaches the
  /// store admission of the first element's solver, which refuses it before any job, placed at the
  /// whole site file as a single solve's admission places it.
  @Test
  void refusesAMisspelledStoreAddedAfterBinding() throws Exception {
    var c = StaleCase.read(StaleCase.ROOT.resolve("chain"));
    StaleRun.Change misspell = root -> Files.createDirectories(root.resolve("bay/data/Stores"));
    Path site = prepare(c, temp.resolve("after-binding"));
    var before = tree(site);

    var run = StaleRun.run(site, Rendering.JSON, StaleRun.Interruption.NONE, misspell);
    var text =
        StaleRun.run(
            prepare(c, temp.resolve("after-binding-text")),
            Rendering.TEXT,
            StaleRun.Interruption.NONE,
            misspell);

    assertEquals(1, run.exit().status());
    assertEquals("", run.err() + text.err());
    assertEquals(
        """
        {"command":"solve","event":"started","stale":true}
        {"event":"refused","findings":[{"cause":"not_accepted","code":"AE2343","message":"Reserved path spelling is invalid: data/Stores must be spelled data/stores.","name":"data/Stores must be spelled data/stores","path":"site.ae"}],"result":null}
        """,
        TerminalAssertions.legacy(run.out()));
    assertEquals(
        TerminalAssertions.expanded(
            "AE2343 not_accepted at site.ae: Reserved path spelling is invalid: data/Stores must be"
                + " spelled data/stores.\n",
            run.out()),
        text.out());
    assertEquals(before, tree(site));
    assertTrue(Files.notExists(site.resolve(".ae-world/jobs/serve-1")));
  }

  /// The solvers end well, and what they solved no longer fits the world that was edited meanwhile.
  /// The log file names the fault and where it was found, and nothing that the design says.
  @Test
  void logsWhyTheSolvedResultsCannotBeOffered() throws Exception {
    Path site = temp.resolve("edited");
    LinkSite.layWorld(site, "line beta {}\nline alpha {}\n", "");
    Files.writeString(site.resolve(LoggedRun.HELD), "box privateword {\n  privateword\n");
    Path logs = temp.resolve("logs");
    Path printed = temp.resolve("printed");
    var command = LoggedRun.command();
    command.addAll(List.of(logs.toString(), "2027-01-31T10:00:00Z"));
    command.addAll(List.of("--json", "solve", "--assembly", "bay", "--stale"));
    command.addAll(SolveGuardConformanceTest.selectors(site));
    Process process =
        new ProcessBuilder(command)
            .directory(site.toFile())
            .redirectErrorStream(true)
            .redirectOutput(printed.toFile())
            .start();
    try {
      process.getOutputStream().close();
      assertTrue(process.waitFor(2, TimeUnit.MINUTES), "the command did not end");
    } finally {
      process.destroyForcibly();
    }

    assertEquals(1, process.exitValue(), Files.readString(printed));
    var log = new StringBuilder();
    try (var files = Files.list(logs)) {
      for (Path file : files.sorted().toList()) log.append(Files.readString(file));
    }
    String reason =
        "refused: the solved results cannot be offered for review:"
            + " java.lang.IllegalArgumentException\n    at ";
    assertTrue(log.indexOf(reason) >= 0, log + Files.readString(printed));
    assertTrue(log.indexOf("SolveAcceptance.") >= 0, log::toString);
    assertEquals(-1, log.indexOf("privateword"), log::toString);
  }

  /// The steps of an ambiguous refusal are followed as written, each running one solver on the
  /// element while it is stale. `ServePendingConformanceTest` holds the steps of `ae/job/pending`
  /// to those of the run.
  @Test
  void runsTheCommandOfEachStepOfAnAmbiguousRefusal() throws Exception {
    var c = StaleCase.read(StaleCase.ROOT.resolve("ambiguous"));
    Path site = prepare(c, temp.resolve("steps"));
    var run = StaleRun.run(site, Rendering.JSON, StaleRun.Interruption.NONE);
    JsonNode terminal = JSON.readTree(run.out().lines().toList().getLast());
    JsonNode steps = terminal.path("findings").path(0).path("steps");
    assertEquals(2, steps.size(), run.out());

    for (JsonNode step : steps) {
      var words = new ArrayList<>(List.of(step.path("example").stringValue().split(" ", -1)));
      assertEquals("ae", words.removeFirst());
      // A command that selects no stored file can solve here too, so the run does not show this.
      assertTrue(words.containsAll(List.of("--snapshot", "--registry")), words::toString);
      var solved = CaseFiles.run(words, site);
      assertEquals(ExitCode.FINISHED.status(), solved.status(), solved.printed());
      assertTrue(solved.out().contains("\"outcome\":\"done\""), solved.printed());
    }
  }

  /// The step for the element before the ambiguous one is run and accepted, and then either step of
  /// the ambiguous element, which leaves nothing to solve.
  @Test
  void followingTheStepsAfterAnEarlierElementSettlesTheSite() throws Exception {
    var c = StaleCase.read(StaleCase.ROOT.resolve("ambiguous-after-pending"));
    for (int choice = 1; choice <= 2; choice++) {
      Path site = prepare(c, temp.resolve("after-pending-" + choice));
      var run = StaleRun.run(site, Rendering.JSON, StaleRun.Interruption.NONE);
      JsonNode terminal = JSON.readTree(run.out().lines().toList().getLast());
      JsonNode steps = terminal.path("findings").path(0).path("steps");
      assertEquals(3, steps.size(), run.out());

      follow(site, "trunk", steps.get(0));
      follow(
          site,
          local(steps.get(choice).path("example").asString().split(" ", -1)[2]),
          steps.get(choice));

      // The fixture kinds set no cells, which each element gets a warning for.
      var compiled = StaleRun.compile(site, StaleRun.inputs(site));
      var left =
          compiled.result().findings().stream()
              .filter(found -> found.standing() != Finding.Standing.WARNING);
      assertEquals(List.of(), left.toList());
    }
  }

  /// Runs the command of a step and accepts what it offers.
  private static void follow(Path site, String element, JsonNode step) throws Exception {
    var words = new ArrayList<>(List.of(step.path("example").stringValue().split(" ", -1)));
    assertEquals("ae", words.removeFirst());
    // The command as written prints for a person, and the offer is read from the events.
    words.addFirst("--json");
    var solved = CaseFiles.run(words, site);
    JsonNode result = JSON.readTree(solved.out().lines().toList().getLast()).path("result");
    var offers = List.of(new StaleAcceptance.Offer(element, result));
    StaleAcceptance.WorldReview.read(site, offers).commit();
  }

  /// A lowerer's reason can hold half of a surrogate pair, which the checkpoint of a compile cannot
  /// hold. The text of either command still refuses with the finding, the half replaced.
  @Test
  void refusesWithAFindingWhoseReasonHoldsAnUnpairedSurrogate() throws Exception {
    Path root = temp.resolve("unpaired");
    StaleCase.install(
        root,
        "kind panel\nmember width INTEGER required\nsolved solved\n"
            + StaleComponents.UNPAIRED
            + "\n",
        "panel x {\n  width = -1\n}\n",
        Map.of("test.chain", List.of("solver lay panel")),
        true,
        List.of(),
        Map.of());
    Path site = root.toRealPath();
    var inputs = StaleRun.inputs(site);
    var stored =
        List.of(
            "--snapshot",
            inputs.snapshot().orElseThrow().digits(),
            "--registry",
            inputs.registry().orElseThrow().digits());

    for (List<String> line :
        List.of(
            List.of("solve", "x", "--component", "test.chain", "--solver", "lay"),
            List.of("solve", "--stale"))) {
      var arguments = new ArrayList<>(line);
      arguments.addAll(1, List.of("--assembly", "bay"));
      arguments.addAll(stored);
      var run = CaseFiles.run(arguments, site);
      assertEquals(1, run.status(), run.printed());
      assertTrue(run.out().contains("error[AE3003]"), run.printed());
      assertTrue(run.out().contains(" --> bay/design.ae:"), run.printed());
      assertTrue(run.out().contains("too narrow for \uFFFD"), run.printed());
    }
  }

  private void check(StaleCase c) throws Exception {
    Path site = prepare(c, temp.resolve(c.name()));
    var before = entries(site);
    String snapshot =
        StaleRun.compile(site, StaleRun.inputs(site))
            .checkpoint()
            .map(org.assemblyengine.serve.ToolBinding::read)
            .map(org.assemblyengine.serve.ToolBinding::id)
            .orElse("");
    var run = StaleRun.run(site, Rendering.JSON, interruptionOf(c));
    assertEquals("", run.err());

    var events = new ArrayList<JsonNode>();
    var schema = SolveConformanceTest.eventsSchema();
    for (String line : run.out().lines().toList()) {
      assertTrue(schema.validate(JSON.readTree(line)).isEmpty(), line);
      events.add(JSON.readTree(line));
    }
    assertEquals("started", events.getFirst().path("event").stringValue());
    var terminal = events.getLast();

    var findings = new ArrayList<String>();
    for (JsonNode finding : terminal.path("findings")) findings.add(written(finding));
    assertEquals(c.findings(), findings);

    if (events.stream().noneMatch(event -> event.path("event").stringValue().equals("job"))) {
      assertEquals(before, entries(site), "a run that starts no job writes nothing");
    }

    var actual = new ArrayList<String>();
    var set = observe(c, site, events, actual);
    if (!set.isEmpty()) accept(c, site, set, actual);
    actual.add("exit " + run.exit().status());
    assertEquals(c.run(), actual);

    if (!c.again().isEmpty()) again(c, site);
    if (!c.planned().isEmpty()) assertEquals(c.planned(), planned(site));
    compare(c, site, run.out(), snapshot);
  }

  /// The plan `ae plan` writes of the site as `planned.txt` writes it.
  static List<String> planned(Path site) throws Exception {
    var inputs = StaleRun.inputs(site);
    var run =
        CaseFiles.run(
            List.of(
                "--json",
                "plan",
                "--assembly",
                "bay",
                "--snapshot",
                inputs.snapshot().orElseThrow().digits(),
                "--registry",
                inputs.registry().orElseThrow().digits()),
            site);
    JsonNode terminal = JSON.readTree(run.out().lines().toList().getLast());
    assertEquals("finished", terminal.path("event").stringValue(), run.printed());
    Path manifest = site.resolve(terminal.path("path").stringValue()).resolve("manifest.json");

    var lines = new ArrayList<String>();
    boolean blocking = JSON.readTree(Files.readString(manifest)).path("blocking").booleanValue();
    lines.add(blocking ? "blocked" : "clear");
    for (JsonNode finding : terminal.path("findings")) lines.add(written(finding));
    return lines;
  }

  /// A finding of an event as `findings.txt` writes it.
  static String written(JsonNode finding) {
    String name = finding.has("name") ? finding.path("name").stringValue() : "-";
    return finding.path("code").stringValue()
        + " "
        + finding.path("cause").stringValue()
        + " "
        + localNames(name);
  }

  private static String localNames(String name) {
    return String.join(
        ", ",
        java.util.Arrays.stream(name.split(", ", -1))
            .map(part -> part.startsWith("bay.") ? local(part) : part)
            .toList());
  }

  /// The events and the text the case holds, with the site's root as the contract spells it.
  private void compare(StaleCase c, Path site, String json, String snapshot) throws Exception {
    Path events = c.directory().resolve("events.jsonl");
    if (Files.exists(events)) {
      String expected = Files.readString(events);
      assertEquals(
          StaleGolden.world(c, expected, snapshot),
          StaleGolden.project(site, root(site, TerminalAssertions.legacy(json))));
    }
    Path stdout = c.directory().resolve("stdout.txt");
    if (Files.exists(stdout)) {
      Path again = prepare(c, temp.resolve(c.name() + "-text"));
      var text = StaleRun.run(again, Rendering.TEXT, interruptionOf(c));
      assertEquals("", text.err());
      assertEquals(
          TerminalAssertions.expanded(
              StaleGolden.world(c, Files.readString(stdout), snapshot),
              json,
              CaseFiles.read(again)),
          text.out());
    }
  }

  private static StaleRun.Interruption interruptionOf(StaleCase c) {
    int jobs = (int) c.run().stream().filter(line -> line.startsWith("job ")).count();
    if (!c.interrupts().isEmpty()) {
      return jobs == 0
          ? new StaleRun.Interruption(true, 0, false)
          : new StaleRun.Interruption(false, jobs, false);
    }
    return c.outcomes().containsValue("cancelled")
        ? new StaleRun.Interruption(false, 0, true)
        : StaleRun.Interruption.NONE;
  }

  private static String root(Path site, String text) {
    String prefix = site.toUri().toString();
    return text.replace(prefix.endsWith("/") ? prefix : prefix + "/", "file:///site/");
  }

  /// One job's position in the event stream binds its captured inputs, artifacts and review.
  private record ObservedJob(
      String element, String id, String component, String solver, List<String> capture) {
    static ObservedJob read(Path site, JsonNode event) throws IOException {
      String element = local(event.path("element").stringValue());
      return new ObservedJob(
          element,
          event.path("job").stringValue(),
          event.path("component").stringValue(),
          event.path("solver").stringValue(),
          captured(site, element));
    }

    String payload() {
      return capture.stream()
          .filter(line -> line.startsWith("payload "))
          .findFirst()
          .orElseThrow(() -> new AssertionError("missing captured payload for " + element))
          .substring("payload ".length());
    }

    Path directory(Path site) {
      return site.resolve(".ae-world/jobs").resolve(id);
    }
  }

  /// Projects the command's observations to run.txt, preserving the order of job events.
  private List<StaleAcceptance.Offer> observe(
      StaleCase c, Path site, List<JsonNode> events, List<String> actual) throws IOException {
    var jobs = new ArrayList<ObservedJob>();
    for (JsonNode event : events) {
      if (event.path("event").stringValue().equals("job")) jobs.add(ObservedJob.read(site, event));
    }
    if (jobs.isEmpty()) return List.of();

    boolean owned = jobs.stream().allMatch(job -> job.capture().contains("owner true"));
    actual.add(owned ? "writes .ae/jobs/serve-1" : "no ownership file");

    var proposals = new TreeMap<String, String>(CodePointOrder.INSTANCE);
    for (ObservedJob job : jobs) {
      actual.add("job " + job.element() + " " + job.component() + " " + job.solver());
      appendCapture(site, job, proposals, actual);
      actual.add(
          "outcome " + job.element() + " " + c.outcomes().getOrDefault(job.element(), "done"));
      proposals.put(job.element(), job.payload());
    }

    var terminal = events.getLast();
    boolean finished = terminal.path("event").stringValue().equals("finished");
    appendArtifacts(site, jobs, finished, actual);
    return finished ? review(jobs, terminal.path("review"), actual) : List.of();
  }

  private static void appendCapture(
      Path site, ObservedJob job, Map<String, String> proposals, List<String> actual)
      throws IOException {
    // Only earlier jobs can supply proposals. The fixture lists stores after solved inputs.
    var stores = new ArrayList<String>();
    for (String line : job.capture()) {
      String[] words = line.split(" ", -1);
      if (words[0].equals("store")) {
        stores.add(
            "capture data/stores/" + job.component() + "/" + words[1] + " proposal " + words[2]);
      } else if (words[0].contains(".")) {
        String other = words[0].substring(0, words[0].indexOf('.'));
        actual.add("capture " + words[0] + " " + classify(site, proposals, other, words));
      }
    }
    actual.addAll(stores);
  }

  private static void appendArtifacts(
      Path site, List<ObservedJob> jobs, boolean finished, List<String> actual) {
    for (ObservedJob job : jobs) {
      Path directory = job.directory(site);
      if (Files.exists(directory.resolve("result.json"))) actual.add("saves " + job.element());
      assertEquals(finished, Files.exists(directory.resolve("review.json")), directory::toString);
    }
    for (ObservedJob job : jobs) {
      if (Files.notExists(job.directory(site))) actual.add("removes " + job.element());
    }
  }

  private static List<StaleAcceptance.Offer> review(
      List<ObservedJob> jobs, JsonNode review, List<String> actual) {
    var ids = new ArrayList<String>();
    for (JsonNode result : review) {
      ids.add(result.path("job").stringValue());
      assertTrue(result.path("files").toString().indexOf("review.json") < 0, result::toString);
    }
    assertEquals(jobs.stream().map(ObservedJob::id).toList(), ids, "review job order");

    var offers = new ArrayList<StaleAcceptance.Offer>();
    for (int index = 0; index < jobs.size(); index++) {
      offers.add(new StaleAcceptance.Offer(jobs.get(index).element(), review.get(index)));
    }
    actual.add("review " + String.join(" ", jobs.stream().map(ObservedJob::element).toList()));
    return offers;
  }

  /// Whether a solved file a job captured is an earlier job's proposal, the accepted file or none.
  private static String classify(
      Path site, Map<String, String> proposals, String element, String[] words) throws IOException {
    if (words[1].equals("absent")) return "absent";
    if (words[1].equals(proposals.get(element))) return "proposal";
    var payload =
        Engine.solvedPayload(
            Files.readAllBytes(site.resolve("bay/data/solved").resolve(words[0])),
            words[0].substring(element.length() + 1));
    byte[] bytes = new byte[payload.remaining()];
    payload.get(bytes);
    return words[1].equals(HexFormat.of().formatHex(bytes)) ? "accepted" : "unknown";
  }

  private static List<String> captured(Path site, String element) throws IOException {
    return Files.readAllLines(site.resolve(StaleCase.CONTROL).resolve("captured." + element));
  }

  /// Accepts the set whole, or finds it refused, and then undoes the acceptance and accepts again.
  private void accept(StaleCase c, Path site, List<StaleAcceptance.Offer> set, List<String> actual)
      throws IOException {
    if (c.modified().isPresent()) {
      Path solved = site.resolve("bay/data/solved").resolve(c.modified().orElseThrow() + ".solved");
      Files.write(solved, new byte[] {'x'}, StandardOpenOption.APPEND);
    }
    var names = set.stream().map(StaleAcceptance.Offer::element).toList();
    var before = tree(site);
    var original = entries(site);
    var review = StaleAcceptance.WorldReview.read(site, set);
    var refusal = review.check();
    if (refusal.isPresent()) {
      actual.add(
          "accept refused "
              + refusal.orElseThrow().reason()
              + " "
              + refusal.orElseThrow().element());
      assertEquals(before, tree(site));
      return;
    }

    var undo = review.commit();
    actual.add("accept " + String.join(" ", names));
    var stores = new TreeSet<String>(CodePointOrder.INSTANCE);
    for (String path : tree(site).keySet()) {
      if (path.startsWith("bay/data/stores/") && !before.containsKey(path)) stores.add(path);
    }
    for (String path : stores) {
      actual.add(
          "commits "
              + path.substring("bay/".length())
              + " "
              + Files.readString(site.resolve(path)));
    }

    var accepted = tree(site);
    undo.run();
    assertEquals(before, tree(site), "one undo restores every destination");
    assertEquals(original, entries(site), "one undo restores the store and binding directories");
    review.commit();
    assertEquals(accepted, tree(site));
  }

  /// A second run once the review set is accepted: nothing to solve, and no file changed.
  private void again(StaleCase c, Path site) throws Exception {
    var before = tree(site);
    var run = StaleRun.run(site, Rendering.JSON, StaleRun.Interruption.NONE);
    assertEquals("", run.err());
    assertEquals(
        """
        {"command":"solve","event":"started","stale":true}
        {"event":"finished","review":[]}
        """,
        run.out());
    assertEquals(c.again(), List.of("exit " + run.exit().status()));
    assertEquals(before, tree(site));
  }

  /// The compile's pending and error findings of lowering, as `plan.txt` writes them. A finding of
  /// binding is placed at the whole site file and one of a box's form names nothing, and the run's
  /// own findings check both.
  static List<String> plan(Path site, EditorInputs inputs) throws Exception {
    var lines = new ArrayList<String>();
    for (var diagnostic : StaleRun.compile(site, inputs).result().findings()) {
      if (diagnostic.standing() == Finding.Standing.WARNING) continue;
      if (!(diagnostic.finding() instanceof Finding.Named named)
          || named.place() instanceof Place.WholeFile) continue;
      lines.add(
          named.code().text()
              + " "
              + named.cause().text()
              + " "
              + (named.code() == Code.MEMBER ? named.name() : local(named.name()))
              + " "
              + diagnostic.standing().name().toLowerCase(Locale.ROOT));
    }
    return lines;
  }

  private Path prepare(StaleCase c, Path site) throws Exception {
    return prepare(temp, c, site);
  }

  /// The case's site with the solved files its `site.txt` lists: the ones the design has current
  /// are the files the command itself proposed and the client accepted, and every other one is a
  /// file proposed for a different design. The sites that propose them are made under `temporary`.
  static Path prepare(Path temporary, StaleCase c, Path site) throws Exception {
    var pending = new TreeSet<String>();
    // A finding of the planned world (AE4xxx or AE5xxx) says nothing against its element's solved
    // file.
    for (String line : c.plan()) {
      if (!line.startsWith("AE4") && !line.startsWith("AE5")) {
        pending.add(line.split(" ", -1)[2]);
      }
    }
    var current = c.accepted().stream().filter(element -> !pending.contains(element)).toList();
    var genuine =
        current.isEmpty() ? Map.<String, byte[]>of() : bootstrap(temporary, c, c.design());

    var files = new TreeMap<String, byte[]>();
    for (String element : c.accepted()) {
      files.put(element, current.contains(element) ? genuine.get(element) : donor(temporary));
    }
    c.install(site, files);
    site = site.toRealPath();

    var expected = new ArrayList<>(c.plan());
    var found = plan(site, StaleRun.inputs(site));
    expected.sort(null);
    found.sort(null);
    assertEquals(expected, found, "the compile's findings");
    c.state(site);
    return site;
  }

  /// The stale envelope comes from the same design and component regardless of case order.
  private static synchronized byte[] donor(Path temporary) throws Exception {
    if (donor == null) {
      var chain = StaleCase.read(StaleCase.ROOT.resolve("chain"));
      String kind =
          chain
              .design()
              .lines()
              .filter(line -> line.endsWith(" trunk {"))
              .findFirst()
              .orElseThrow()
              .split(" ", -1)[0];
      donor = bootstrap(temporary, chain, kind + " donor {\n  width = 1\n}\n").get("donor");
    }
    return donor;
  }

  /// Solves the design with the command on a site of its own, accepts the review set, and gives the
  /// solved file of each element.
  private static Map<String, byte[]> bootstrap(Path temporary, StaleCase c, String design)
      throws Exception {
    Path site = Files.createTempDirectory(temporary, "bootstrap").toRealPath();
    var kinds = new ArrayList<String>();
    c.kinds().lines().filter(l -> l.startsWith("kind ")).forEach(l -> kinds.add(l.substring(5)));
    StaleCase.install(
        site,
        c.kinds(),
        design,
        Map.of("test.chain", List.of("solver lay " + String.join(" ", kinds))),
        true,
        List.of(),
        Map.of());
    if (c.registry().isPresent()) {
      StaleCase.replaceDump(site, StaleCase.ROOT.resolveSibling(c.registry().orElseThrow()));
    }
    if (c.vanilla()) StaleCase.lockVanilla(site);
    if (c.world().isPresent()) StaleCase.replaceStored(site, c.world().orElseThrow());
    Files.createDirectories(site.resolve(StaleCase.CONTROL));

    var run = StaleRun.run(site, Rendering.JSON, StaleRun.Interruption.NONE);
    assertEquals(0, run.exit().status(), run.out());
    var jobs = new TreeMap<String, String>();
    var set = new ArrayList<StaleAcceptance.Offer>();
    var lines = run.out().lines().toList();
    for (String line : lines) {
      JsonNode event = JSON.readTree(line);
      if (event.path("event").stringValue().equals("job")) {
        jobs.put(event.path("job").stringValue(), local(event.path("element").stringValue()));
      }
      for (JsonNode result : event.path("review")) {
        set.add(new StaleAcceptance.Offer(jobs.get(result.path("job").stringValue()), result));
      }
    }
    StaleAcceptance.WorldReview.read(site, set).commit();

    var files = new TreeMap<String, byte[]>();
    for (var offer : set) {
      files.put(
          offer.element(),
          Files.readAllBytes(site.resolve("bay/data/solved").resolve(offer.element() + ".solved")));
    }
    return files;
  }

  /// Every file and directory under the site by its path, each file with the fingerprint of its
  /// bytes, so that an empty directory left behind shows too.
  static Map<String, String> entries(Path site) throws IOException {
    return entries(site, _ -> true);
  }

  /// The entries whose path is wanted. A file that is not wanted is not read: Windows refuses to
  /// read the ledger of a session that still holds its lock.
  static Map<String, String> entries(Path site, Predicate<String> wanted) throws IOException {
    var entries = new TreeMap<String, String>(tree(site, wanted));
    try (var walk = Files.walk(site)) {
      for (Path directory : walk.filter(Files::isDirectory).toList()) {
        String path = relative(site, directory) + "/";
        if (wanted.test(path)) entries.put(path, "directory");
      }
    }
    return entries;
  }

  private static String relative(Path site, Path path) {
    return site.relativize(path).toString().replace('\\', '/');
  }

  static String local(String qualified) {
    assertTrue(qualified.startsWith("bay."), qualified);
    return qualified.substring("bay.".length());
  }

  /// Every file under the site by its path, with the fingerprint of its bytes.
  private static Map<String, String> tree(Path site) throws IOException {
    return tree(site, _ -> true);
  }

  private static Map<String, String> tree(Path site, Predicate<String> wanted) throws IOException {
    var files = new TreeMap<String, String>();
    try (var walk = Files.walk(site)) {
      for (Path file : walk.filter(Files::isRegularFile).toList()) {
        String path = relative(site, file);
        if (wanted.test(path)) files.put(path, Fingerprint.of(Files.readAllBytes(file)).text());
      }
    }
    return files;
  }
}
