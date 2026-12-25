package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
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
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.plan.directory.PlanReader;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.reader.Reading;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;

/// Runs every case of `engine/conformance/fixtures/plan` through the `ae` command: standard output,
/// standard error, the exit status, the files left on disk, and the findings a text run prints. A
/// case starts from the site of another fixture tree that its `base.txt` names, without that site's
/// plans, with its own `site/` laid over it, and with the receipt store and the index of the
/// fixture cases its `receipts.base` and `index.base` name. It enumerates the directory, so a new
/// case is run without being listed, and it fails when the directory holds none. The bytes of the
/// plan a case writes are the business of the plan directory conformance test, but for the report
/// files of its `reports/` directory, which a case states in its own `reports/` directory, and its
/// `downgrades.json` and `floating.json`, which a case states as its own. The plan reader reads
/// back each plan a case writes, so a plan `ae plan` writes and the reader refuses fails here.
class PlanConformanceTest {
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final Path CASES = FIXTURES.resolve("plan");
  private static final String PLANS = ".ae/plans/";
  private static final String PROTECTIONS = ".ae/protections.json";

  @Test
  void aReplanReportsTheSnapshotItsRenderAndReviewUse(@TempDir Path site, @TempDir Path fresh)
      throws IOException {
    String planId = "p-baf49be0fd0ef10f";
    String path = PLANS + planId;
    prepareViewSite(site);
    prepareViewSite(fresh);
    var first = Fingerprint.of(Files.readAllBytes(viewSnapshot(site)));
    var newer = storeChangedBackground(site);
    storeChangedBackground(fresh);
    String newerPrefix = newer.digits().substring(0, 8);

    assertEquals(new CaseFiles.Run(0, "planned: " + path + "\n", ""), plan(site, "bda5"));
    byte[] manifest = Files.readAllBytes(site.resolve(path).resolve("manifest.json"));
    byte[] before = Files.readAllBytes(site.resolve(renderBefore(site, planId, "aerial")));

    assertEquals(
        new CaseFiles.Run(
            0,
            """
            Reused an existing plan. Rendering and review still use its original snapshot %s.
            planned: %s
            """
                .formatted(first, path),
            ""),
        plan(site, newerPrefix));
    var json =
        CaseFiles.run(
            List.of("--json", "plan", "--snapshot", newerPrefix, "--registry", "0fd2"), site);
    assertEquals(
        new CaseFiles.Run(
            0,
            """
            {"command":"plan","event":"started","registry":"0fd2","snapshot":"%s"}
            {"event":"finished","findings":[],"path":"%s","plan_id":"%s"}
            """
                .formatted(newerPrefix, path, planId),
            ""),
        json);
    JsonObject finished =
        object(json.out().lines().toList().getLast().getBytes(StandardCharsets.UTF_8));
    String publishedPath =
        assertInstanceOf(JsonString.class, finished.members().get("path")).value();
    byte[] retained = Files.readAllBytes(site.resolve(publishedPath).resolve("manifest.json"));
    assertArrayEquals(manifest, retained);
    JsonObject info = assertInstanceOf(JsonObject.class, object(retained).members().get("info"));
    assertEquals(new JsonString(first.text()), info.members().get("snapshot"));
    assertArrayEquals(
        before, Files.readAllBytes(site.resolve(renderBefore(site, planId, "aerial"))));

    String render = renderBefore(site, planId, "top");
    var review =
        CaseFiles.run(
            List.of("receipt", "note", planId, "--by", "reviewer", "--render", render), site);
    assertEquals(0, review.status(), review.printed());
    var record = object(Files.readAllBytes(site.resolve(".ae/reviews/" + planId + ".json")));
    assertEquals(new JsonString(first.text()), record.members().get("snapshot"));

    // A fresh publication has the same id and renders the changed background from the new snapshot.
    assertEquals(new CaseFiles.Run(0, "planned: " + path + "\n", ""), plan(fresh, newerPrefix));
    assertFalse(
        Arrays.equals(
            before, Files.readAllBytes(fresh.resolve(renderBefore(fresh, planId, "aerial")))));
  }

  private static void prepareViewSite(Path site) throws IOException {
    CaseFiles.copy(FIXTURES.resolve("plan-directory/views"), site);
    CaseFiles.delete(site.resolve(".ae/plans"));
    Files.copy(FIXTURES.resolve("renders/inputs/assets.zip"), site.resolve("assets.zip"));
  }

  private static Path viewSnapshot(Path site) throws IOException {
    try (var files = Files.list(site.resolve(".ae/snapshots"))) {
      return files
          .filter(path -> path.getFileName().toString().startsWith("bda5"))
          .findFirst()
          .orElseThrow();
    }
  }

  private static Fingerprint storeChangedBackground(Path site) throws IOException {
    Path prior = viewSnapshot(site);
    // The first 255 air cells finish the floor level. The next cell, [0,1,0], is
    // inside the aerial view and outside the floor's planned cells.
    byte[] bytes =
        Files.readString(prior)
            .replace("3,81919]", "3,255,1,1,3,81663]")
            .replace("\"tick\":1728000", "\"tick\":1728020")
            .getBytes(StandardCharsets.UTF_8);
    var digest = Fingerprint.of(bytes);
    Files.write(prior.resolveSibling(digest.digits() + ".json"), bytes);
    return digest;
  }

  private static CaseFiles.Run plan(Path site, String snapshot) {
    return CaseFiles.run(List.of("plan", "--snapshot", snapshot, "--registry", "0fd2"), site);
  }

  private static String renderBefore(Path site, String id, String view) {
    var render =
        CaseFiles.run(
            List.of("render", id, "--assets", "assets.zip", "--view", view, "--image", "before"),
            site);
    assertEquals(0, render.status(), render.printed());
    return PLANS + id + "/renders/" + view + ".before.png";
  }

  private static JsonObject object(byte[] bytes) {
    var accepted = assertInstanceOf(ReadResult.Accepted.class, CanonicalJson.read(bytes));
    return assertInstanceOf(JsonObject.class, accepted.value());
  }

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
      assertOptional(directory, expected, after, manifest, "downgrades.json");
      assertOptional(directory, expected, after, manifest, "floating.json");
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

  // The plan's file of the name, `downgrades.json` or `floating.json`, is the case's, byte for
  // byte, and the plan has none when the case has none. The manifest lists it with the fingerprint
  // of its bytes, so the plan id covers it.
  private void assertOptional(
      Path directory, String planned, Map<String, byte[]> after, String manifest, String name)
      throws IOException {
    Path expected = directory.resolve(name);
    byte[] actual = after.get(planned + "/" + name);
    if (!Files.exists(expected)) {
      assertNull(actual, "the plan has no " + name);
      assertFalse(manifest.contains("\"" + name + "\""), "the manifest lists no " + name);
      return;
    }
    assertNotNull(actual, "the plan has its " + name);
    assertEquals(CaseFiles.text(expected), new String(actual, StandardCharsets.UTF_8), name);
    String listed = "\"" + name + "\":\"" + Fingerprint.of(actual).text() + "\"";
    assertTrue(manifest.contains(listed), "the manifest lists " + name);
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
