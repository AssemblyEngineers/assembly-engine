package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
  private static final String PENDING = ".ae/index/";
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
      Map<String, byte[]> expected = after(directory, start(directory, work));
      var arguments = new ArrayList<String>(json);
      arguments.addAll(List.of("index", "verify"));
      CaseFiles.Run run = CaseFiles.run(arguments, work);
      String output = json.isEmpty() ? "verify.txt" : "verify.json";
      String text = CaseFiles.text(directory.resolve("verify.txt"));
      assertEquals(CaseFiles.text(directory.resolve(output)), run.out(), "stdout");
      assertEquals("", run.err(), "stderr");
      assertEquals(text.startsWith("verified: ") ? 0 : 1, run.status(), "exit status");
      CaseFiles.assertSameFiles(expected, CaseFiles.read(work));
    } finally {
      CaseFiles.delete(work);
    }
  }

  // Runs `ae index diff` in a copy of the case's site, which it must leave as it was: a diff takes
  // no lock and writes nothing, and it finishes with exit status 0 whatever its
  // verdict.
  private void diff(Path directory, List<String> json) throws IOException {
    Path work = Files.createTempDirectory("index-diff");
    try {
      Map<String, byte[]> expected = judged(directory, work);
      CaseFiles.Run run = CaseFiles.run(command(directory, json, "diff"), work);
      String output = json.isEmpty() ? "diff.txt" : "diff.json";
      assertEquals(CaseFiles.text(directory.resolve(output)), run.out(), "stdout");
      assertEquals("", run.err(), "stderr");
      assertEquals(0, run.status(), "exit status");
      if (json.isEmpty()) {
        CaseFiles.assertFindings(directory, json, run.out());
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
      var expected = new TreeMap<String, byte[]>(judged(directory, work));
      Path from = directory.resolve("accept.from");
      if (Files.exists(from)) {
        expected.keySet().removeIf(path -> path.startsWith(INDEX + "/"));
        for (Map.Entry<String, byte[]> file :
            CaseFiles.read(FIXTURES.resolve(CaseFiles.text(from).strip()).resolve(INDEX))
                .entrySet()) {
          expected.put(INDEX + "/" + file.getKey(), file.getValue());
        }
      }
      expected.put(CaseFiles.LOCK, new byte[0]);
      CaseFiles.Run run = CaseFiles.run(command(directory, json, "accept-drift"), work);
      String output = json.isEmpty() ? "accept.txt" : "accept.json";
      String text = CaseFiles.text(directory.resolve("accept.txt"));
      assertEquals(CaseFiles.text(directory.resolve(output)), run.out(), "stdout");
      assertEquals("", run.err(), "stderr");
      assertEquals(text.startsWith("accepted: ") ? 0 : 1, run.status(), "exit status");
      if (json.isEmpty() && run.status() == 1) {
        CaseFiles.assertFindings(directory, json, run.out());
      }
      CaseFiles.assertSameFiles(expected, CaseFiles.read(work));
    } finally {
      CaseFiles.delete(work);
    }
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
  private Map<String, byte[]> judged(Path directory, Path work) throws IOException {
    start(directory, work);
    CaseFiles.copy(CASES.resolve(SNAPSHOTS), work.resolve(".ae/snapshots"));
    CaseFiles.copy(FIXTURES.resolve("check").resolve(SNAPSHOTS), work.resolve(".ae/snapshots"));
    Path plans = directory.resolve("plans.base");
    if (Files.exists(plans)) {
      Path source = FIXTURES.resolve(CaseFiles.text(plans).strip()).resolve(".ae/plans");
      CaseFiles.copy(source, work.resolve(".ae/plans"));
    }
    return new TreeMap<>(CaseFiles.read(work));
  }

  // Runs one line of `usage.txt`, its cause, the arguments after `ae` and then what the message
  // says after its cause, in a copy of the case's site, which it must leave as it was.
  private void usage(Path directory, String line) throws IOException {
    Path work = Files.createTempDirectory("index-usage");
    try {
      Map<String, byte[]> expected = start(directory, work);
      List<String> parts = Arrays.asList(line.split(" \\| ", 2));
      List<String> words = Arrays.asList(parts.getFirst().split(" ", -1));
      String cause = words.getFirst();
      String said = parts.size() == 1 ? cause : cause + ": " + parts.getLast();
      CaseFiles.Run run = CaseFiles.run(words.subList(1, words.size()), work);
      assertEquals("", run.out(), "stdout");
      assertEquals(
          "AE1003 " + cause + ": The command line is not accepted: " + said + ".\n",
          run.err(),
          "stderr");
      assertEquals(2, run.status(), "exit status");
      CaseFiles.assertSameFiles(expected, CaseFiles.read(work));
    } finally {
      CaseFiles.delete(work);
    }
  }

  // Lays the case's site out in the working directory and returns the files it holds: its own
  // `receipts/` or else the store of its `receipts.base`, its `index/` and its `.ae/`.
  private Map<String, byte[]> start(Path directory, Path work) throws IOException {
    Path own = directory.resolve(RECEIPTS);
    CaseFiles.copy(
        Files.isDirectory(own) ? own : store(directory.resolve("receipts.base")),
        work.resolve(RECEIPTS));
    for (String part : List.of(INDEX, STATE)) {
      if (Files.isDirectory(directory.resolve(part))) {
        CaseFiles.copy(directory.resolve(part), work.resolve(part));
      }
    }
    return new TreeMap<>(CaseFiles.read(work));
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
          .removeIf(path -> path.startsWith(RECEIPTS + "/") || path.startsWith(PENDING));
      for (Map.Entry<String, byte[]> file : CaseFiles.read(store(from)).entrySet()) {
        expected.put(RECEIPTS + "/" + file.getKey(), file.getValue());
      }
    }
    CaseFiles.expectedIndex(FIXTURES, directory, expected);
    expected.put(CaseFiles.LOCK, new byte[0]);
    return expected;
  }

  // The `receipts/` of the receipt fixture case a file of the case names.
  private static Path store(Path name) throws IOException {
    return FIXTURES.resolve(CaseFiles.text(name).strip()).resolve(RECEIPTS);
  }
}
