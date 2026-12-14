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
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.core.EditorInputs;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.lsp.StandaloneCapture;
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

  @TestFactory
  Stream<DynamicTest> usage() throws IOException {
    Path file = StaleCase.ROOT.resolve("command-line/usage.txt");
    return Files.readAllLines(file).stream()
        .map(line -> line.split("\\|", -1))
        .map(fields -> dynamicTest(fields[0], () -> usage(fields)));
  }

  private void usage(String[] fields) throws IOException {
    var arguments = new ArrayList<>(List.of("solve"));
    arguments.addAll(List.of(fields[0].split(",", -1)));
    if (fields[1].equals("accepted")) {
      var run = assertInstanceOf(Invocation.Run.class, Invocation.parse(arguments));
      assertTrue(((SolveCommand) run.command()).stale);
      return;
    }
    Path site = Files.createDirectories(temp.resolve("usage"));
    var run = CaseFiles.run(arguments, site);
    assertEquals(2, run.status());
    assertEquals("", run.out());
    assertTrue(run.err().contains("AE1003 " + fields[1] + ":"), run.err());
    try (var entries = Files.list(site)) {
      assertEquals(0, entries.count());
    }
  }

  @Test
  void helpIsTheContractsText() throws IOException {
    var run = CaseFiles.run(List.of("solve", "--help"), Files.createDirectories(temp.resolve("h")));
    assertEquals(0, run.status());
    assertEquals(Files.readString(StaleCase.ROOT.resolve("command-line/help.txt")), run.out());
  }

  /// A misspelled store directory that appears once the compile has bound the site reaches the
  /// store admission of the first element's solver, which refuses it before any job, placed at the
  /// whole site file as a single solve's admission places it.
  @Test
  void refusesAMisspelledStoreAddedAfterBinding() throws Exception {
    var c = StaleCase.read(StaleCase.ROOT.resolve("chain"));
    StaleRun.Change misspell = root -> Files.createDirectories(root.resolve("data/Stores"));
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
        run.out());
    assertEquals(
        "AE2343 not_accepted at site.ae: Reserved path spelling is invalid: data/Stores must be"
            + " spelled data/stores.\n",
        text.out());
    assertEquals(before, tree(site));
    assertTrue(Files.notExists(site.resolve(".ae/jobs/serve-1")));
  }

  private void check(StaleCase c) throws Exception {
    Path site = prepare(c, temp.resolve(c.name()));
    var before = entries(site);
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
    for (JsonNode finding : terminal.path("findings")) {
      findings.add(
          finding.path("code").stringValue()
              + " "
              + finding.path("cause").stringValue()
              + " "
              + finding.path("name").stringValue());
    }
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
    compare(c, site, run.out());
  }

  /// The events and the text the case holds, with the site's root as the contract spells it.
  private void compare(StaleCase c, Path site, String json) throws Exception {
    Path actual = Files.createDirectories(Path.of("build/stale-actual").resolve(c.name()));
    Path events = c.directory().resolve("events.jsonl");
    if (Files.exists(events)) {
      Files.writeString(actual.resolve("events.jsonl"), root(site, json));
      assertEquals(Files.readString(events), root(site, json));
    }
    Path stdout = c.directory().resolve("stdout.txt");
    if (Files.exists(stdout)) {
      Path again = prepare(c, temp.resolve(c.name() + "-text"));
      var text = StaleRun.run(again, Rendering.TEXT, interruptionOf(c));
      assertEquals("", text.err());
      Files.writeString(actual.resolve("stdout.txt"), text.out());
      assertEquals(Files.readString(stdout), text.out());
    }
  }

  private static StaleRun.Interruption interruptionOf(StaleCase c) {
    int jobs = (int) c.run().stream().filter(line -> line.startsWith("job ")).count();
    if (!c.interrupts().isEmpty()) {
      return jobs == 0
          ? new StaleRun.Interruption(true, 0, false)
          : new StaleRun.Interruption(false, jobs + 1, false);
    }
    return c.outcomes().containsValue("cancelled")
        ? new StaleRun.Interruption(false, 0, true)
        : StaleRun.Interruption.NONE;
  }

  private static String root(Path site, String text) {
    String prefix = site.toUri().toString();
    return text.replace(prefix.endsWith("/") ? prefix : prefix + "/", "file:///site/");
  }

  /// Reads the jobs the run started, what each captured and how each ended, into the lines of the
  /// case's `run.txt`, and gives the review set when the run finished with one.
  private List<StaleAcceptance.Offer> observe(
      StaleCase c, Path site, List<JsonNode> events, List<String> actual) throws IOException {
    var jobs = new ArrayList<JsonNode>();
    events.stream().filter(e -> e.path("event").stringValue().equals("job")).forEach(jobs::add);
    if (jobs.isEmpty()) return List.of();

    var payloads = new TreeMap<String, String>(CodePointOrder.INSTANCE);
    var elements = new ArrayList<String>();
    boolean owned = true;
    for (JsonNode job : jobs) {
      String element = job.path("element").stringValue();
      elements.add(element);
      var captured = captured(site, element);
      owned &= captured.contains("owner true");
      payloads.put(
          element,
          captured.stream()
              .filter(l -> l.startsWith("payload "))
              .findFirst()
              .orElseThrow()
              .substring(8));
    }
    actual.add(owned ? "writes .ae/jobs/serve-1" : "no ownership file");

    var proposals = new TreeMap<String, String>(CodePointOrder.INSTANCE);
    for (JsonNode job : jobs) {
      String element = job.path("element").stringValue();
      actual.add(
          "job "
              + element
              + " "
              + job.path("component").stringValue()
              + " "
              + job.path("solver").stringValue());
      var stores = new ArrayList<String>();
      for (String line : captured(site, element)) {
        String[] words = line.split(" ", -1);
        if (words[0].equals("store")) {
          stores.add(
              "capture data/stores/"
                  + job.path("component").stringValue()
                  + "/"
                  + words[1]
                  + " proposal "
                  + words[2]);
        } else if (words[0].contains(".")) {
          String other = words[0].substring(0, words[0].indexOf('.'));
          actual.add("capture " + words[0] + " " + classify(site, proposals, other, words));
        }
      }
      actual.addAll(stores);
      actual.add("outcome " + element + " " + c.outcomes().getOrDefault(element, "done"));
      proposals.put(element, payloads.get(element));
    }

    var finished = events.getLast();
    var directories = new ArrayList<String>();
    for (JsonNode job : jobs) directories.add(job.path("job").stringValue());
    for (int index = 0; index < jobs.size(); index++) {
      Path directory = site.resolve(".ae/jobs").resolve(directories.get(index));
      boolean saved = Files.exists(directory.resolve("result.json"));
      if (saved) actual.add("saves " + elements.get(index));
      assertEquals(
          finished.path("event").stringValue().equals("finished"),
          Files.exists(directory.resolve("review.json")));
    }
    for (int index = 0; index < jobs.size(); index++) {
      if (Files.notExists(site.resolve(".ae/jobs").resolve(directories.get(index)))) {
        actual.add("removes " + elements.get(index));
      }
    }

    var set = new ArrayList<StaleAcceptance.Offer>();
    if (finished.path("event").stringValue().equals("finished")) {
      String expected = String.join(",", directories);
      var ids = new ArrayList<String>();
      for (JsonNode result : finished.path("review")) {
        ids.add(result.path("job").stringValue());
        assertTrue(result.path("files").toString().indexOf("review.json") < 0);
        set.add(new StaleAcceptance.Offer(elements.get(ids.size() - 1), result));
      }
      assertEquals(expected, String.join(",", ids));
      actual.add("review " + String.join(" ", elements));
    }
    return set;
  }

  /// Whether a solved file a job captured is an earlier job's proposal, the accepted file or none.
  private static String classify(
      Path site, Map<String, String> proposals, String element, String[] words) throws IOException {
    if (words[1].equals("absent")) return "absent";
    if (words[1].equals(proposals.get(element))) return "proposal";
    var payload =
        Engine.solvedPayload(
            Files.readAllBytes(site.resolve("data/solved").resolve(words[0])),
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
      Path solved = site.resolve("data/solved").resolve(c.modified().orElseThrow() + ".solved");
      Files.write(solved, new byte[] {'x'}, StandardOpenOption.APPEND);
    }
    var names = set.stream().map(StaleAcceptance.Offer::element).toList();
    var before = tree(site);
    var refusal = StaleAcceptance.refusal(site, set);
    if (refusal.isPresent()) {
      actual.add(
          "accept refused "
              + refusal.orElseThrow().reason()
              + " "
              + refusal.orElseThrow().element());
      assertEquals(before, tree(site));
      return;
    }

    var undo = StaleAcceptance.commit(set);
    actual.add("accept " + String.join(" ", names));
    var stores = new TreeSet<String>(CodePointOrder.INSTANCE);
    for (String path : tree(site).keySet()) {
      if (path.startsWith("data/stores/") && !before.containsKey(path)) stores.add(path);
    }
    for (String path : stores) {
      actual.add("commits " + path + " " + Files.readString(site.resolve(path)));
    }

    var accepted = tree(site);
    undo.run();
    assertEquals(before, tree(site), "one undo restores every destination");
    StaleAcceptance.commit(set);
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
  /// binding is placed at the whole site file, and the run's own findings check it.
  private static List<String> plan(Path site, EditorInputs inputs) throws Exception {
    var lines = new ArrayList<String>();
    for (var diagnostic : StandaloneCapture.compile(site, inputs).result().findings()) {
      if (diagnostic.standing() == Finding.Standing.WARNING) continue;
      var named = (Finding.Named) diagnostic.finding();
      if (named.place() instanceof Place.WholeFile) continue;
      lines.add(
          named.code().text()
              + " "
              + named.cause().text()
              + " "
              + named.name()
              + " "
              + diagnostic.standing().name().toLowerCase(Locale.ROOT));
    }
    return lines;
  }

  /// The case's site with the solved files its `site.txt` lists: the ones the design has current
  /// are the files the command itself proposed and the client accepted, and every other one is a
  /// file proposed for a different design.
  private Path prepare(StaleCase c, Path site) throws Exception {
    var pending = new TreeSet<String>();
    for (String line : c.plan()) pending.add(line.split(" ", -1)[2]);
    var current = c.accepted().stream().filter(element -> !pending.contains(element)).toList();
    var genuine = current.isEmpty() ? Map.<String, byte[]>of() : bootstrap(c, c.design());

    var files = new TreeMap<String, byte[]>();
    for (String element : c.accepted()) {
      files.put(element, current.contains(element) ? genuine.get(element) : donor(c));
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

  private byte[] donor(StaleCase c) throws Exception {
    if (donor == null) {
      donor = bootstrap(c, "road donor {\n  width = 1\n}\n").get("donor");
    }
    return donor;
  }

  /// Solves the design with the command on a site of its own, accepts the review set, and gives the
  /// solved file of each element.
  private Map<String, byte[]> bootstrap(StaleCase c, String design) throws Exception {
    Path site = Files.createTempDirectory(temp, "bootstrap").toRealPath();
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
    Files.createDirectories(site.resolve(StaleCase.CONTROL));

    var run = StaleRun.run(site, Rendering.JSON, StaleRun.Interruption.NONE);
    assertEquals(0, run.exit().status(), run.out());
    var jobs = new TreeMap<String, String>();
    var set = new ArrayList<StaleAcceptance.Offer>();
    var lines = run.out().lines().toList();
    for (String line : lines) {
      JsonNode event = JSON.readTree(line);
      if (event.path("event").stringValue().equals("job")) {
        jobs.put(event.path("job").stringValue(), event.path("element").stringValue());
      }
      for (JsonNode result : event.path("review")) {
        set.add(new StaleAcceptance.Offer(jobs.get(result.path("job").stringValue()), result));
      }
    }
    assertTrue(StaleAcceptance.refusal(site, set).isEmpty());
    StaleAcceptance.commit(set);

    var files = new TreeMap<String, byte[]>();
    for (var offer : set) {
      files.put(
          offer.element(),
          Files.readAllBytes(site.resolve("data/solved").resolve(offer.element() + ".solved")));
    }
    return files;
  }

  /// Every file and directory under the site by its path, each file with the fingerprint of its
  /// bytes, so that an empty directory left behind shows too.
  private static Map<String, String> entries(Path site) throws IOException {
    var entries = new TreeMap<String, String>(tree(site));
    try (var walk = Files.walk(site)) {
      for (Path path : walk.filter(Files::isDirectory).toList()) {
        entries.put(site.relativize(path) + "/", "directory");
      }
    }
    return entries;
  }

  /// Every file under the site by its path, with the fingerprint of its bytes.
  private static Map<String, String> tree(Path site) throws IOException {
    var files = new TreeMap<String, String>();
    try (var walk = Files.walk(site)) {
      for (Path path : walk.filter(Files::isRegularFile).toList()) {
        files.put(
            site.relativize(path).toString(), Fingerprint.of(Files.readAllBytes(path)).text());
      }
    }
    return files;
  }
}
