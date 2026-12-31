package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.editor.EditorResult;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// Runs the standalone solve cases through a real compile and authoring worker.
class SolveAdmissionConformanceTest {
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final String SNAPSHOT =
      "4c3c582c31ddd8eeb58d32e26e09d9151478c98a83e5f7f1b69e8be1dac251ae";
  private static final String REGISTRY =
      "505d56eea4246a5ab8b6fb623310d59831a0f8549a4e77ba69b3b663aab5e977";
  private static final String COMPONENT = "fixture.solveadmission";
  private static final Path VANILLA = Path.of("..", "packs", "vanilla-1.20.1");

  /// The site of the physical states: a stone floor, a stone on a stone at [5, 1, 5], a column of
  /// two at [1, 1, 1], sand on a stone at [2, 1, 7], and a lantern on the floor at [8, 1, 2].
  private static final String PHYSICAL_WORLD =
      "{\"box\":{\"count_x\":1,\"count_z\":1,\"cx\":0,\"cz\":0},\"chunks\":[{\"chunk\":[0,0],"
          + "\"palette\":[{\"block\":\"minecraft:stone\",\"properties\":{}},"
          + "{\"block\":\"minecraft:air\",\"properties\":{}},"
          + "{\"block\":\"minecraft:lantern\","
          + "\"properties\":{\"hanging\":\"false\",\"waterlogged\":\"false\"}},"
          + "{\"block\":\"minecraft:sand\",\"properties\":{}}],"
          + "\"runs\":[0,256,1,17,0,1,1,22,2,1,1,44,0,1,1,28,0,1,1,158,0,1,1,67,0,1,1,28,3,1,"
          + "1,3469],\"status\":\"ok\"}],"
          + "\"dimension\":\"minecraft:overworld\",\"height\":16,\"min_y\":0,\"tick\":1200}";

  private static final int KEEP_EMPTY = -1;
  private static final ObjectMapper JSON = new ObjectMapper();
  @TempDir Path temp;

  @Test
  void orphanFilesOfABuiltElementRefuseBeforeTheStandingBlocksGuard() throws Exception {
    var site = temp.resolve("built");
    var stored = install(site, "item:deleted:-");
    var first = Files.writeString(site.resolve("bay/data/solved/item.one"), "first");
    var second = Files.writeString(site.resolve("bay/data/solved/item.two"), "second");
    var store = Files.createDirectories(site.resolve("bay/data/stores/fixture.takeout/item"));
    var saved = Files.writeString(store.resolve("original"), "private");
    var plans = published(site);
    var plan = new BuilderSite(site, stored.registry()).plan(stored.snapshot());
    var solve =
        SolveGuardConformanceTest.solve(site, "item", "--component", COMPONENT, "--solver", "route")
            .getLast();
    for (var refusal : List.of(plan, solve)) {
      assertEquals("refused", refusal.path("event").asString(), refusal::toString);
      var findings = refusal.path("findings");
      assertEquals(2, findings.size());
      for (var finding : findings) {
        assertEquals("AE2342", finding.path("code").asString());
        String message = finding.path("message").asString();
        assertTrue(
            message.startsWith("Nothing declares the solved file bay/data/solved/item."), message);
        assertTrue(
            message.endsWith(
                "If its element may already be built, put the declaration back before you delete anything."),
            message);
      }
    }
    assertEquals(plans, published(site));
    assertTrue(Files.notExists(site.resolve(".ae-world/jobs")));
    assertEquals("first", Files.readString(first));
    assertEquals("second", Files.readString(second));
    assertEquals("private", Files.readString(saved));

    Files.delete(first);
    Files.delete(second);
    assertPlan(site, stored, "blocked:0", "AE5009:blocks_stand:item");
  }

  @Test
  void aGuardedReviewAllowsMissingSupportButRefusesAnUnlistedBlock() throws IOException {
    var site = temp.resolve("guarded-plan");
    install(site, "eave:overhangs:-");
    var cover = LinkSite.install(site, "test.cover", "");
    var line = LinkSite.install(site, "test.line", "\"test.cover\"");
    var lock = site.resolve("world.lock");
    Files.writeString(
        lock,
        Files.readString(lock)
            .replace(
                "},\"libraries\":",
                ",\"test.cover\":\""
                    + cover.text()
                    + "\",\"test.line\":\""
                    + line.text()
                    + "\"},\"libraries\":"));
    var design = site.resolve("world.ae");
    Files.writeString(
        design,
        Files.readString(design)
            .replace(
                "\"fixture.solveadmission\"",
                "\"fixture.solveadmission\", \"test.line\", \"test.cover\""));
    Files.writeString(site.resolve("bay/lines.ae"), "line alpha { mode = inspect }\n");
    var compiled =
        WorldSolverFixture.jobs(site).engine().compileForEditor(LinkSite.inputs(site), Map.of());
    assertTrue(
        compiled.blocking().findings().stream()
            .anyMatch(finding -> finding.code() == Code.PHYSICAL_SUPPORT));
    var result =
        SolveGuardConformanceTest.solve(
                site, "alpha", "--component", "test.line", "--solver", "line")
            .getLast()
            .path("result");
    SolveGuardConformanceTest.guard(result);
    var offers = List.of(result);
    var open = JSON.createObjectNode();
    SolveGuardConformanceTest.check(site, offers, open, true);
    Files.writeString(site.resolve("bay/routes.ae"), design(site, "odd", State.UNLISTED, "-"));
    var refused = SolveGuardConformanceTest.check(site, offers, open, false);
    assertEquals(
        "The cells of bay.odd cannot be planned: unlisted_block.",
        refused.path("reason").asString());
  }

  @TestFactory
  Stream<DynamicTest> decisions() throws IOException {
    List<String> cases = Files.readAllLines(FIXTURES.resolve("solve-admission/cases.txt"));
    assertFalse(cases.isEmpty(), "solve admission has no cases");
    var refusals = new LinkedHashMap<String, String[]>();
    for (String line : Files.readAllLines(FIXTURES.resolve("solve-admission/refusals.txt"))) {
      String[] row = line.split("\\|", KEEP_EMPTY);
      refusals.put(row[0], row);
    }
    assertFalse(refusals.isEmpty(), "mixed refusals have no golden events");

    return cases.stream()
        .map(line -> {
          String[] row = line.split("\\|", KEEP_EMPTY);
          return dynamicTest(row[0], () -> check(row, refusals));
        });
  }

  /// Runs `ae solve --stale` on the sites of the cases that both commands admit.
  @TestFactory
  Stream<DynamicTest> staleRuns() throws IOException {
    var cases = new LinkedHashMap<String, String[]>();
    for (String line : Files.readAllLines(FIXTURES.resolve("solve-admission/cases.txt"))) {
      String[] row = line.split("\\|", KEEP_EMPTY);
      cases.put(row[0], row);
    }
    List<String> runs = Files.readAllLines(FIXTURES.resolve("solve-admission/stale.txt"));
    assertFalse(runs.isEmpty(), "no case runs the stale command");

    return runs.stream()
        .map(line -> {
          String[] run = line.split("\\|", KEEP_EMPTY);
          return dynamicTest(run[0], () -> checkStale(cases.get(run[0]), run[1]));
        });
  }

  private void checkStale(String[] row, String jobs) throws Exception {
    Path site = Files.createDirectory(temp.resolve("stale-" + row[0]));
    install(site, row[3]);

    var run = StaleRun.run(site, Rendering.JSON, StaleRun.Interruption.NONE);

    assertEquals("", run.err());
    assertEquals(ExitCode.FINISHED, run.exit(), run.out());
    var started = new ArrayList<String>();
    for (String line : run.out().lines().toList()) {
      JsonNode event = JSON.readTree(line);
      if (event.path("event").asString().equals("job")) {
        started.add(SolveStaleConformanceTest.local(event.path("element").asString()));
      }
    }
    assertEquals(List.of(jobs.split(",", KEEP_EMPTY)), started, run.out());
  }

  /// The finished rule alone would allow a solve. The ordinary one still refuses the entire run.
  @Test
  void anOrdinaryFailureStillRefusesTheStaleRunBesideAFinishedRule() throws Exception {
    var row =
        Files.readAllLines(FIXTURES.resolve("solve-admission/cases.txt")).stream()
            .filter(line -> line.startsWith("finished-and-ordinary|"))
            .findFirst()
            .orElseThrow()
            .split("\\|", KEEP_EMPTY);
    Path site = Files.createDirectory(temp.resolve("stale-" + row[0]));
    install(site, row[3]);
    var run = StaleRun.run(site, Rendering.JSON, StaleRun.Interruption.NONE);
    assertEquals(ExitCode.REFUSED, run.exit(), run.out());
    var events = run.out().lines().toList();
    assertEquals(2, events.size(), run.out());
    var refusal = JSON.readTree(events.getLast());
    assertEquals("refused", refusal.path("event").asString());
    assertEquals(
        List.of("AE4361", "AE4360", "AE3005"),
        judged(refusal).map(finding -> finding.path("code").asString()).toList());
    assertFalse(Files.exists(site.resolve(".ae-world/jobs")));
  }

  @Test
  void aStaleTargetIsSolvedBesideAnUnrelatedStaleElement() throws Exception {
    check(
        new String[] {
          "related-and-unrelated-stale", "", "road", "road:stale:-;grade:stale:-", "start"
        },
        Map.of());
  }

  /// Neither a component that the design builds in the air nor a block that it cuts loose from
  /// under somebody refuses a solve, whether or not a downgrade block says the block is meant to
  /// float.
  @Test
  void aFloatingBuildAndACutBlockBothStartASolve() throws Exception {
    String built =
        "cells float { box = { min = [1, 5, 1] max = [2, 5, 2] } block = \"minecraft:stone\" }\n";
    String cut =
        "cells cut { box = { min = [5, 1, 5] max = [5, 1, 5] } block = \"minecraft:air\" }\n";
    String downgraded =
        cut + "downgrade cut { code = \"AE4090\" reason = \"The block is meant to hang.\" }\n";

    Solved floating = solveBeside("floating", built);
    assertEquals(ExitCode.FINISHED, floating.exit(), floating.output());
    assertEquals(1, floating.starts());

    Solved loose = solveBeside("cut", cut);
    assertEquals(ExitCode.FINISHED, loose.exit(), loose.output());
    assertEquals(1, loose.starts());

    Solved allowed = solveBeside("downgraded", downgraded);
    assertEquals(ExitCode.FINISHED, allowed.exit(), allowed.output());
    assertEquals(1, allowed.starts());
  }

  /// How a solve ended: its exit, the workers it started and the events it printed.
  private record Solved(ExitCode exit, int starts, String output) {}

  /// Solves a current element of a site that also holds the design, over a world with two dirt
  /// blocks stacked on the sand of its lowest layer.
  private Solved solveBeside(String name, String design) throws Exception {
    Path site = Files.createDirectory(temp.resolve(name));
    install(site, "road:fresh:-");
    Files.writeString(site.resolve("bay/air.ae"), design);
    // Sand fills the lowest layer of chunk [0, 0]; dirt stands on it at [5, 1, 5] and [5, 2, 5].
    String world =
        "{\"box\":{\"count_x\":1,\"count_z\":1,\"cx\":0,\"cz\":0},\"chunks\":[{\"chunk\":[0,0],"
            + "\"palette\":[{\"block\":\"minecraft:sand\",\"properties\":{}},"
            + "{\"block\":\"minecraft:air\",\"properties\":{}},"
            + "{\"block\":\"minecraft:dirt\",\"properties\":{}}],"
            + "\"runs\":[0,256,1,85,2,1,1,255,2,1,1,3498],\"status\":\"ok\"}],"
            + "\"dimension\":\"minecraft:overworld\",\"height\":16,\"min_y\":0,\"tick\":1200}";
    String digest = Fingerprint.of(world.getBytes(StandardCharsets.UTF_8)).digits();
    Files.writeString(site.resolve(".ae-world/snapshots/" + digest + ".json"), world);

    var started = new AtomicInteger();
    var command =
        new SolveCommand((root, selected) -> {
          started.incrementAndGet();
          return new ChildLauncher(root, selected).startStandalone();
        });
    command.assembly = "bay";
    command.element = "road";
    command.component = COMPONENT;
    command.solver = "route";
    command.snapshot = new DigestPrefix(digest);
    command.registry = new DigestPrefix(REGISTRY);

    var out = new ByteArrayOutputStream();
    var events =
        new EventSink(
            Rendering.JSON,
            InputStream.nullInputStream(),
            new PrintStream(out),
            new PrintStream(new ByteArrayOutputStream()));
    ExitCode result = command.run(site, events);

    return new Solved(result, started.get(), out.toString(StandardCharsets.UTF_8));
  }

  /// Captures the original findings, then checks admission, worker start and output.
  private void check(String[] row, Map<String, String[]> refusals) throws Exception {
    Path site = Files.createDirectory(temp.resolve(row[0]));
    Stored stored = install(site, row[3]);
    if (row.length > 5) assertPlan(site, stored, row[5], row[6]);
    DigestPrefix snapshot = new DigestPrefix(stored.snapshot());
    DigestPrefix registry = new DigestPrefix(stored.registry());
    var inputs = new EditorInputs(Optional.of(snapshot), Optional.of(registry));
    var compiled = StaleRun.compile(site, inputs).result().findings();
    // Some cases are about a warning, which the findings kept below leave out.
    String warned =
        row[0].startsWith("shared")
            ? "AE4175:shared_stretch:"
            : row[0].startsWith("taken") ? "AE3006:taken_from_solved:" : "";
    if (!warned.isEmpty()) {
      assertEquals(
          List.of(warned + "east", warned + "west"),
          compiled.stream()
              .filter(diagnostic -> diagnostic.standing() == Finding.Standing.WARNING)
              .map(diagnostic -> key(diagnostic.finding()))
              .toList());
    }
    List<Finding> before =
        compiled.stream()
            .filter(diagnostic -> diagnostic.standing() != Finding.Standing.WARNING)
            .map(EditorResult.Diagnostic::finding)
            .toList();

    var started = new AtomicInteger();
    var command =
        new SolveCommand((root, selected) -> {
          started.incrementAndGet();
          return new ChildLauncher(root, selected).startStandalone();
        });
    command.assembly = "bay";
    command.element = row[2];
    command.component = COMPONENT;
    command.solver = "route";
    command.snapshot = snapshot;
    command.registry = registry;

    var out = new ByteArrayOutputStream();
    var err = new ByteArrayOutputStream();
    var events =
        new EventSink(
            Rendering.JSON,
            InputStream.nullInputStream(),
            new PrintStream(out),
            new PrintStream(err));
    ExitCode result = command.run(site, events);
    assertEquals("", err.toString(StandardCharsets.UTF_8));
    String output = out.toString(StandardCharsets.UTF_8);
    if (row[4].equals("start")) {
      assertAdmission(site, row, before, result, started.get(), output);
    } else {
      assertRefusal(site, row[4], before, result, started.get(), output);
      if (refusals.containsKey(row[0])) {
        assertMixedRefusal(site, refusals.get(row[0]), started.get(), output);
      }
    }
  }

  /// Checks the independently pinned terminal event and process effects of a mixed refusal.
  private static void assertMixedRefusal(Path site, String[] golden, int starts, String output) {
    assertEquals(Integer.parseInt(golden[1]), starts);
    assertEquals(golden[2], Files.exists(site.resolve(".ae-world/jobs")) ? "present" : "absent");
    List<String> events = output.lines().toList();
    assertEquals(2, events.size(), output);
    var expected = JSON.readTree(golden[3]);
    for (var finding : expected.path("findings")) {
      var row = (tools.jackson.databind.node.ObjectNode) finding;
      String name = row.path("name").asString();
      row.put("name", "bay." + name);
      row.put("path", "bay/" + row.path("path").asString());
      row.put(
          "message",
          row.path("message")
              .asString()
              .replace(name + " cannot be lowered", "bay." + name + " cannot be lowered")
              .replace("for " + name, "for bay." + name));
    }
    assertEquals(
        expected, JSON.readTree(TerminalAssertions.legacy(output).lines().toList().getLast()));
  }

  /// Plans the case to distinguish a successful re-solve from a plan safe to apply, and compares
  /// what planning did with the case's disposition: the reason of a refusal that publishes no plan,
  /// or `blocked` or `clear` with the number of cell files of a published plan.
  private static void assertPlan(Path site, Stored stored, String disposition, String findings)
      throws Exception {
    List<String> before = published(site);
    var run =
        CaseFiles.run(
            List.of(
                "--json",
                "plan",
                "--assembly",
                "bay",
                "--snapshot",
                stored.snapshot(),
                "--registry",
                stored.registry()),
            site);
    assertEquals("", run.err());
    var terminal = JSON.readTree(run.out().lines().toList().getLast());
    var keys =
        judged(terminal)
            .map(finding ->
                finding.path("code").asString()
                    + ":"
                    + finding.path("cause").asString()
                    + ":"
                    + local(finding.path("name").asString()))
            .toList();
    assertEquals(List.of(findings.split(",", KEEP_EMPTY)), keys);
    assertEquals(disposition, disposition(site, run.status(), terminal), run.out());
    if (disposition.equals("needs_solve")) {
      assertEquals(before, published(site), "a refused plan was published");
    }
  }

  /// The plan directories of the site, of which a site with a deleted element has one already.
  private static List<String> published(Path site) throws IOException {
    Path plans = site.resolve(".ae-world/plans");
    if (!Files.isDirectory(plans)) return List.of();
    try (var listed = Files.list(plans)) {
      return listed.map(path -> path.getFileName().toString()).sorted().toList();
    }
  }

  /// The findings of a plan without the warning a plan that writes anything gives of an element
  /// that sets no cell, which no case is about.
  private static Stream<JsonNode> judged(JsonNode terminal) {
    return terminal
        .path("findings")
        .valueStream()
        .filter(finding -> !finding.path("code").asString().equals("AE5007"));
  }

  /// What planning did: a refusal's reason, after checking it exited 1, published nothing and gave
  /// `pending` standing to each finding that waits for a solve, or the published plan's blocking
  /// state and cell file count.
  private static String disposition(Path site, int status, JsonNode terminal) throws IOException {
    if (terminal.path("event").asString().equals("refused")) {
      assertEquals(ExitCode.REFUSED.status(), status);
      // A stale root and what waits on it wait for the solve. What judges the planned world does
      // not.
      judged(terminal)
          .forEach(finding ->
              assertEquals(
                  finding.path("code").asString().startsWith("AE3") ? "pending" : "",
                  finding.path("standing").asString()));
      return terminal.path("reason").asString();
    }

    assertEquals("finished", terminal.path("event").asString());
    Path published = site.resolve(terminal.path("path").asString());
    var manifest = JSON.readTree(Files.readString(published.resolve("manifest.json")));
    long cells;
    try (var paths = Files.walk(published)) {
      cells =
          paths
              .filter(
                  path -> path.startsWith(published.resolve("cells")) && Files.isRegularFile(path))
              .count();
    }
    return (manifest.path("blocking").asBoolean() ? "blocked:" : "clear:") + cells;
  }

  /// Requires a real worker result and confirms the case exercised its original blocker.
  private static void assertAdmission(
      Path site, String[] row, List<Finding> before, ExitCode exit, int starts, String output)
      throws IOException {
    assertEquals(ExitCode.FINISHED, exit, output);
    assertEquals(1, starts);
    assertEquals(row[0].equals("clean"), before.isEmpty(), before.toString());
    if (row.length > 5) {
      assertEquals(
          List.of(row[6].split(",", KEEP_EMPTY)),
          before.stream().map(SolveAdmissionConformanceTest::key).toList());
    }
    assertTrue(output.contains("\"event\":\"finished\""), output);
    var result = JSON.readTree(output.lines().toList().getLast()).path("result");
    assertTrue(OfferEnvelope.Transport.STANDALONE.accepts(result), result::toString);
    var review = StaleAcceptance.WorldReview.read(site, List.of(WorldSolverFixture.offer(result)));
    if (row[0].equals("target-declared")) {
      review.commit();
      var after =
          WorldSolverFixture.jobs(site).engine().compileForEditor(StaleRun.inputs(site), Map.of());
      assertEquals(before, after.blocking().findings());
      assertEquals(
          EditorResult.SolveState.STALE,
          SolveChanges.element(after, "bay." + row[2]).solved().get("answer"));
    }

    Path jobs = site.resolve(".ae-world/jobs");
    String job = Files.readString(jobs.resolve("serve-1")).strip();
    byte[] proposed = Files.readAllBytes(jobs.resolve(job).resolve("solution"));
    if (row[0].equals("target-envelope")) {
      var operation =
          JSON.readTree(output.lines().toList().getLast())
              .path("result")
              .path("edit")
              .path("documentChanges")
              .path(0);
      assertEquals("solvedFile", operation.path("kind").asString());
      assertEquals(
          Fingerprint.of(envelope(8)).text(), operation.path("previousFingerprint").asString());
      assertEquals(
          Fingerprint.of(proposed).text(), operation.path("solutionFingerprint").asString());
      assertArrayEquals(
          written(9), proposed, "the worker reads old data and replaces its stale context");
      assertArrayEquals(
          envelope(8),
          org.assemblyengine.engine.language.TestSites.reservedBytes(
              site.resolve("bay"), site.resolve("bay/data/solved/grade.answer")),
          "solve does not apply the proposal");
    }
  }

  /// Requires the original complete report without starting the worker or allocating a job.
  private static void assertRefusal(
      Path site, String expected, List<Finding> before, ExitCode exit, int starts, String output) {
    assertEquals(ExitCode.REFUSED, exit, output);
    assertEquals(0, starts);
    assertEquals(
        List.of(expected.split(",")),
        before.stream().map(SolveAdmissionConformanceTest::key).toList());
    String terminal =
        new String(
            CanonicalJson.write(EventJson.of(new Event.SolveRefused(before, Optional.empty()))),
            StandardCharsets.UTF_8);
    assertEquals(terminal, TerminalAssertions.legacy(output).lines().toList().getLast());
    assertTrue(Files.notExists(site.resolve(".ae-world/jobs")));
  }

  private static String key(Finding finding) {
    return finding.code().text()
        + ":"
        + finding.cause().text()
        + ":"
        + local(((Finding.Named) finding).name());
  }

  private static String local(String name) {
    return name.startsWith("bay.") ? SolveStaleConformanceTest.local(name) : name;
  }

  /// The digests of the stored snapshot and registry dump of a case's site.
  private record Stored(String snapshot, String registry) {}

  /// Installs the component, its stored inputs and one saved design for a case.
  private static Stored install(Path site, String elements) throws IOException {
    boolean physical =
        Stream.of(elements.split(";", KEEP_EMPTY))
            .anyMatch(text -> State.of(text.split(":", KEEP_EMPTY)[1]).physical());
    List<String> deleted =
        Stream.of(elements.split(";", KEEP_EMPTY))
            .map(text -> text.split(":", KEEP_EMPTY))
            .filter(element -> State.of(element[1]) == State.DELETED)
            .map(element -> element[0])
            .toList();
    installComponent(site, physical, !deleted.isEmpty());
    Path stored = Files.createDirectories(site.resolve(".ae-world/snapshots"));
    String snapshot = SNAPSHOT;
    if (physical) {
      snapshot = Fingerprint.of(PHYSICAL_WORLD.getBytes(StandardCharsets.UTF_8)).digits();
      Files.writeString(stored.resolve(snapshot + ".json"), PHYSICAL_WORLD);
    } else {
      Files.copy(
          FIXTURES.resolve("tiled-snapshots/pool/snapshots/" + SNAPSHOT + ".json"),
          stored.resolve(SNAPSHOT + ".json"));
    }
    Path dump =
        physical
            ? VANILLA.resolve("registry-1.20.1.json")
            : FIXTURES.resolve(
                "snapshot-store/registry-vanilla-physics/.ae/registry/" + REGISTRY + ".json");
    String registry = Fingerprint.of(Files.readAllBytes(dump)).digits();
    Path registries = Files.createDirectories(site.resolve(".ae-world/registry"));
    Files.copy(dump, registries.resolve(registry + ".json"));
    String uses =
        deleted.isEmpty()
            ? "\"fixture.solveadmission\""
            : "\"fixture.solveadmission\", \"fixture.takeout\"";
    Files.createDirectories(site.resolve("bay"));
    Files.writeString(
        site.resolve("world.ae"), "world town { language = 1 format = 2 uses = [" + uses + "] }\n");
    Files.writeString(
        site.resolve("bay/assembly.ae"),
        "assembly bay { dimension = \"minecraft:overworld\" bounds = { min = [0, 0, 0] max = [9, 9, 9] } }\n");
    Files.writeString(
        site.resolve(".ae-world/format.json"), "{\"features\":[],\"format\":2,\"world\":\"town\"}");
    for (String name : deleted) {
      buildThenDelete(site, new Stored(snapshot, registry), name);
    }

    Files.createDirectories(site.resolve("bay/data/solved"));
    var source = new StringBuilder();
    for (String text : Stream.of(elements.split(";", KEEP_EMPTY)).sorted().toList()) {
      String[] element = text.split(":", KEEP_EMPTY);
      source.append(design(site, element[0], State.of(element[1]), element[2]));
    }
    Files.writeString(site.resolve("bay/routes.ae"), source);
    return new Stored(snapshot, registry);
  }

  /// Applies a span under the name and takes it out of the design again, which leaves the site with
  /// the record of blocks that no element of the design sets.
  private static void buildThenDelete(Path site, Stored stored, String name) throws IOException {
    Path design = site.resolve("bay/design.ae");
    Files.writeString(design, "span " + name + " { box = { min = [6, 1, 6] max = [7, 1, 6] } }\n");
    new BuilderSite(site.toRealPath(), stored.registry()).build(stored.snapshot());
    Files.delete(design);
  }

  /// Makes one saved extension block and any frozen data it names, or nothing for a deleted
  /// element.
  private static String design(Path site, String name, State state, String inputs)
      throws IOException {
    if (state == State.DELETED) return "";
    var source = new StringBuilder(state.kind).append(' ').append(name);
    source.append(" { mode = ").append(state.mode);
    if (state.envelope) {
      String file = name + ".answer";
      byte[] bytes =
          switch (state) {
            case INVALID -> new byte[] {0};
            case STALE -> envelope(8);
            case DECLARED, DECLARED_PREFIX, LEGACY, PREFIX, WRONG_NAME -> envelope(9);
            case FRESH,
                DECLARED_NOSOLUTION,
                LEGACY_NOSOLUTION,
                REFUSED,
                ABSENT_READ,
                HANGS,
                HANGS_NOWHERE,
                BRIDGE,
                CUT,
                DELETED,
                CUTS_LOOSE,
                DROPS,
                DECAYS,
                UNDERMINES,
                STRANDS,
                GAPES,
                OVERHANGS,
                UNLISTED,
                EDGED,
                FINISHED,
                RULED ->
                throw new AssertionError("state has no saved envelope: " + state);
          };
      Files.write(site.resolve("bay/data/solved").resolve(file), bytes);
      WorldSolverFixture.bind(site, name, "answer");
    }

    if (!inputs.equals("-")) {
      var named = List.of(inputs.split(",", KEEP_EMPTY));
      var digest =
          named.stream()
              .filter(input -> input.startsWith("+"))
              .map(input -> input.substring(1))
              .toList();
      var labels =
          named.stream()
              .filter(input -> input.startsWith("~"))
              .map(input -> input.substring(1))
              .toList();
      var plain =
          named.stream().filter(input -> !input.startsWith("+") && !input.startsWith("~")).toList();
      for (String label : labels) source.append(" label = ").append(label);
      if (!digest.isEmpty()) source.append(" digest = ").append(names(digest));
      if (!plain.isEmpty()) source.append(" input = ").append(plain.getFirst());
      if (plain.size() > 1)
        source.append(" inputs = ").append(names(plain.subList(1, plain.size())));
    }
    return source.append(" }\n").toString();
  }

  private static String names(List<String> names) {
    return "[" + String.join(", ", names) + "]";
  }

  /// Framing is real; two saved files differ only by the saved bounds. Their contexts list the
  /// protections, as every context once did.
  private static byte[] envelope(int maxX) {
    return envelope(maxX, ",\"protections\":[]");
  }

  /// What the worker writes, whose solver never asks for the protections.
  private static byte[] written(int maxX) {
    return envelope(maxX, "");
  }

  private static byte[] envelope(int maxX, String protections) {
    String context =
        "{\"bounds\":[[0,0,0],["
            + maxX
            + ",9,9]],\"groups\":[],\"member\":\"answer\""
            + protections
            + "}";
    return Engine.solvedEnvelope(context.getBytes(StandardCharsets.UTF_8), new byte[] {42});
  }

  /// Installs the isolated engine and authoring entry classes in a real locked component jar, and
  /// locks the take-out component and the vanilla block pack beside it for a site whose states need
  /// them.
  private static void installComponent(Path site, boolean vanilla, boolean takeOut)
      throws IOException {
    String descriptor =
        "{\"id\":\"fixture.solveadmission\",\"api\":\"0.5.24\",\"requires\":[],\"exports\":[],"
            + "\"entry\":\"fixture.solveadmission.engine.Entry\",\"authoring\":{\"api\":\"0.2.0\","
            + "\"entry\":\"fixture.solveadmission.authoring.Entry\",\"exports\":[]}}";
    byte[] authoring =
        FixtureZip.write(List.of(classEntry("fixture/solveadmission/authoring/Entry.class")));
    byte[] jar =
        FixtureZip.write(
            List.of(
                classEntry("fixture/solveadmission/engine/Entry.class"),
                new FixtureZip.Entry(
                    "META-INF/assembly/authoring.jar", new FixtureZip.Bytes(authoring)),
                new FixtureZip.Entry(
                    "component.json",
                    new FixtureZip.Bytes(descriptor.getBytes(StandardCharsets.UTF_8)))));
    Fingerprint fingerprint = Fingerprint.of(jar);

    Path components = Files.createDirectories(site.resolve(".ae-world/components"));
    Files.write(components.resolve(fingerprint.digits() + ".jar"), jar);
    String pack = "";
    if (vanilla) {
      byte[] blocks = Files.readAllBytes(VANILLA.resolve("vanilla-1.20.1.jar"));
      Fingerprint locked = Fingerprint.of(blocks);
      Files.write(components.resolve(locked.digits() + ".jar"), blocks);
      pack = ",\"vanilla_1_20_1\":\"" + locked.text() + "\"";
    }
    String second =
        takeOut ? ",\"fixture.takeout\":\"" + installTakeOut(site, components).text() + "\"" : "";
    Files.writeString(
        site.resolve("world.lock"),
        "{\"components\":{\"fixture.solveadmission\":\""
            + fingerprint.text()
            + "\""
            + second
            + pack
            + "},\"libraries\":{}}");
  }

  /// Reuse the original fixture jar in a separate directory before installing its exact bytes.
  private static Fingerprint installTakeOut(Path site, Path components) throws IOException {
    var staging = Files.createTempDirectory(site.getParent(), "component");
    var legacy = Files.createDirectories(staging.resolve(".ae/components"));
    var digest = StillBuiltConformanceTest.installTakeOut(staging);
    String file = digest.digits() + ".jar";
    Files.move(legacy.resolve(file), components.resolve(file));
    Files.delete(legacy);
    Files.delete(staging.resolve(".ae"));
    Files.delete(staging);
    return digest;
  }

  private static FixtureZip.Entry classEntry(String name) throws IOException {
    try (var input =
        SolveAdmissionConformanceTest.class.getClassLoader().getResourceAsStream(name)) {
      if (input == null) throw new IOException("missing fixture class " + name);
      return new FixtureZip.Entry(name, new FixtureZip.Bytes(input.readAllBytes()));
    }
  }

  /// Selects independently whether the kernel checks an envelope and how the lowerer responds.
  private enum State {
    FRESH(0, false),
    STALE(0, true),
    INVALID(0, true),
    DECLARED(1, true),
    DECLARED_NOSOLUTION(1, false),
    LEGACY(2, true),
    LEGACY_NOSOLUTION(2, false),
    PREFIX(3, true),
    WRONG_NAME(4, true),
    REFUSED(5, false),
    ABSENT_READ(6, false),
    DECLARED_PREFIX(7, true),
    HANGS(8, false),
    HANGS_NOWHERE(9, false),
    BRIDGE(10, false),
    CUT(11, false),
    DELETED(0, false),
    CUTS_LOOSE(12, false),
    DROPS(13, false),
    DECAYS(14, false),
    UNDERMINES(15, false),
    STRANDS(16, false),
    GAPES(17, "portal"),
    OVERHANGS(18, "ledge"),
    UNLISTED(19, false),
    EDGED(20, false),
    RULED(21, "judged"),
    FINISHED(22, "finished");

    private final int mode;
    private final boolean envelope;
    private final String kind;

    State(int mode, boolean envelope) {
      this(mode, envelope, "route");
    }

    State(int mode, String kind) {
      this(mode, false, kind);
    }

    State(int mode, boolean envelope, String kind) {
      this.mode = mode;
      this.envelope = envelope;
      this.kind = kind;
    }

    /// The state the fixtures spell this way.
    static State of(String name) {
      return valueOf(name.toUpperCase(Locale.ROOT).replace('-', '_'));
    }

    /// Whether the state raises its finding only over the site of the physical states.
    boolean physical() {
      return compareTo(CUTS_LOOSE) >= 0;
    }
  }
}
