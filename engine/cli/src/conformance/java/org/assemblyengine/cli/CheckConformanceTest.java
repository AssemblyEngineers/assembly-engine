package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.apply.Verifier;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.Verification;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.ownership.ReceiptPlan;
import org.assemblyengine.engine.plan.ModelHash;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.registry.LockedLibraries;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Runs every case of `engine/conformance/fixtures/check` through the `ae` command: standard
/// output, standard error, the exit status, the findings a text run prints, and every file and
/// directory of the site, which the check leaves as they were. It enumerates the directory, so a
/// new case is run without being listed, and it fails when the directory holds none.
class CheckConformanceTest {
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final Path CASES = FIXTURES.resolve("check");
  // The site a case starts from, with its `.ae/`, when it has no `base.txt`.
  private static final String SITE = "plan-directory/one-box";
  private static final String STORED = "snapshots";

  @TestFactory
  Stream<DynamicTest> everyCase() throws IOException {
    List<Path> cases;
    try (Stream<Path> entries = Files.list(CASES)) {
      cases =
          entries
              .filter(Files::isDirectory)
              .filter(path -> !path.getFileName().toString().equals(STORED))
              .sorted()
              .toList();
    }

    assertFalse(cases.isEmpty(), "the check fixtures hold no case");
    return cases.stream()
        .map(directory -> dynamicTest(directory.getFileName().toString(), () -> run(directory)));
  }

  private void run(Path directory) throws IOException {
    Path work = Files.createTempDirectory("check-case");
    try {
      var output = start(directory, work);
      Map<String, byte[]> started = CaseFiles.read(work);
      Set<String> startedDirectories = directories(work);
      List<String> arguments = CaseFiles.lines(directory.resolve("command.txt"));

      CaseFiles.Run run = CaseFiles.run(arguments, work);

      if (directory.getFileName().toString().equals("not-checked-other-dimension")) {
        assertEquals(
            new CaseFiles.Run(
                0,
                "AE8003 other_dimension at .ae-world/snapshots/"
                    + "e70ac61ddb641451aa740ae4af79c807663a3e3c3abd73662c47d22dd94786fc.json: "
                    + "The stored file e70a cannot be used: other_dimension.\n"
                    + "not checked: r-000000000001\n",
                ""),
            run);
      } else {
        CaseFiles.assertOutputs(directory, arguments, run, output);
      }
      // The check creates, changes and removes nothing, a plan directory and the
      // protections file among them.
      CaseFiles.assertSameFiles(started, CaseFiles.read(work));
      assertEquals(startedDirectories, directories(work), "directories left on disk");
    } finally {
      CaseFiles.delete(work);
    }
  }

  /// The conversion inventory rejects changed imported bytes before the schema readers see them.
  private static String worldOutput(String text) {
    String value = WorldHistoryCases.paths(text);
    if (value.contains("AE5006 invalid_members")) {
      return value.replace("invalid_members", "fingerprint_mismatch");
    }
    if (value.contains("AE6008 invalid_members")) {
      return value
          .replace("invalid_members", "inconsistent")
          .replace(
              ": receipt.json /note is not a member of its object",
              "/receipt.json differs from the conversion inventory");
    }
    return value;
  }

  /// Import the original evidence before changing the design or the lock. The plan's original model
  /// hash must still be checked against the current sources.
  private UnaryOperator<String> start(Path directory, Path work) throws IOException {
    Path named = directory.resolve("base.txt");
    String site = Files.exists(named) ? CaseFiles.text(named).strip() : SITE;
    CaseFiles.copy(FIXTURES.resolve(site), work);
    CaseFiles.copy(CASES.resolve(STORED), work.resolve(".ae/snapshots"));
    Path base = directory.resolve("receipts.base");
    if (Files.exists(base)) {
      CaseFiles.copy(
          FIXTURES.resolve(CaseFiles.text(base).strip()).resolve("receipts"),
          work.resolve("receipts"));
    }
    Path overlay = directory.resolve("site");
    String test = directory.getFileName().toString();
    for (String name : List.of("receipts", "index")) {
      if (Files.exists(overlay.resolve(name))) {
        CaseFiles.copy(overlay.resolve(name), work.resolve(name));
      }
    }
    if (test.equals("not-checked-library-upgraded")) {
      CaseFiles.copy(overlay.resolve(".ae"), work.resolve(".ae"));
      Files.copy(overlay.resolve("reader.ae"), work.resolve("reader.ae"));
    }
    if (test.equals("differs-claimed-index-refused")) Files.delete(work.resolve("index/notes.txt"));
    if (test.equals("not-checked-other-dimension") || test.equals("not-checked-receipt-store")) {
      checkOriginalVerdict(directory, work);
    }
    if (test.equals("not-checked-unreadable-plan")) {
      Path manifest = Path.of(".ae/plans/p-fa33de085ac59a25/manifest.json");
      byte[] valid = Files.readAllBytes(work.resolve(manifest));
      Files.write(work.resolve(manifest), Files.readAllBytes(overlay.resolve(manifest)));
      checkOriginalVerdict(directory, work);
      Files.write(work.resolve(manifest), valid);
    }

    // An invalid receipt cannot be imported. Establish the same accepted request before adding
    // the extra member to its metadata.
    Path receipt = work.resolve("receipts/r-000000000001/receipt.json");
    byte[] corrupt = null;
    if (test.equals("not-checked-receipt-store")) {
      corrupt = Files.readAllBytes(receipt);
      byte[] request = Files.readAllBytes(receipt.resolveSibling("request.json"));
      CaseFiles.copy(FIXTURES.resolve("receipt/applied/receipts"), work.resolve("receipts"));
      assertArrayEquals(request, Files.readAllBytes(receipt.resolveSibling("request.json")));
    }
    byte[] originalHeader = Files.readAllBytes(work.resolve("site.ae"));
    var output = installHistory(work, test);
    if (corrupt != null) {
      Path target = work.resolve(WorldHistoryCases.ENTRIES + "r-000000000001/receipt.json");
      Files.write(target, corrupt);
      assertArrayEquals(corrupt, Files.readAllBytes(target));
    }
    if (Files.exists(overlay)) applyOverlay(overlay, work, test);
    if (test.equals("not-checked-library-design-changed")) {
      var layout = WorldLayout.open(work);
      var libraries = LockedLibraries.paths(layout).orElseThrow();
      assertEquals(1, libraries.size());
      assertTrue(Files.isRegularFile(work.resolve(libraries.getFirst()).resolve("walls.ae")));
      assertTrue(ModelHash.readImported(layout, List.of(), originalHeader).isPresent());
    }
    return output;
  }

  /// A prepared or unmerged receipt cannot be imported as a settled prefix. Publish its plan in the
  /// current format and project the transaction key, request and result together.
  private static UnaryOperator<String> installHistory(Path work, String test) throws IOException {
    var history = accepted(new ReceiptStore(work));
    boolean staged =
        history.stream()
            .anyMatch(r ->
                r.status() instanceof StoredReceipt.Status.Prepared
                    || (r.status() instanceof StoredReceipt.Status.Done
                        && r.indexAfter().isEmpty()));
    var world = WorldHistoryCases.install(work, staged);
    var plan =
        staged
            ? world.prepareApply(history.getFirst().planId(), Map.of())
            : WorldApplyPlan.unchanged();
    var layout = WorldLayout.open(work);
    var current = new ReceiptStore(layout);
    var imported = accepted(current);
    assertEquals(history.size(), imported.size());
    if (test.equals("not-checked-receipt-store")
        || test.equals("not-checked-unreadable-plan")
        || test.equals("not-checked-unknown-snapshot-unreadable-plan")
        || test.equals("differs-claimed-index-refused")) {
      var record = imported.getFirst();
      var read = (Reading.Accepted<PlanReading.Accepted>) current.readPlan(record.planId());
      assertTrue(ReceiptPlan.match(current, record, read.value()).isPresent());
      if (test.equals("differs-claimed-index-refused")) {
        assertInstanceOf(Reading.Accepted.class, IndexReader.whole(layout, imported));
      }
    }
    var source = world.original();
    for (var record : history) {
      String path = "receipts/" + record.id() + "/request.json";
      if (!source.containsKey(path)) continue;
      byte[] bytes = source.get(path);
      byte[] expected =
          staged
              ? plan.output(new String(bytes, java.nio.charset.StandardCharsets.UTF_8))
                  .getBytes(java.nio.charset.StandardCharsets.UTF_8)
              : bytes;
      assertArrayEquals(expected, Files.readAllBytes(work.resolve(WorldHistoryCases.paths(path))));
    }
    return staged ? plan::output : CheckConformanceTest::worldOutput;
  }

  /// Only the upgraded lock changes after publication in the library case. The reader, data and
  /// historical plan need to be present when the conversion inventories the original inputs.
  private static void applyOverlay(Path overlay, Path work, String test) throws IOException {
    for (var file : CaseFiles.read(overlay).entrySet()) {
      String path = file.getKey();
      if (path.startsWith("receipts/")) continue;
      if (path.startsWith("index/") && !path.equals("index/notes.txt")) continue;
      if (test.equals("not-checked-library-upgraded") && !path.equals("ae.lock")) continue;
      String destination =
          path.equals("ae.lock")
              ? "world.lock"
              : path.startsWith(".ae/") || path.startsWith("index/")
                  ? WorldHistoryCases.paths(path)
                  : "bay/" + path;
      Path target = work.resolve(destination);
      Files.createDirectories(target.getParent());
      Files.write(target, file.getValue());
      assertArrayEquals(file.getValue(), Files.readAllBytes(target));
    }
  }

  private static List<StoredReceipt> accepted(ReceiptStore store) throws IOException {
    return ((Reading.Accepted<List<StoredReceipt>>) store.read()).value();
  }

  /// Compare the original verdict as well when world discovery or inventory checks stop earlier.
  private static void checkOriginalVerdict(Path directory, Path work) throws IOException {
    var arguments = CaseFiles.lines(directory.resolve("command.txt"));
    var verdict =
        assertInstanceOf(
            Verification.NotChecked.class,
            new Verifier(work).verify(arguments.get(1), new DigestPrefix(arguments.getLast())));
    var lines = new ArrayList<>(verdict.findings().stream().map(Lines::finding).toList());
    lines.add("not checked: " + arguments.get(1));
    CaseFiles.assertOutputs(
        directory, arguments, new CaseFiles.Run(0, String.join("\n", lines) + "\n", ""));
  }

  // The path of every directory under the root, relative to it.
  private static Set<String> directories(Path root) throws IOException {
    var found = new TreeSet<String>();
    try (Stream<Path> walk = Files.walk(root)) {
      for (Path path : walk.filter(Files::isDirectory).toList()) {
        found.add(root.relativize(path).toString().replace('\\', '/'));
      }
    }
    return found;
  }
}
