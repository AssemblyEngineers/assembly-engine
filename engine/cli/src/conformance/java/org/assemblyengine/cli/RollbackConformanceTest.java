package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.assemblyengine.engine.apply.JsonPaths;
import org.assemblyengine.engine.apply.ScriptedMod;
import org.assemblyengine.engine.apply.ScriptedMod.Reply;
import org.assemblyengine.engine.apply.ScriptedMod.ReplyPolicy;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/// Runs every case of `engine/conformance/fixtures/rollback` through the `ae` command against two
/// scripted sync mods, a sandbox and a live server: standard output, standard error, the exit
/// status, the requests each mod received, the files left in the site (the receipt store byte for
/// byte as the receipt fixtures give it, and the ownership index as the index fixtures give it),
/// and the findings a text run prints. It enumerates the directory, so a new case is run without
/// being listed, and it fails when the directory holds none. The requests a rollback sends follow
/// the sync protocol's rules for them.
class RollbackConformanceTest {
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final Path CASES = FIXTURES.resolve("rollback");
  // The site a case starts from unless its `site.base` names another: the one-box site of the plan
  // directory fixtures. It is laid out without its plans, so that a rollback that read a plan would
  // fail.
  private static final String SITE = "plan-directory/one-box";
  private static final String PLANS = ".ae/plans/";
  // The exit status of a command line `ae rollback` does not accept.
  private static final int USAGE = 2;
  // The `servers.json` of every case, whose ports are the two mods' ports. The live server is not
  // marked as a sandbox. `live-copy` is marked as one on the live mod's port with a key of its own,
  // so only a compare of ports finds it to be the live server, and `sandbox-copy` is a second
  // sandbox on the sandbox mod's port, which is no reason to refuse either. `elsewhere` is a
  // sandbox that serves another site only.
  private static final String SERVERS =
      """
      {"elsewhere":{"key":"elsewhere-key","port":{sandbox},"sandbox":true,"sites":["/home/maintainer/sites/dock"]},\
      "live":{"key":"live-key","port":{live},"sandbox":false,"sites":["{site}"]},\
      "live-copy":{"key":"live-copy-key","port":{live},"sandbox":true,"sites":["{site}"]},\
      "sandbox":{"key":"sandbox-key","port":{sandbox},"sandbox":true,"sites":["{site}"]},\
      "sandbox-copy":{"key":"sandbox-copy-key","port":{sandbox},"sandbox":true,"sites":["{site}"]}}
      """;
  private static final String INFO = "streamed-fetch/info/response.json";

  @TestFactory
  Stream<DynamicTest> everyCase() throws IOException {
    List<Path> cases;
    try (Stream<Path> entries = Files.list(CASES)) {
      cases = entries.filter(Files::isDirectory).sorted().toList();
    }

    assertFalse(cases.isEmpty(), "the rollback fixtures hold no case");
    return cases.stream()
        .map(directory -> dynamicTest(directory.getFileName().toString(), () -> run(directory)));
  }

  // A fault at the second stage after the first was rolled back ends the stream with `failed`, and
  // the first stage's event comes before it. The case `rolled-back-stages`
  // starts it; the request of the door's receipt is gone once the floor's transaction is looked
  // up, so the door's stage cannot be decided.
  @Test
  void aFaultAtALaterStageStillReportsTheStagesRolledBack() throws IOException {
    Path directory = CASES.resolve("rolled-back-stages");
    Path work = Files.createTempDirectory("rollback-fault");
    try (var sandbox = new ScriptedMod(ReplyPolicy.LITERAL);
        var live = new ScriptedMod(ReplyPolicy.LITERAL)) {
      Map<String, String> ports =
          Map.of(
              "{sandbox}",
              Integer.toString(sandbox.port()),
              "{live}",
              Integer.toString(live.port()));
      start(directory, work, ports);
      script(directory, sandbox, WorldApplyPlan.unchanged());
      sandbox.before(
          "GET /v1/transactions/tx-7b99faa957c743bb4bc230b2239d78f3cfd14556d2a66ec297b78d4373d89460",
          () -> {
            try {
              Files.delete(work.resolve(WorldHistoryCases.ENTRIES + "r-000000000001/request.json"));
            } catch (IOException e) {
              throw new UncheckedIOException(e);
            }
          });
      CaseFiles.Run json =
          CaseFiles.run(
              List.of(
                  "--json",
                  "rollback",
                  "--stage",
                  "r-000000000001",
                  "--servers",
                  "servers.json",
                  "--server",
                  "sandbox"),
              work);

      List<String> lines = json.out().lines().toList();
      assertEquals(4, json.status());
      assertEquals(3, lines.size(), lines.toString());
      assertEquals(
          "{\"cells\":1,\"event\":\"stage_finished\",\"path\":\".ae-world/history/entries/r-000000000003\","
              + "\"receipt_id\":\"r-000000000003\",\"rolls_back\":\"r-000000000002\",\"stage\":1}",
          lines.get(1));
      assertTrue(lines.get(2).startsWith("{\"event\":\"failed\""), lines.get(2));
    } finally {
      CaseFiles.delete(work);
    }
  }

  // A person copies the path that `ae apply` prints, so each command that takes a receipt has to
  // accept that text as it stands.
  @Test
  void thePathApplyPrintsNamesTheReceiptToCheckAndRollback() throws IOException {
    Path work = Files.createTempDirectory("rollback-printed");
    try {
      var site = BuilderSite.installWorld(work);
      site.design("lamps post { box = { min = [5, 64, 0] max = [5, 64, 0] } }");
      String plan = site.planned(site.snapshot(List.of()));
      try (var mod = site.mod()) {
        mod.on(
            "POST /v1/transactions",
            new Reply(202, BuilderSite.done(plan, 1, ScriptedMod.LAST_POSTED, 1)),
            new Reply(202, BuilderSite.done(plan, 2, ScriptedMod.LAST_POSTED, 1)));
        var server = List.of("--server", "sandbox", "--servers", "servers.json");
        String printed = finished(site, "applied: ", List.of("apply", plan), server);
        var lamp = new BuilderSite.Placed(5, 64, 0, "minecraft:oak_log", Map.of("axis", "y"));
        String after = site.laterSnapshot(List.of(lamp));
        finished(site, "landed: ", List.of("check", printed), List.of("--snapshot", after));
        finished(site, "rolled back: ", List.of("rollback", printed), server);
      }
    } finally {
      CaseFiles.delete(work);
    }
  }

  // Runs a command that must end well and gives what its one line says after the label.
  private static String finished(
      BuilderSite site, String label, List<String> command, List<String> options) {
    var arguments = new ArrayList<>(command);
    arguments.addAll(options);
    var run = CaseFiles.run(arguments, site.root());
    assertEquals(0, run.status(), run::printed);
    assertTrue(run.out().startsWith(label), run::printed);
    return run.out().substring(label.length()).strip();
  }

  private void run(Path directory) throws IOException {
    Path work = Files.createTempDirectory("rollback-case");
    try (var sandbox = new ScriptedMod(ReplyPolicy.LITERAL);
        var live = new ScriptedMod(ReplyPolicy.LITERAL)) {
      Map<String, String> ports =
          Map.of(
              "{sandbox}",
              Integer.toString(sandbox.port()),
              "{live}",
              Integer.toString(live.port()));
      var history = start(directory, work, ports);
      var plan = history.recoveryPlan();
      var end = history.original();
      CaseFiles.expectedReceipts(FIXTURES, directory, end);
      CaseFiles.expectedIndex(FIXTURES, directory, end);
      plan.project(end, history.imported());
      List<String> arguments = CaseFiles.lines(directory.resolve("command.txt"));
      script(directory, target(arguments, sandbox, live), plan);

      var recovery =
          new WorldSettlementCases.Recovery(directory, history, plan, end, sandbox, live);
      CaseFiles.Run run = WorldSettlementCases.run(work, arguments, recovery);

      CaseFiles.assertOutputs(
          directory,
          arguments,
          run,
          text ->
              WorldRollbackEvidence.output(directory, end, text)
                  .replace("{site}", JsonPaths.inString(work.toString()))
                  .replace("{version}", ToolVersion.current()));
      assertEquals(
          requests(directory, "sandbox.requests.txt").stream().map(plan::output).toList(),
          sandbox.requests(),
          "requests of the sandbox");
      assertEquals(
          requests(directory, "live.requests.txt"), live.requests(), "requests of the live server");
      var expected = history.expected(end);
      // A command line that is accepted takes the index lock before it reads the store, which
      // leaves the lock file empty whatever the run ends with.
      if (run.status() != USAGE) {
        expected.put(WorldHistoryCases.LOCK, new byte[0]);
      }
      CaseFiles.assertSameFiles(expected, CaseFiles.read(work));
    } finally {
      CaseFiles.delete(work);
    }
  }

  // Lays the site out in the working directory and returns the files it holds: the site the case's
  // `site.base` names, or else the one-box site, without its plans, the plans of the plan directory
  // fixture cases the case's `site.plans` names, the files of the case's `site/`, the
  // `servers.json` with the two mods' ports, and the receipt store the case starts from if it has
  // one.
  private WorldHistoryCases start(Path directory, Path work, Map<String, String> ports)
      throws IOException {
    for (Map.Entry<String, byte[]> file :
        CaseFiles.read(FIXTURES.resolve(site(directory))).entrySet()) {
      if (!file.getKey().startsWith(PLANS)) {
        Path target = work.resolve(file.getKey());
        Files.createDirectories(target.getParent());
        Files.write(target, file.getValue());
      }
    }
    Path kept = directory.resolve("site.plans");
    if (Files.exists(kept)) {
      for (String name : CaseFiles.lines(kept)) {
        for (Map.Entry<String, byte[]> file : CaseFiles.read(FIXTURES.resolve(name)).entrySet()) {
          if (file.getKey().startsWith(PLANS)) {
            Path target = work.resolve(file.getKey());
            Files.createDirectories(target.getParent());
            Files.write(target, file.getValue());
          }
        }
      }
    }
    String servers = SERVERS.replace("{site}", JsonPaths.inString(work.toString()));
    for (Map.Entry<String, String> port : ports.entrySet()) {
      servers = servers.replace(port.getKey(), port.getValue());
    }
    Files.writeString(work.resolve("servers.json"), servers, StandardCharsets.UTF_8);
    Path base = directory.resolve("receipts.base");
    if (Files.exists(base)) {
      CaseFiles.copy(store(base), work.resolve("receipts"));
    }
    CaseFiles.layIndex(FIXTURES, directory, work);
    // These inputs deliberately stop between recording a reversal and marking its target.
    String name = directory.getFileName().toString();
    boolean interrupted =
        WorldSettlementCases.pending(CaseFiles.read(work))
            || name.equals("refused-rollback-done-merged")
            || name.equals("refused-stages-later-stage")
            || name.equals("refused-index")
            || name.equals("refused-released-chunk-broken")
            || name.equals("refused-touched-index-refused");
    var history = WorldHistoryCases.install(work, interrupted);
    if (Files.isDirectory(directory.resolve("site"))) {
      history.stageRollback(CaseFiles.read(directory.resolve("site")));
    }
    return history;
  }

  // The plan directory fixture case the case starts from: the one its `site.base` names, or
  // one-box.
  private String site(Path directory) throws IOException {
    Path base = directory.resolve("site.base");
    return Files.exists(base) ? CaseFiles.text(base).strip() : SITE;
  }

  // The `receipts/` of the receipt fixture case a file of the case names.
  private Path store(Path name) throws IOException {
    return FIXTURES.resolve(CaseFiles.text(name).strip()).resolve("receipts");
  }

  // The mod the command line's `--server` reaches: the live mod for `live` and `live-copy`, and the
  // sandbox mod for any other.
  private static ScriptedMod target(List<String> arguments, ScriptedMod sandbox, ScriptedMod live) {
    int option = arguments.indexOf("--server");
    boolean reachesLive = option >= 0 && arguments.get(option + 1).startsWith("live");
    return reachesLive ? live : sandbox;
  }

  // The answers of the mod the rollback reaches. It answers `GET /v1/info` with the
  // `sandbox-info.<n>.json` of the case in the order of the requests, the last repeated, or with
  // its
  // `sandbox-info.json`, or with the info of the sync protocol fixtures, and `GET /v1/snapshot`
  // with
  // the case's `live-snapshot.<n>.json` in the order of the requests, with the status of its
  // `live-snapshot.<n>.status`. For each new receipt the case leaves that has a result,
  // it answers the submissions in order with the transaction queued and the lookup of that
  // transaction with that result, which are the mod's answers of the receipt fixtures; a case may
  // give the submission's answer instead.
  private void script(Path directory, ScriptedMod sandbox, WorldApplyPlan plan) throws IOException {
    sandbox.on("GET /v1/info", infos(directory));
    plan.lookups(FIXTURES, directory, sandbox, "sandbox");
    var snapshots = new ArrayList<Reply>();
    for (int n = 1; Files.exists(directory.resolve("live-snapshot." + n + ".json")); n++) {
      Path status = directory.resolve("live-snapshot." + n + ".status");
      int code = Files.exists(status) ? Integer.parseInt(CaseFiles.text(status).strip()) : 200;
      snapshots.add(
          new Reply(code, CaseFiles.text(directory.resolve("live-snapshot." + n + ".json"))));
    }
    if (!snapshots.isEmpty()) {
      sandbox.on("GET /v1/snapshot", snapshots.toArray(Reply[]::new));
    }

    var submissions = new ArrayList<Reply>();
    for (String receipt : newReceipts(directory).stream().map(plan::output).toList()) {
      if (!receipt.contains("\"result\":")) {
        continue;
      }
      // A rollback receipt's `rolls_back` member sorts right after its `result`.
      String result =
          receipt.substring(
              receipt.indexOf("\"result\":") + 9, receipt.lastIndexOf(",\"rolls_back\":"));
      Map<String, String> members = CaseFiles.members(result);
      String queued =
          "{\"cells\":%s,\"id\":%s,\"key\":%s,\"request\":%s,\"state\":\"queued\",\"written\":0}"
              .formatted(
                  members.get("cells"),
                  members.get("id"),
                  members.get("key"),
                  members.get("request"));
      submissions.add(new Reply(202, queued));
      String id = members.get("id").replace("\"", "");
      sandbox.on("GET /v1/transactions/" + id, new Reply(200, result));
    }
    if (!submissions.isEmpty()) {
      sandbox.on("POST /v1/transactions", submissions.toArray(Reply[]::new));
    }
    Path submit = directory.resolve("submit.json");
    if (Files.exists(submit)) {
      int status = Integer.parseInt(CaseFiles.text(directory.resolve("submit.status")).strip());
      sandbox.on("POST /v1/transactions", new Reply(status, CaseFiles.text(submit)));
    }
  }

  // The sandbox's answers to `GET /v1/info`, in the order of the requests: the body of each
  // `sandbox-info.<n>.json` from 1 up, or else the case's `sandbox-info.json`, or else the info of
  // the streamed fetch fixtures. The mod repeats the last.
  private Reply[] infos(Path directory) throws IOException {
    var replies = new ArrayList<Reply>();
    for (int n = 1; Files.exists(directory.resolve("sandbox-info." + n + ".json")); n++) {
      replies.add(new Reply(200, CaseFiles.text(directory.resolve("sandbox-info." + n + ".json"))));
    }
    if (replies.isEmpty()) {
      Path given = directory.resolve("sandbox-info.json");
      Path info = Files.exists(given) ? given : FIXTURES.resolve(INFO);
      replies.add(new Reply(200, Files.readString(info, StandardCharsets.UTF_8)));
    }
    return replies.toArray(Reply[]::new);
  }

  // The `receipt.json` of each receipt the run adds to the store, in the order of their ids: those
  // of the store `receipts.from` names that the store `receipts.base` does not hold, or none for a
  // run that adds none.
  private List<String> newReceipts(Path directory) throws IOException {
    Path from = directory.resolve("receipts.from");
    if (!Files.exists(from)) {
      return List.of();
    }
    var added = new TreeSet<String>(ids(store(from)));
    Path base = directory.resolve("receipts.base");
    if (Files.exists(base)) {
      added.removeAll(ids(store(base)));
    }
    var receipts = new ArrayList<String>();
    for (String id : added) {
      receipts.add(
          Files.readString(
              store(from).resolve(id).resolve("receipt.json"), StandardCharsets.UTF_8));
    }
    return receipts;
  }

  // The receipt ids a store holds.
  private List<String> ids(Path store) throws IOException {
    try (Stream<Path> entries = Files.list(store)) {
      return entries.map(entry -> entry.getFileName().toString()).toList();
    }
  }

  // The requests a mod must have received, one to a line, or none for a case without the file.
  private List<String> requests(Path directory, String name) throws IOException {
    Path file = directory.resolve(name);
    return Files.exists(file) ? CaseFiles.lines(file) : List.of();
  }
}
