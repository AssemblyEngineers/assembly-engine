package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.plan.directory.PlanReader;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.reader.Reading;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Runs every case of `engine/conformance/fixtures/plan` through the `ae` command: standard output,
/// standard error, the exit status, the files left on disk, and the findings a text run prints. A
/// case starts from the site of another fixture tree that its `base.txt` names, without that site's
/// plans, with its own `site/` laid over it, and with the receipt store and the index of the
/// fixture cases its `receipts.base` and `index.base` name. It enumerates the directory, so a new
/// case is run without being listed, and it fails when the directory holds none. The bytes of the
/// plan a case writes are the business of the plan directory conformance test, but for the report
/// files of its `reports/` directory, which a case states in its own `reports/` directory, and its
/// `downgrades.json`, which a case states as its own `downgrades.json`. The plan reader reads back
/// each plan a case writes, so a plan `ae plan` writes and the reader refuses fails here.
class PlanConformanceTest {
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final Path CASES = FIXTURES.resolve("plan");
  private static final String PLANS = ".ae/plans/";
  private static final String PROTECTIONS = ".ae/protections.json";

  @TestFactory
  Stream<DynamicTest> everyCase() throws IOException {
    List<Path> cases;
    try (Stream<Path> entries = Files.list(CASES)) {
      cases = entries.filter(Files::isDirectory).sorted().toList();
    }

    assertFalse(cases.isEmpty(), "the plan fixtures hold no case");
    return cases.stream()
        .map(directory -> dynamicTest(directory.getFileName().toString(), () -> run(directory)));
  }

  private void run(Path directory) throws IOException {
    Path work = Files.createTempDirectory("plan-command-case");
    try {
      Map<String, byte[]> before = before(directory);
      for (Map.Entry<String, byte[]> file : before.entrySet()) {
        Path target = work.resolve(file.getKey());
        Files.createDirectories(target.getParent());
        Files.write(target, file.getValue());
      }
      List<String> arguments = CaseFiles.lines(directory.resolve("command.txt"));

      CaseFiles.Run run = CaseFiles.run(arguments, work);

      CaseFiles.assertOutputs(directory, arguments, run);
      assertFiles(directory, before, CaseFiles.read(work));
      assertReadsBack(directory, work);
    } finally {
      CaseFiles.delete(work);
    }
  }

  // The files the run starts with: the base site without its plans, then the case's own files, then
  // the receipt store of its `receipts.base` and the index of its `index.base`. A plan reads both
  // and changes neither, so they are among the files the run must leave as they were. A site with a
  // snapshot store holds the store's lock files, so the lock the plan takes creates no file.
  private Map<String, byte[]> before(Path directory) throws IOException {
    var files = new TreeMap<String, byte[]>();
    Path base = directory.resolve("base.txt");
    if (Files.exists(base)) {
      Path root = FIXTURES.resolve(CaseFiles.text(base).strip());
      CaseFiles.read(root).forEach((path, bytes) -> keepUnlessPlan(files, path, bytes));
    }
    if (Files.isDirectory(directory.resolve("site"))) {
      files.putAll(CaseFiles.read(directory.resolve("site")));
    }
    lay(files, directory.resolve("receipts.base"), "receipts");
    lay(files, directory.resolve("index.base"), "index");
    CaseFiles.storeLocks(files);
    return files;
  }

  // A fixture case's `receipts/` or `index/` directory, under the same name in the site.
  private void lay(Map<String, byte[]> files, Path base, String name) throws IOException {
    if (Files.exists(base)) {
      Path root = FIXTURES.resolve(CaseFiles.text(base).strip()).resolve(name);
      CaseFiles.read(root).forEach((path, bytes) -> files.put(name + "/" + path, bytes));
    }
  }

  private void keepUnlessPlan(Map<String, byte[]> files, String path, byte[] bytes) {
    if (!path.startsWith(PLANS)) {
      files.put(path, bytes);
    }
  }

  // A publication leaves the protections file, the empty lock and the plan directory it names.
  // A case whose run writes other protections gives their bytes as `protections.json`.
  private void assertFiles(Path directory, Map<String, byte[]> before, Map<String, byte[]> after)
      throws IOException {
    Map<String, byte[]> rest = new TreeMap<>(after);
    rest.keySet().removeIf(path -> path.startsWith(PLANS));
    Map<String, byte[]> expectedRest = new TreeMap<>(before);
    Path planned = directory.resolve("planned.txt");
    if (Files.exists(planned)) {
      expectedRest.put(CaseFiles.PUBLICATION_LOCK, new byte[0]);
    }
    Path protections = directory.resolve("protections.json");
    if (Files.exists(protections)) {
      expectedRest.put(PROTECTIONS, Files.readAllBytes(protections));
    }
    CaseFiles.assertSameFiles(expectedRest, rest);

    List<String> plans =
        after.keySet().stream()
            .filter(path -> path.startsWith(PLANS))
            .map(path -> path.substring(0, path.indexOf('/', PLANS.length())))
            .distinct()
            .toList();
    if (Files.exists(planned)) {
      String expected = CaseFiles.text(planned).strip();
      assertEquals(List.of(expected), plans, "plan directories");
      assertTrue(after.containsKey(expected + "/manifest.json"), "the plan has its manifest");
      String manifest = new String(after.get(expected + "/manifest.json"), StandardCharsets.UTF_8);
      assertTrue(manifest.contains("\"blocking\":" + blocking(directory)), "blocking");
      assertReports(directory, expected, after, manifest);
      assertDowngrades(directory, expected, after, manifest);
    } else {
      assertEquals(List.of(), plans, "plan directories");
    }
  }

  // The files of the plan's `reports/` directory are the files of the case's `reports/`, byte for
  // byte, and none when the case has no such directory. The manifest lists each with the
  // fingerprint of its bytes, so the plan id covers it.
  private void assertReports(
      Path directory, String planned, Map<String, byte[]> after, String manifest)
      throws IOException {
    String prefix = planned + "/reports/";
    var actual = new TreeMap<String, byte[]>();
    after.forEach((path, bytes) -> {
      if (path.startsWith(prefix)) {
        actual.put(path.substring(prefix.length()), bytes);
      }
    });
    Path reports = directory.resolve("reports");
    CaseFiles.assertSameFiles(
        Files.isDirectory(reports) ? CaseFiles.read(reports) : Map.of(), actual);
    for (Map.Entry<String, byte[]> file : actual.entrySet()) {
      String listed =
          "\"reports/" + file.getKey() + "\":\"" + Fingerprint.of(file.getValue()).text();
      assertTrue(manifest.contains(listed + "\""), "the manifest lists " + file.getKey());
    }
  }

  // Whether the case's plan blocks: what its `blocking.txt` says, for a case whose findings
  // include a downgraded one or a warning, and otherwise exactly when the run printed findings.
  private boolean blocking(Path directory) throws IOException {
    Path stated = directory.resolve("blocking.txt");
    if (Files.exists(stated)) {
      return Boolean.parseBoolean(CaseFiles.text(stated).strip());
    }
    Path findings = directory.resolve("findings.txt");
    return Files.exists(findings) && !CaseFiles.lines(findings).isEmpty();
  }

  // The plan's `downgrades.json` is the case's, byte for byte, and the plan has none when the case
  // has none. The manifest lists it with the fingerprint of its bytes, so the plan id covers each
  // reason.
  private void assertDowngrades(
      Path directory, String planned, Map<String, byte[]> after, String manifest)
      throws IOException {
    Path expected = directory.resolve("downgrades.json");
    byte[] actual = after.get(planned + "/downgrades.json");
    if (!Files.exists(expected)) {
      assertNull(actual, "the plan has no downgrades.json");
      assertFalse(
          manifest.contains("\"downgrades.json\""), "the manifest lists no downgrades.json");
      return;
    }
    assertNotNull(actual, "the plan has its downgrades.json");
    assertEquals(
        CaseFiles.text(expected), new String(actual, StandardCharsets.UTF_8), "downgrades.json");
    String listed = "\"downgrades.json\":\"" + Fingerprint.of(actual).text() + "\"";
    assertTrue(manifest.contains(listed), "the manifest lists downgrades.json");
  }

  // The plan reader accepts the plan the run wrote, with the blocking the case states, so what
  // `ae plan` writes is what apply, check and rollback read.
  private void assertReadsBack(Path directory, Path site) throws IOException {
    Path planned = directory.resolve("planned.txt");
    if (!Files.exists(planned)) {
      return;
    }
    String path = CaseFiles.text(planned).strip();
    String id = path.substring(PLANS.length());
    Reading<PlanReading.Accepted> reading = PlanReader.read(site, id);
    PlanReading.Accepted accepted =
        (PlanReading.Accepted)
            assertInstanceOf(Reading.Accepted.class, reading, reading::toString).value();
    assertEquals(blocking(directory), accepted.blocking(), "the read plan's blocking");
  }
}
