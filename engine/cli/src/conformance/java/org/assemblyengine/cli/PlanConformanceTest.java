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
import org.assemblyengine.engine.WorldLayout;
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
  private static final String PLANS = ".ae-world/plans/";
  private static final String PROTECTIONS = ".ae-world/protections.json";

  @Test
  void aReplanReportsTheSnapshotItsRenderAndReviewUse(@TempDir Path site, @TempDir Path fresh)
      throws IOException {
    prepareViewSite(site);
    prepareViewSite(fresh);
    String planId =
        WorldPlanCases.expectedId(
            WorldLayout.open(site), CaseFiles.read(FIXTURES.resolve("plan-directory/views")));
    String path = PLANS + planId;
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
            List.of(
                "--json",
                "plan",
                "--assembly",
                "bay",
                "--snapshot",
                newerPrefix,
                "--registry",
                "0fd2"),
            site);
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
    var record = object(Files.readAllBytes(site.resolve(".ae-world/reviews/" + planId + ".json")));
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
    WorldPlanCases.convert(site);
    Files.copy(FIXTURES.resolve("renders/inputs/assets.zip"), site.resolve("assets.zip"));
  }

  private static Path viewSnapshot(Path site) throws IOException {
    try (var files = Files.list(site.resolve(".ae-world/snapshots"))) {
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
    return CaseFiles.run(
        List.of("plan", "--assembly", "bay", "--snapshot", snapshot, "--registry", "0fd2"), site);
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
      prepare(directory, work);
      var before = CaseFiles.read(work);
      var arguments = new java.util.ArrayList<>(CaseFiles.lines(directory.resolve("command.txt")));
      arguments.addAll(arguments.indexOf("plan") + 1, List.of("--assembly", "bay"));

      if (directory.getFileName().toString().equals("blocking-other-dimension")) {
        wrongDimension(directory, before, work, arguments);
        return;
      }
      if (directory.getFileName().toString().equals("refused-receipt-store")) {
        unsettled(before, work, arguments);
        return;
      }
      CaseFiles.terminal(directory, arguments, work, WorldPlanOutputs::project);
      assertFiles(directory, before, CaseFiles.read(work));
      assertReadsBack(directory, work);
    } finally {
      CaseFiles.delete(work);
    }
  }

  /// A world refuses a selector of another dimension before it can publish a blocking plan.
  private static void wrongDimension(
      Path directory, Map<String, byte[]> before, Path work, List<String> arguments)
      throws IOException {
    String finding = CaseFiles.lines(directory.resolve("stdout.txt")).getFirst();
    checkRefusal(work, arguments, WorldPlanOutputs.project(finding) + "\n");
    CaseFiles.assertSameFiles(before, CaseFiles.read(work));
  }

  /// Preflight sees the answered apply without its recorded index change before reading the
  /// malformed receipt. The refusal must identify the pending path and leave every byte intact.
  private static void unsettled(Map<String, byte[]> before, Path work, List<String> arguments)
      throws IOException {
    checkRefusal(
        work,
        arguments,
        "AE5003 pending at .ae-world/history/entries/r-000000000001/receipt.json: "
            + "The ownership index is invalid: apply requires ae world settle (pending).\n");
    CaseFiles.assertSameFiles(before, CaseFiles.read(work));
  }

  /// Check the original finding and the full human refusal, including its exit and streams.
  private static void checkRefusal(Path work, List<String> arguments, String original) {
    var machine = new java.util.ArrayList<>(arguments);
    machine.addFirst("--json");
    var json = CaseFiles.run(machine, work);
    assertEquals(1, json.status());
    assertEquals("", json.err());
    assertEquals(
        new CaseFiles.Run(1, TerminalAssertions.expanded(original, json.out()), ""),
        CaseFiles.run(arguments, work));
  }

  /// Preserve the original case inputs. Corrupt history is introduced after conversion, so the
  /// converter's full read cannot prevent this test from reaching the planner's partial read.
  private void prepare(Path directory, Path work) throws IOException {
    var files = new TreeMap<String, byte[]>();
    Path base = directory.resolve("base.txt");
    if (!Files.exists(base)) return;
    Path root = FIXTURES.resolve(CaseFiles.text(base).strip());
    CaseFiles.read(root).forEach((path, bytes) -> keepUnlessPlan(files, path, bytes));
    var edits = new TreeMap<String, byte[]>();
    if (Files.isDirectory(directory.resolve("site"))) {
      CaseFiles.read(directory.resolve("site"))
          .forEach((path, bytes) -> {
            if (path.endsWith(".ae") && !path.equals("site.ae")) {
              edits.put("bay/" + path, bytes);
            } else {
              files.put(path, bytes);
            }
          });
    }
    // Conversion needs the original consumers to establish solved-file bindings. Other design
    // edits belong to the case itself, including fault injectors that must run only at planning.
    if (files.keySet().stream().anyMatch(path -> path.startsWith("data/solved/"))) {
      edits.forEach((path, bytes) -> files.put(path.substring("bay/".length()), bytes));
      edits.clear();
    }
    lay(files, directory.resolve("receipts.base"), "receipts");
    lay(files, directory.resolve("index.base"), "index");
    var faults = faults(directory, files);
    faults.putAll(edits);
    for (var file : files.entrySet()) {
      Path target = work.resolve(file.getKey());
      Files.createDirectories(target.getParent());
      Files.write(target, file.getValue());
    }
    WorldPlanCases.convert(work);
    for (var file : faults.entrySet()) {
      Path target = work.resolve(file.getKey());
      Files.createDirectories(target.getParent());
      if (file.getValue() == null) Files.delete(target);
      else Files.write(target, file.getValue());
    }
    for (String lock : List.of(".fetch.lock", ".plan.lock", ".prune.lock")) {
      Files.write(work.resolve(".ae-world/snapshots").resolve(lock), new byte[0]);
    }
    Path ownership = Files.createDirectories(work.resolve(".ae-world/ownership"));
    Files.write(ownership.resolve("lock"), new byte[0]);
  }

  /// The valid predecessor of a deliberately damaged index is the same manifest with all its
  /// chunks. Preserve its proof and put back the damaged or missing chunks only after conversion.
  private Map<String, byte[]> faults(Path directory, Map<String, byte[]> files) throws IOException {
    var faults = new TreeMap<String, byte[]>();
    String name = directory.getFileName().toString();
    String original =
        switch (name) {
          case "refused-index" -> "merged";
          case "release-dimension-corrupt-nether", "release-dimension-missing-nether" ->
              "release-dimension-isolated";
          case "release-dimension-corrupt-overworld", "release-dimension-missing-overworld" ->
              "release-dimension-live";
          default -> "";
        };
    if (!original.isEmpty()) {
      var clean = CaseFiles.read(FIXTURES.resolve("index").resolve(original).resolve("index"));
      clean.forEach((path, bytes) -> {
        var damaged = files.put("index/" + path, bytes);
        if (!Arrays.equals(damaged, bytes)) faults.put(".ae-world/ownership/" + path, damaged);
      });
    }
    if (name.equals("refused-receipt-store")) {
      var clean = CaseFiles.read(FIXTURES.resolve("receipt/applied/receipts"));
      clean.forEach((path, bytes) -> {
        var damaged = files.put("receipts/" + path, bytes);
        if (!Arrays.equals(damaged, bytes))
          faults.put(".ae-world/history/entries/" + path, damaged);
      });
    }
    return faults;
  }

  // A fixture case's `receipts/` or `index/` directory, under the same name in the site.
  private void lay(Map<String, byte[]> files, Path base, String name) throws IOException {
    if (Files.exists(base)) {
      Path root = FIXTURES.resolve(CaseFiles.text(base).strip()).resolve(name);
      CaseFiles.read(root).forEach((path, bytes) -> files.put(name + "/" + path, bytes));
    }
  }

  private void keepUnlessPlan(Map<String, byte[]> files, String path, byte[] bytes) {
    if (!path.startsWith(".ae/plans/")) {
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
      expectedRest.put(".ae-world/.publish.lock", new byte[0]);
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
      String expected = WorldPlanOutputs.project(CaseFiles.text(planned).strip());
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
    String golden = CaseFiles.text(expected);
    if (name.equals("downgrades.json")) {
      golden = golden.replace("\"element\":\"", "\"element\":\"bay.");
    }
    assertEquals(golden, new String(actual, StandardCharsets.UTF_8), name);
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
    String path = WorldPlanOutputs.project(CaseFiles.text(planned).strip());
    String id = path.substring(PLANS.length());
    var layout = WorldLayout.open(site);
    Reading<PlanReading.Accepted> reading = PlanReader.read(layout, id);
    PlanReading.Accepted accepted =
        (PlanReading.Accepted)
            assertInstanceOf(Reading.Accepted.class, reading, reading::toString).value();
    assertEquals(blocking(directory), accepted.blocking(), "the read plan's blocking");
    assertEquals(
        org.assemblyengine.engine.plan.ModelHash.read(layout, accepted.dataFiles()).orElseThrow(),
        accepted.origin().model());
  }
}
