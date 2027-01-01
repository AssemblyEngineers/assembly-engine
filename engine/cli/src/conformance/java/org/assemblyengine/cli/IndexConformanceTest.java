package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import tools.jackson.databind.ObjectMapper;

/// Runs `ae index verify` and `ae --json index verify` on the site of every case of
/// `engine/conformance/fixtures/index`, and each command line of a case's `usage.txt`: standard
/// output, standard error, the exit status and the files left in the site. A case with a
/// `snapshot.txt` also runs `ae index diff` and, when it has an `accept.txt`, `ae index
/// accept-drift`, each with and without `--json`, in a site laid out with the stored snapshots and
/// the plans of its `plans.base`. It enumerates the directory, so a new case is run without being
/// listed, and it fails when the directory holds none.
class IndexConformanceTest {
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final Path CASES = FIXTURES.resolve("index");
  private static final String RECEIPTS = "receipts";
  private static final String INDEX = "index";
  private static final String STATE = ".ae";
  // The directory of the stored snapshots the cases share, which is no case.
  private static final String SNAPSHOTS = "snapshots";

  @TestFactory
  Stream<DynamicTest> everyCase() throws IOException {
    List<Path> cases;
    try (Stream<Path> entries = Files.list(CASES)) {
      cases =
          entries
              .filter(Files::isDirectory)
              .filter(entry -> !entry.getFileName().toString().equals(SNAPSHOTS))
              .sorted()
              .toList();
    }

    assertFalse(cases.isEmpty(), "the index fixtures hold no case");

    var tests = new ArrayList<DynamicTest>();
    for (Path directory : cases) {
      String name = directory.getFileName().toString();
      tests.add(dynamicTest(name + " verify", () -> verify(directory, List.of())));
      tests.add(dynamicTest(name + " --json verify", () -> verify(directory, List.of("--json"))));
      if (Files.exists(directory.resolve("snapshot.txt"))) {
        for (String json : List.of("", "--json")) {
          List<String> global = json.isEmpty() ? List.of() : List.of(json);
          String label = json.isEmpty() ? "" : json + " ";
          tests.add(dynamicTest(name + " " + label + "diff", () -> diff(directory, global)));
          if (Files.exists(directory.resolve("accept.txt"))) {
            tests.add(
                dynamicTest(name + " " + label + "accept-drift", () -> accept(directory, global)));
          }
        }
      }
      Path usage = directory.resolve("usage.txt");
      if (Files.exists(usage)) {
        for (String line : CaseFiles.lines(usage)) {
          tests.add(dynamicTest(name + " usage " + line, () -> usage(directory, line)));
        }
      }
    }
    return tests.stream();
  }

  // Runs a verify in a copy of the case's site and holds it to the case's output and to the site
  // the case says it leaves.
  private void verify(Path directory, List<String> json) throws IOException {
    Path work = Files.createTempDirectory("index-case");
    try {
      boolean intermediate = intermediate(directory);
      if (intermediate) verifyPrefix(directory, json);
      var history = start(directory, work);
      var expected = history.expected(after(directory, history.original()));
      expected.put(WorldHistoryCases.LOCK, new byte[0]);
      var arguments = new ArrayList<String>(json);
      arguments.addAll(List.of("index", "verify"));
      CaseFiles.Run run = CaseFiles.run(arguments, work);
      String output = json.isEmpty() ? "verify.txt" : "verify.json";
      String text = CaseFiles.text(directory.resolve("verify.txt"));
      String stdout =
          intermediate
              ? staleManifest(json)
              : WorldHistoryCases.paths(CaseFiles.text(directory.resolve(output)));
      assertEquals(stdout, run.out(), "stdout");
      assertEquals("", run.err(), "stderr");
      assertEquals(
          !intermediate && text.startsWith("verified: ") ? 0 : 1, run.status(), "exit status");
      CaseFiles.assertSameFiles(expected, CaseFiles.read(work));
    } finally {
      CaseFiles.delete(work);
    }
  }

  /// These change fixtures name an intermediate manifest but supply a later receipt too.
  private static boolean intermediate(Path directory) {
    return List.of("merged-doorway", "unmerged-staged-other-plan-last")
        .contains(directory.getFileName().toString());
  }

  private void verifyPrefix(Path directory, List<String> json) throws IOException {
    Path work = Files.createTempDirectory("index-prefix");
    try {
      lay(directory, work);
      String change = CaseFiles.text(directory.resolve("change.txt")).strip();
      String last = change.substring(change.indexOf(' ') + 1);
      Path entries = work.resolve(RECEIPTS);
      try (var receipts = Files.list(entries)) {
        for (var receipt : receipts.toList()) {
          if (receipt.getFileName().toString().compareTo(last) > 0) CaseFiles.delete(receipt);
        }
      }
      if (change.startsWith("unmerge ")) {
        // The final reversal has yet to run, so its target still has its earlier 'done' bytes.
        String first = "r-000000000001/receipt.json";
        Files.copy(
            FIXTURES.resolve("receipt/staged-and-other-plan/receipts").resolve(first),
            entries.resolve(first),
            java.nio.file.StandardCopyOption.REPLACE_EXISTING);
      }
      var history = WorldHistoryCases.install(work);
      var expected = history.expected(history.original());
      expected.put(WorldHistoryCases.LOCK, new byte[0]);
      var arguments = new ArrayList<>(json);
      arguments.addAll(List.of("index", "verify"));
      var run = CaseFiles.run(arguments, work);
      String output = json.isEmpty() ? "verify.txt" : "verify.json";
      assertEquals(new CaseFiles.Run(0, CaseFiles.text(directory.resolve(output)), ""), run);
      CaseFiles.assertSameFiles(expected, CaseFiles.read(work));
    } finally {
      CaseFiles.delete(work);
    }
  }

  private static String staleManifest(List<String> json) {
    String path = WorldHistoryCases.OWNERSHIP + "manifest.json";
    String name = "the manifest does not name the latest indexed receipt";
    String message = "The ownership index is invalid: " + name + " (inconsistent).";
    if (json.isEmpty()) return "AE5003 inconsistent at " + path + ": " + message + "\n";
    return "{\"command\":\"index verify\",\"event\":\"started\"}\n"
        + "{\"event\":\"refused\",\"findings\":[{\"cause\":\"inconsistent\",\"code\":\"AE5003\",\"message\":\""
        + message
        + "\",\"name\":\""
        + name
        + "\",\"path\":\""
        + path
        + "\"}]}\n";
  }

  // Runs `ae index diff` in a copy of the case's site, which it must leave as it was: a diff takes
  // no lock and writes nothing, and it finishes with exit status 0 whatever its
  // verdict.
  private void diff(Path directory, List<String> json) throws IOException {
    Path work = Files.createTempDirectory("index-diff");
    try {
      var history = judged(directory, work);
      var expected = history.expected(history.original());
      CaseFiles.Run run = CaseFiles.run(command(directory, json, "diff"), work);
      String output = json.isEmpty() ? "diff.txt" : "diff.json";
      assertEquals(
          WorldHistoryCases.paths(CaseFiles.text(directory.resolve(output))), run.out(), "stdout");
      assertEquals("", run.err(), "stderr");
      assertEquals(0, run.status(), "exit status");
      if (json.isEmpty()) {
        assertFindings(directory, run.out());
      }
      CaseFiles.assertSameFiles(expected, CaseFiles.read(work));
    } finally {
      CaseFiles.delete(work);
    }
  }

  // Runs `ae index accept-drift` in a copy of the case's site. It finishes with exit status 0 and
  // refuses with 1, holds the lock whatever its end, and when it retired records leaves the
  // `index/` of `accept.from`.
  private void accept(Path directory, List<String> json) throws IOException {
    Path work = Files.createTempDirectory("index-accept");
    try {
      var history = judged(directory, work);
      var end = history.original();
      Path from = directory.resolve("accept.from");
      if (Files.exists(from)) {
        end.keySet().removeIf(path -> path.startsWith(INDEX + "/"));
        for (Map.Entry<String, byte[]> file :
            CaseFiles.read(FIXTURES.resolve(CaseFiles.text(from).strip()).resolve(INDEX))
                .entrySet()) {
          end.put(INDEX + "/" + file.getKey(), file.getValue());
        }
      }
      var expected = history.expected(end);
      expected.put(WorldHistoryCases.LOCK, new byte[0]);
      CaseFiles.Run run = CaseFiles.run(command(directory, json, "accept-drift"), work);
      String output = json.isEmpty() ? "accept.txt" : "accept.json";
      String text = CaseFiles.text(directory.resolve("accept.txt"));
      String expectedOutput = WorldHistoryCases.paths(CaseFiles.text(directory.resolve(output)));
      boolean pending = WorldSettlementCases.pending(history.original());
      String receipt =
          pending
              ? text.substring(
                  text.indexOf("receipts/r-") + "receipts/".length(),
                  text.indexOf("receipts/r-") + "receipts/".length() + 14)
              : "";
      if (pending) {
        expectedOutput = pendingAcceptance(directory, receipt, json);
      }
      assertEquals(expectedOutput, run.out(), "stdout");
      assertEquals("", run.err(), "stderr");
      assertEquals(text.startsWith("accepted: ") ? 0 : 1, run.status(), "exit status");
      if (pending && json.isEmpty()) {
        assertEquals(
            List.of("AE5003 pending " + WorldHistoryCases.ENTRIES + receipt + "/receipt.json -"),
            CaseFiles.printedFindings(run.out()));
      } else if (json.isEmpty() && run.status() == 1) {
        assertFindings(directory, run.out());
      }
      var actual = CaseFiles.read(work);
      CaseFiles.assertSameFiles(expected, actual);
      if (text.contains(" records in ")) {
        String id = text.strip().substring(text.lastIndexOf(' ') + 1);
        validateOwnership(
            "index-manifest", actual.get(WorldHistoryCases.OWNERSHIP + "manifest.json"));
        validateOwnership(
            "index-acceptance",
            actual.get(WorldHistoryCases.OWNERSHIP + "accepted/" + id + ".json"));
      }
    } finally {
      CaseFiles.delete(work);
    }
  }

  /// Validate the published bytes, including the identity of the new world records.
  private static void validateOwnership(String name, byte[] bytes) throws IOException {
    var document = new ObjectMapper().readTree(bytes);
    assertEquals(2, document.path("format").asInt(), name);
    var errors = SolveConformanceTest.schema(name + ".schema.json").validate(document);
    assertTrue(errors.isEmpty(), () -> name + " " + errors);
  }

  /// A pending operation prevents a writer from judging drift. Diff still reads the old evidence.
  private static String pendingAcceptance(Path directory, String receipt, List<String> json)
      throws IOException {
    String path = WorldHistoryCases.ENTRIES + receipt + "/receipt.json";
    String operation =
        directory.getFileName().toString().equals("unmerge-interrupted") ? "rollback" : "apply";
    String name = operation + " requires ae world settle";
    String message = "The ownership index is invalid: " + name + " (pending).";
    if (json.isEmpty()) return "AE5003 pending at " + path + ": " + message + "\n";
    return CaseFiles.lines(directory.resolve("accept.json")).getFirst()
        + "\n{\"event\":\"refused\",\"findings\":[{\"cause\":\"pending\",\"code\":\"AE5003\",\"message\":\""
        + message
        + "\",\"name\":\""
        + name
        + "\",\"path\":\""
        + path
        + "\"}]}\n";
  }

  // `ae [--json] index <command> --snapshot <value>`, with the value the case's `snapshot.txt`
  // holds.
  private static List<String> command(Path directory, List<String> json, String command)
      throws IOException {
    var arguments = new ArrayList<String>(json);
    arguments.addAll(
        List.of(
            "index",
            command,
            "--snapshot",
            CaseFiles.lines(directory.resolve("snapshot.txt")).getFirst()));
    return arguments;
  }

  // Lays the case's site out and adds what a judgment of drift reads: every stored snapshot of the
  // fixtures, which a value of `--snapshot` names among all of them, and the plans of the plan
  // directory fixture case that `plans.base` names. Returns the files the site holds.
  private WorldHistoryCases judged(Path directory, Path work) throws IOException {
    CaseFiles.copy(CASES.resolve(SNAPSHOTS), work.resolve(".ae/snapshots"));
    CaseFiles.copy(FIXTURES.resolve("check").resolve(SNAPSHOTS), work.resolve(".ae/snapshots"));
    Path plans = directory.resolve("plans.base");
    if (Files.exists(plans)) {
      Path source = FIXTURES.resolve(CaseFiles.text(plans).strip()).resolve(".ae/plans");
      CaseFiles.copy(source, work.resolve(".ae/plans"));
    }
    return start(directory, work);
  }

  // Runs one line of `usage.txt`, its cause, the arguments after `ae` and then what the message
  // says after its cause, in a copy of the case's site, which it must leave as it was.
  private void usage(Path directory, String line) throws IOException {
    Path work = Files.createTempDirectory("index-usage");
    try {
      var history = start(directory, work);
      var expected = history.expected(history.original());
      List<String> parts = Arrays.asList(line.split(" \\| ", 2));
      List<String> words = Arrays.asList(parts.getFirst().split(" ", -1));
      String cause = words.getFirst();
      String said = parts.size() == 1 ? cause : cause + ": " + parts.getLast();
      List<String> arguments = words.subList(1, words.size());
      var json = new ArrayList<>(arguments);
      if (!arguments.isEmpty() && !arguments.getFirst().equals("--json")) {
        json.addFirst("--json");
      }
      CaseFiles.Run canonical = CaseFiles.run(json, work);
      assertEquals("", canonical.out(), "stdout");
      assertEquals(
          "AE1003 " + cause + ": The command line is not accepted: " + said + ".\n",
          canonical.err(),
          "stderr");
      assertEquals(2, canonical.status(), "exit status");
      if (!arguments.contains("--json")) {
        CaseFiles.Run run = CaseFiles.run(arguments, work);
        assertTrue(run.err().startsWith("error[AE1003]: "), run.err());
        assertEquals(2, run.status(), "exit status");
      }
      CaseFiles.assertSameFiles(expected, CaseFiles.read(work));
    } finally {
      CaseFiles.delete(work);
    }
  }

  // Lays the case's site out in the working directory and returns the files it holds: its own
  // `receipts/` or else the store of its `receipts.base`, its `index/` and its `.ae/`.
  private WorldHistoryCases start(Path directory, Path work) throws IOException {
    lay(directory, work);
    boolean interrupted =
        WorldSettlementCases.pending(CaseFiles.read(work))
            || Files.exists(directory.resolve(".ae/index/pending.json"));
    // A missing manifest is a preserved gap. A present but invalid one is a staged fault.
    boolean corrupt =
        Files.exists(directory.resolve("index/manifest.json"))
            && CaseFiles.text(directory.resolve("verify.txt")).startsWith("AE5003 ");
    return WorldHistoryCases.install(work, intermediate(directory) || interrupted || corrupt);
  }

  private void lay(Path directory, Path work) throws IOException {
    String header = CaseFiles.text(FIXTURES.resolve("plan-directory/one-box/site.ae"));
    if (directory.getFileName().toString().equals("role-changed")) {
      header = header.replace("minecraft:overworld", "minecraft:the_nether");
    }
    Files.writeString(work.resolve("site.ae"), header);
    Path own = directory.resolve(RECEIPTS);
    CaseFiles.copy(
        Files.isDirectory(own) ? own : store(directory.resolve("receipts.base")),
        work.resolve(RECEIPTS));
    for (String part : List.of(INDEX, STATE)) {
      if (Files.isDirectory(directory.resolve(part))) {
        CaseFiles.copy(directory.resolve(part), work.resolve(part));
      }
    }
  }

  // The files a verify leaves: the site it started with and the empty lock it takes, except that a
  // site with a pending change holds the index of `index.from` and the store of `receipts.from`,
  // and no file of the pending change.
  private Map<String, byte[]> after(Path directory, Map<String, byte[]> started)
      throws IOException {
    var expected = new TreeMap<String, byte[]>(started);
    Path from = directory.resolve("receipts.from");
    if (Files.exists(from)) {
      expected
          .keySet()
          .removeIf(path -> path.startsWith(RECEIPTS + "/") || path.startsWith(".ae/index/"));
      for (Map.Entry<String, byte[]> file : CaseFiles.read(store(from)).entrySet()) {
        expected.put(RECEIPTS + "/" + file.getKey(), file.getValue());
      }
    }
    CaseFiles.expectedIndex(FIXTURES, directory, expected);
    return expected;
  }

  private static void assertFindings(Path directory, String output) throws IOException {
    Path findings = directory.resolve("findings.txt");
    if (Files.exists(findings)) {
      assertEquals(
          CaseFiles.lines(findings).stream().map(WorldHistoryCases::paths).toList(),
          CaseFiles.printedFindings(output),
          "findings");
    }
  }

  // The `receipts/` of the receipt fixture case a file of the case names.
  private static Path store(Path name) throws IOException {
    return FIXTURES.resolve(CaseFiles.text(name).strip()).resolve(RECEIPTS);
  }
}
