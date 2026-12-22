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
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.lsp.StandaloneCapture;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// Runs each case of the design edit fixtures against the command: the offer each solve makes, the
/// refusal of a solution, the design files a client leaves once it accepts the offers, and what the
/// accepted site then has to solve.
class SolveDesignEditsConformanceTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Path ROOT =
      Path.of(System.getProperty("assembly.fixtureRoot"), "solve-design-edits");
  private static final String SERVED = "served";
  @TempDir Path temp;

  @TestFactory
  Stream<DynamicTest> cases() throws IOException {
    try (var listed = Files.list(ROOT)) {
      return listed
          .filter(Files::isDirectory)
          .filter(directory -> !directory.getFileName().toString().equals(SERVED))
          .sorted()
          .toList()
          .stream()
          .map(
              directory -> dynamicTest(directory.getFileName().toString(), () -> check(directory)));
    }
  }

  /// A case's site with its other design files and the edits its solvers propose.
  private Path site(StaleCase c) throws Exception {
    Path site = SolveStaleConformanceTest.prepare(temp, c, temp.resolve(c.name()));
    try (var walk = Files.walk(c.directory())) {
      for (Path file : walk.filter(Files::isRegularFile).sorted().toList()) {
        Path relative = c.directory().relativize(file);
        String name = relative.toString();
        if (name.endsWith(".ae") && !name.equals("design.ae") && !relative.startsWith("after")) {
          Path target = site.resolve(relative);
          Files.createDirectories(target.getParent());
          Files.copy(file, target);
        }
      }
    }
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
      if (!c.locked().isEmpty()) {
        String library = lockedLibrary(site);
        lines = lines.stream().map(line -> line.replace("{library}", library)).toList();
      }
      Files.write(control.resolve("edits." + element.getKey()), lines);
    }
    return site;
  }

  /// The path of the site's one locked library, as its design files are spelled.
  private static String lockedLibrary(Path site) throws IOException {
    try (var listed = Files.list(site.resolve(".ae/libraries"))) {
      return ".ae/libraries/" + listed.findFirst().orElseThrow().getFileName();
    }
  }

  /// Performs the steps of `run.txt`, each of which adds the lines that follow it. A line that is
  /// not a step is what an earlier step printed.
  private void check(Path directory) throws Exception {
    var c = StaleCase.read(directory);
    Path site = site(c);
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
    assertEquals(c.run(), actual);
  }

  /// The files a person's design and solves live in, by path and content.
  private static Map<String, String> authored(Path site) throws IOException {
    var files = new TreeMap<String, String>(SolveStaleConformanceTest.entries(site));
    files.keySet().removeIf(path -> path.startsWith(".ae"));
    return files;
  }

  private List<String> command(Path site, String... arguments) throws IOException {
    var inputs = StaleRun.inputs(site);
    var command = new ArrayList<>(List.of("--json", "solve"));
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
        Files.readString(site.resolve("ae.lock")).contains("\"test.other\"")
            ? "test.other"
            : "test.chain";
    var events = events(site, command(site, element, "--component", component, "--solver", "lay"));
    JsonNode result = events.getLast().path("result");
    assertTrue(result.isObject(), () -> events.getLast().toString());
    String outcome = result.path("outcome").stringValue();
    actual.add("outcome " + outcome);
    if (!outcome.equals("done")) {
      actual.add("summary " + result.path("report").path("summary").stringValue());
      assertFalse(result.path("edit").isObject(), result::toString);
      return List.of();
    }
    describe(site, element, result, actual);
    return List.of(new StaleAcceptance.Offer(element, result));
  }

  private List<StaleAcceptance.Offer> stale(Path site, List<String> actual) throws Exception {
    var events = events(site, command(site, "--stale"));
    var elements = new TreeMap<String, String>();
    var offers = new ArrayList<StaleAcceptance.Offer>();
    for (JsonNode event : events) {
      if (event.path("event").stringValue().equals("job")) {
        elements.put(event.path("job").stringValue(), event.path("element").stringValue());
        actual.add("job " + event.path("element").stringValue());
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
      terminal.path("pending").forEach(name -> names.add(name.stringValue()));
      actual.add("pending " + String.join(" ", names));
    }
    return offers;
  }

  /// One line for each change of an offer, in the offer's order.
  private static void describe(Path site, String element, JsonNode result, List<String> actual)
      throws IOException {
    for (JsonNode change : result.path("edit").path("documentChanges")) {
      String kind = change.path("kind").stringValue();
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
              + site.relativize(file.toAbsolutePath()).toString().replace('\\', '/')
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
    var unknown = new ArrayList<StaleAcceptance.Offer>();
    for (var offer : offers) {
      var result = (tools.jackson.databind.node.ObjectNode) offer.result().deepCopy();
      var changes =
          (tools.jackson.databind.node.ArrayNode) result.path("edit").path("documentChanges");
      changes.addObject().put("kind", "another");
      unknown.add(new StaleAcceptance.Offer(offer.element(), result));
    }
    assertEquals("unknown_change", StaleAcceptance.refusal(site, unknown).orElseThrow().reason());

    var refusal = StaleAcceptance.refusal(site, offers);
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
        String path = site.relativize(file.toAbsolutePath()).toString().replace('\\', '/');
        if (!edited.contains(path)) edited.add(path);
      }
    }

    var undo = StaleAcceptance.commit(offers);
    for (String path : edited) {
      assertEquals(
          Files.readString(c.directory().resolve("after").resolve(path), StandardCharsets.UTF_8),
          Files.readString(site.resolve(path), StandardCharsets.UTF_8),
          path);
    }
    var accepted = authored(site);
    undo.run();
    var restored = authored(site);
    restored.keySet().removeIf(path -> path.endsWith("/") && !before.containsKey(path));
    assertEquals(before, restored);
    StaleAcceptance.commit(offers);
    assertEquals(accepted, authored(site));
    actual.add("accept");
  }

  /// The compile's pending and error findings that name an element.
  private static List<String> plan(Path site) throws Exception {
    var lines = new ArrayList<String>();
    var inputs = StaleRun.inputs(site);
    for (var diagnostic : StandaloneCapture.compile(site, inputs).result().findings()) {
      if (diagnostic.standing() == Finding.Standing.WARNING) continue;
      var finding = diagnostic.finding();
      lines.add(
          finding.code().text()
              + " "
              + finding.cause().text()
              + (finding instanceof Finding.Named named ? " " + named.name() : "")
              + " "
              + diagnostic.standing().name().toLowerCase(Locale.ROOT));
    }
    lines.sort(CodePointOrder.INSTANCE);
    return lines;
  }
}
