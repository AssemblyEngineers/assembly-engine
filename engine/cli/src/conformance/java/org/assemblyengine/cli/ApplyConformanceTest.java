package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.apply.JsonPaths;
import org.assemblyengine.engine.apply.ScriptedMod;
import org.assemblyengine.engine.apply.ScriptedMod.Reply;
import org.assemblyengine.engine.apply.ScriptedMod.ReplyPolicy;
import org.assemblyengine.engine.apply.StalledServer;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;

/// Runs every case of `engine/conformance/fixtures/apply` through the `ae` command against two
/// scripted sync mods, a sandbox and a live server: standard output, standard error, the exit
/// status, the requests each mod received, the protection list each PUT sent, the files left in the
/// site (the receipt store byte for byte as the receipt fixtures give it), and the findings a text
/// run prints. It enumerates the directory, so a new case is run without being listed, and it fails
/// when the directory holds none. The requests an apply sends follow the sync protocol's rules for
/// them.
class ApplyConformanceTest {
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final Path CASES = FIXTURES.resolve("apply");
  // The site a case starts from unless its `site.base` names another: the one-box site with its
  // plan, its stored snapshot and its stored registry dump.
  private static final String SITE = "plan-directory/one-box";
  // The `servers.json` of every case, whose ports are the two mods' ports.
  private static final String SERVERS =
      """
      {"live":{"key":"live-key","port":{live},"sandbox":false,"sites":["{site}"]},\
      "sandbox":{"key":"sandbox-key","port":{sandbox},"sandbox":true,"sites":["{site}"]}}
      """;
  private static final String INFO = "streamed-fetch/info/response.json";
  // What a stalled server sends: an info's status line and headers and the start of its body.
  private static final String STALLED_ANSWER =
      "HTTP/1.1 200 OK\r\nContent-Length: 1000\r\n\r\n{\"version\":";
  // The directory of a starting site's one stored registry dump, which the plan's `registry.json`
  // is a copy of.
  private static final String REGISTRY = ".ae/registry";
  private static final String PROTECTION_LIST = "protection-list.json";
  private static final String PUT_PROTECTIONS = "PUT /v1/protections ";

  @TestFactory
  Stream<DynamicTest> everyCase() throws IOException {
    List<Path> cases;
    try (Stream<Path> entries = Files.list(CASES)) {
      cases = entries.filter(Files::isDirectory).sorted().toList();
    }

    assertFalse(cases.isEmpty(), "the apply fixtures hold no case");
    return cases.stream()
        .map(directory -> dynamicTest(directory.getFileName().toString(), () -> run(directory)));
  }

  @Test
  void judgesTheRemainingShareAfterACoOwnerOnlyRelease(@TempDir Path work) throws IOException {
    Path directory = CASES.resolve("applied-co-owner-only-release");
    String first = "receipts/r-000000000001/";
    run(
        directory,
        work,
        Map.of(
            first + "request.json", canonicalBody(directory.resolve("far-write.request.txt")),
            first + "receipt.json", canonicalBody(directory.resolve("far-write.receipt.txt"))));

    String stone = storeSnapshot(directory.resolve("far-stone.snapshot.txt"), work);
    String air = storeSnapshot(directory.resolve("far-air.snapshot.txt"), work);
    String early = storeSnapshot(directory.resolve("far-early.snapshot.txt"), work);
    String earlyFinding =
        "AE5005 early_snapshot at .ae-world/history/entries/r-000000000001: "
            + "Drift in the index cannot be judged for r-000000000001: early_snapshot.\n";
    assertAll(
        () -> assertIndexRun(work, "diff", early, earlyFinding + "not checked\n"),
        () ->
            assertEquals(
                new CaseFiles.Run(1, earlyFinding, ""),
                CaseFiles.run(List.of("index", "accept-drift", "--snapshot", early), work)),
        () -> assertIndexRun(work, "diff", stone, "agrees: 1 records\n"),
        () -> assertIndexRun(work, "accept-drift", stone, "accepted: 0 records\n"),
        () ->
            assertIndexRun(
                work, "diff", air, "drifted: 1 of 1 records read, receipts r-000000000003\n"),
        () -> assertIndexRun(work, "accept-drift", air, "accepted: 1 records in a-000000000001\n"));

    String after =
        Fingerprint.of(
                Files.readAllBytes(work.resolve(WorldHistoryCases.OWNERSHIP + "manifest.json")))
            .text();
    assertEquals(
        """
        {"after":"%s","dimension":"minecraft:overworld","format":2,"receipt":"r-000000000003",\
        "records":[{"at":[32,0,0],"co_owners":[],"element":"bay.keeper",\
        "expected":{"block":"minecraft:stone","properties":{}},\
        "found":{"block":"minecraft:air","properties":{}},"role":"core:base",\
        "since":"r-000000000003"}],"snapshot":"sha256:%s","tick":1728101,"world":"hall"}\
        """
            .formatted(after, air),
        Files.readString(
            work.resolve(WorldHistoryCases.OWNERSHIP + "accepted/a-000000000001.json")));
  }

  private static void assertIndexRun(Path work, String command, String digest, String output) {
    assertEquals(
        new CaseFiles.Run(0, output, ""),
        CaseFiles.run(List.of("index", command, "--snapshot", digest), work));
  }

  private static String storeSnapshot(Path source, Path work) throws IOException {
    byte[] bytes = canonicalBody(source);
    String digest = Fingerprint.of(bytes).text().substring("sha256:".length());
    Files.write(work.resolve(".ae-world/snapshots/" + digest + ".json"), bytes);
    return digest;
  }

  private static byte[] canonicalBody(Path source) throws IOException {
    return CaseFiles.text(source).stripTrailing().getBytes(StandardCharsets.UTF_8);
  }

  /// The real entry point has the system's clock for its log. The expected receipt, request and
  /// output are fixed bytes, so none of them can hold the time of the run.
  @Test
  void theClockOfTheLogReachesNoReceipt(@TempDir Path temp)
      throws IOException, InterruptedException {
    Path directory = CASES.resolve("applied-json");
    // The process sees its directory without symbolic links, and the settings name that path.
    Path work = Files.createDirectory(temp.resolve("site")).toRealPath();
    try (var sandbox = new ScriptedMod(ReplyPolicy.LITERAL);
        var live = new ScriptedMod(ReplyPolicy.LITERAL)) {
      var test = start(directory, work, ports(work, sandbox, live.port()), Map.of());
      var plan = test.plan();
      script(directory, sandbox, live, plan);
      StartedRun run = StartedRun.of(work, temp.resolve("home"), "", test.arguments());

      assertTrue(run.log().contains("command: ae apply\n"), run.log());
      assertTrue(run.log().contains("ended with status 0 (FINISHED)"), run.log());
      CaseFiles.assertOutputs(
          directory,
          test.arguments(),
          new CaseFiles.Run(run.status(), run.out(), run.err()),
          plan::output);
      assertEquals(requests(directory, "sandbox", plan), sandbox.requests());
      assertTrue(test.end().keySet().stream().anyMatch(path -> path.endsWith("/receipt.json")));
      CaseFiles.assertSameFiles(test.expected(test.end()), CaseFiles.read(work));
    }
  }

  @Test
  void reportsTheMergedStageBeforeTheNextInfoConnectionDrops(@TempDir Path work)
      throws IOException {
    Path directory = CASES.resolve("applied-staged-json");
    try (var sandbox = new ScriptedMod(ReplyPolicy.LITERAL);
        var live = new ScriptedMod(ReplyPolicy.LITERAL)) {
      var test = start(directory, work, ports(work, sandbox, live.port()), Map.of());
      var plan = test.plan();
      script(directory, sandbox, live, plan);
      List<String> arguments = test.arguments();
      List<String> events =
          CaseFiles.lines(directory.resolve("stdout.txt")).stream().map(plan::output).toList();
      List<String> requests = requests(directory, "sandbox", plan);
      List<String> beforeStageOne = events.subList(0, 2);
      String nextInfo = "GET /v1/info";
      Reply[] sandboxInfo = info(directory, "sandbox");
      sandbox.on(nextInfo, sandboxInfo[0], Reply.disconnect());

      var out = new ByteArrayOutputStream();
      var err = new ByteArrayOutputStream();
      var beforeDrop = new AtomicReference<List<String>>();
      // Arm the observation after the stage 0 lookup, so it sees output at the next info
      // request, before the transport failure can reach the command.
      sandbox.before(
          requests.get(4).replace(" Bearer sandbox-key", ""),
          () -> sandbox.before(nextInfo, () -> beforeDrop.set(outputLines(out))));
      int status =
          Ae.run(
              arguments,
              work,
              new PrintStream(out, true, StandardCharsets.UTF_8),
              new PrintStream(err, true, StandardCharsets.UTF_8));

      var interrupted = new TreeMap<>(test.end());
      interrupted.keySet().removeIf(path -> path.startsWith("receipts/r-000000000002/"));
      CaseFiles.expectedIndex(FIXTURES, CASES.resolve("failed-staged"), interrupted);
      CaseFiles.assertSameFiles(test.expected(interrupted), CaseFiles.read(work));
      var expectedRequests = new ArrayList<>(requests.subList(0, 6));
      // The JDK retries the read once after EOF before the status line.
      expectedRequests.add(requests.get(5));
      assertEquals(expectedRequests, sandbox.requests());
      assertEquals(requests(directory, "live", plan), live.requests());
      assertEquals(puts(directory, expectedRequests), sandbox.putText());

      assertEquals(ExitCode.IO.status(), status);
      assertEquals(List.of(), outputLines(err));
      String failure =
          "{\"event\":\"failed\",\"fault\":{\"kind\":\"io\","
              + "\"message\":\"requesting the server failed: IOException\","
              + "\"path\":\"http://127.0.0.1:"
              + sandbox.port()
              + "/v1/info\"}}";
      var interruptedEvents = new ArrayList<>(beforeStageOne);
      interruptedEvents.add(failure);
      assertEquals(interruptedEvents, outputLines(out));
      assertEquals(beforeStageOne, beforeDrop.get(), "events when the next info request arrived");

      // The first apply published version 4 before it sent stage 0.
      String updatedInfo =
          sandboxInfo[1].body().replace("\"protection_version\":3", "\"protection_version\":4");
      sandbox.on(nextInfo, new Reply(200, updatedInfo));
      CaseFiles.Run resumed = CaseFiles.run(arguments, work);

      String finished =
          "{\"cells\":1,\"event\":\"finished\",\"plan_id\":\"" + arguments.get(2) + "\"}";
      assertEquals(ExitCode.FINISHED.status(), resumed.status());
      assertEquals("", resumed.err());
      assertEquals(
          List.of(events.getFirst(), events.get(2), finished), resumed.out().lines().toList());
      expectedRequests.addAll(requests.subList(0, 3));
      expectedRequests.addAll(requests.subList(6, requests.size()));
      assertEquals(expectedRequests, sandbox.requests());
      CaseFiles.assertSameFiles(test.expected(test.end()), CaseFiles.read(work));
    }
  }

  private static List<String> outputLines(ByteArrayOutputStream stream) {
    return stream.toString(StandardCharsets.UTF_8).lines().toList();
  }

  private static Map<String, String> ports(Path work, ScriptedMod sandbox, int livePort) {
    return Map.of(
        "{sandbox}",
        Integer.toString(sandbox.port()),
        "{live}",
        Integer.toString(livePort),
        "{site}",
        JsonPaths.inString(work.toString()));
  }

  // A port nothing listens on: the port a mod had before it was closed.
  private static int closedPort() throws IOException {
    try (var mod = new ScriptedMod(ReplyPolicy.LITERAL)) {
      return mod.port();
    }
  }

  // The port of the live server: a port nothing listens on when the case has `live.down`, so a
  // request to it gets no answer; the port of a socket that takes connections and never answers
  // when it has `live.silent`; the port of a server that sends the status line, the headers and
  // the start of the body of its answer and then stops when it has `live.stalled`; and otherwise
  // the live mod's. The live mod receives no request in the first three.
  private static int livePort(
      Path directory, ScriptedMod live, ServerSocket silent, StalledServer stalled)
      throws IOException {
    if (Files.exists(directory.resolve("live.down"))) {
      return closedPort();
    }
    if (Files.exists(directory.resolve("live.stalled"))) {
      return stalled.port();
    }

    return Files.exists(directory.resolve("live.silent")) ? silent.getLocalPort() : live.port();
  }

  private void run(Path directory) throws IOException {
    Path work = Files.createTempDirectory("apply-case");
    try {
      run(directory, work, Map.of());
    } finally {
      CaseFiles.delete(work);
    }
  }

  private void run(Path directory, Path work, Map<String, byte[]> history) throws IOException {
    try (var sandbox = new ScriptedMod(ReplyPolicy.LITERAL);
        var live = new ScriptedMod(ReplyPolicy.LITERAL);
        var silent = new ServerSocket(0, 1, InetAddress.getByAddress(new byte[] {127, 0, 0, 1}));
        var stalled = new StalledServer(STALLED_ANSWER)) {
      var test =
          start(
              directory,
              work,
              ports(work, sandbox, livePort(directory, live, silent, stalled)),
              history);
      var plan = test.plan();
      script(directory, sandbox, live, plan);
      List<String> arguments = test.arguments();

      var original = test.history().original();
      var recovery =
          new WorldSettlementCases.Recovery(
              directory, test.history(), plan, test.end(), sandbox, live);
      CaseFiles.Run run = WorldSettlementCases.run(work, arguments, recovery);
      if (WorldSettlementCases.pending(original)) {
        assertRecovery(directory, work, test, run, sandbox, live);
      } else {
        CaseFiles.assertOutputs(
            directory,
            arguments,
            run,
            text -> plan.output(text).replace("{site}", JsonPaths.inString(work.toString())));
        if (directory.getFileName().toString().equals("refused-dimension-path")) {
          assertEquals(List.of(), sandbox.requests());
          assertEquals(List.of(), live.requests());
        } else {
          assertEquals(
              requests(directory, "sandbox", plan), sandbox.requests(), "requests of the sandbox");
          assertEquals(
              requests(directory, "live", plan), live.requests(), "requests of the live server");
        }
      }
      assertEquals(puts(directory, sandbox.requests()), sandbox.putText(), "protection lists sent");
      assertEquals(
          puts(directory, live.requests()),
          live.putText(),
          "protection lists sent to the live server");
      CaseFiles.assertSameFiles(test.expected(test.end()), CaseFiles.read(work));
    }
  }

  /// A refused settlement stops the new apply before either server's initial info request.
  private void assertRecovery(
      Path directory,
      Path work,
      ApplyCase test,
      CaseFiles.Run run,
      ScriptedMod sandbox,
      ScriptedMod live)
      throws IOException {
    if (test.arguments().contains("--dry-run")) {
      assertEquals(List.of(), sandbox.requests());
      assertEquals(List.of(), live.requests());
      return;
    }
    var plan = test.plan();
    String stdout = CaseFiles.text(directory.resolve("stdout.txt"));
    boolean refused = !stdout.startsWith("applied:") && !stdout.startsWith("AE5002 protected");
    var expected = new ArrayList<>(requests(directory, "sandbox", plan));
    String info = expected.removeFirst();
    if (refused) {
      assertEquals(List.of(), live.requests());
    } else {
      int lookup = 0;
      while (lookup < expected.size() && expected.get(lookup).startsWith("GET /v1/info")) lookup++;
      while (lookup < expected.size() && expected.get(lookup).startsWith("GET /v1/transactions/"))
        lookup++;
      expected.add(lookup, info);
      assertEquals(requests(directory, "live", plan), live.requests());
    }
    assertEquals(expected, sandbox.requests());
    CaseFiles.assertOutputs(
        directory,
        test.arguments(),
        run,
        text ->
            plan.output(text)
                .replaceFirst(
                    "\\{\"command\":\"apply\",\"event\":\"started\",[^\\n]*",
                    "{\"command\":\"world settle\",\"event\":\"started\"}")
                .replace("{site}", JsonPaths.inString(work.toString())));
  }

  /// The selected world plan and the complete expected ledger after the scripted run.
  private record ApplyCase(
      WorldHistoryCases history,
      WorldApplyPlan plan,
      List<String> arguments,
      Map<String, byte[]> end,
      boolean locked) {
    Map<String, byte[]> expected(Map<String, byte[]> files) throws IOException {
      var expected = history.expected(files);
      if (locked) expected.put(WorldHistoryCases.LOCK, new byte[0]);
      return expected;
    }
  }

  private ApplyCase start(
      Path directory, Path work, Map<String, String> ports, Map<String, byte[]> extra)
      throws IOException {
    CaseFiles.copy(FIXTURES.resolve(site(directory)), work);
    Files.write(
        work.resolve("servers.json"), substitute(SERVERS.getBytes(StandardCharsets.UTF_8), ports));
    Path from = directory.resolve("receipts.base");
    if (Files.exists(from)) {
      Path store = FIXTURES.resolve(CaseFiles.text(from).strip()).resolve("receipts");
      CaseFiles.copy(store, work.resolve("receipts"));
    }
    CaseFiles.layIndex(FIXTURES, directory, work);
    var overlay = new TreeMap<String, byte[]>();
    if (Files.isDirectory(directory.resolve("site"))) {
      for (Map.Entry<String, byte[]> file : CaseFiles.read(directory.resolve("site")).entrySet()) {
        overlay.put(file.getKey(), substitute(file.getValue(), ports));
      }
    }
    for (var entry : extra.entrySet()) Files.write(work.resolve(entry.getKey()), entry.getValue());
    for (var entry : overlay.entrySet()) {
      if (entry.getKey().startsWith("receipts/"))
        Files.write(work.resolve(entry.getKey()), entry.getValue());
    }
    var arguments = new ArrayList<>(CaseFiles.lines(directory.resolve("command.txt")));
    int option = arguments.indexOf("apply") + 1;
    String selector = option > 0 && option < arguments.size() ? arguments.get(option) : "";
    boolean continuing =
        CaseFiles.read(work).entrySet().stream()
            .filter(file -> file.getKey().endsWith("/receipt.json"))
            .map(file -> new String(file.getValue(), StandardCharsets.UTF_8))
            .anyMatch(receipt ->
                receipt.contains("\"stage\":")
                    && receipt.contains("\"plan_id\":\"" + selector + "\""));
    boolean interrupted = WorldSettlementCases.pending(CaseFiles.read(work));
    boolean corrupt = directory.getFileName().toString().equals("refused-index");
    var history = WorldHistoryCases.install(work, continuing || interrupted || corrupt);
    var plan = history.prepareApply(selector, overlay);
    if (!selector.isEmpty()) arguments.set(option, plan.selector(selector));
    var end = history.original();
    CaseFiles.expectedReceipts(FIXTURES, directory, end);
    end.putAll(extra);
    CaseFiles.expectedIndex(FIXTURES, directory, end);
    plan.project(end, history.imported());
    boolean locked =
        !arguments.contains("--dry-run")
            && !CaseFiles.text(directory.resolve("exit.txt")).strip().equals("2");
    return new ApplyCase(history, plan, arguments, end, locked);
  }

  // The plan directory fixture case the case starts from: the one its `site.base` names, or
  // one-box.
  private String site(Path directory) throws IOException {
    Path base = directory.resolve("site.base");
    return Files.exists(base) ? CaseFiles.text(base).strip() : SITE;
  }

  // The answers of the mods. Both answer `GET /v1/info` with the info of the sync protocol
  // fixtures, unless the case gives its own. Each answers `GET /v1/snapshot` with the case's
  // snapshot answers for that mod in order, and 404 when it has none, and the lookup of a receipt
  // of the starting store with the case's answer for it, which reconciliation sends. When the case
  // ends with a
  // receipt, both answer the submission with the transaction queued, holding the result's
  // `request`, and a lookup with the receipt's result, which are the mod's answers of the receipt
  // fixtures; a case may give the submission's answer instead. Both answer the protection list with
  // 200 and the list they were sent, unless the case gives its own answer. Both are scripted alike
  // because the target is either mod: the requests each mod receives show which one an apply wrote
  // to.
  private void script(Path directory, ScriptedMod sandbox, ScriptedMod live, WorldApplyPlan plan)
      throws IOException {
    sandbox.on("GET /v1/info", info(directory, "sandbox"));
    live.on("GET /v1/info", info(directory, "live"));
    sandbox.on("GET /v1/registry", registry(directory, "sandbox"));
    live.on("GET /v1/registry", registry(directory, "live"));
    snapshots(directory, sandbox, "sandbox");
    snapshots(directory, live, "live");
    plan.lookups(FIXTURES, directory, sandbox, "sandbox");
    plan.lookups(FIXTURES, directory, live, "live");
    Path publish = directory.resolve("publish.json");
    Path submit = directory.resolve("submit.json");
    Path ended = directory.resolve("receipts.from");
    List<String> receipts =
        Files.exists(ended) ? receiptJsons(directory, CaseFiles.text(ended).strip()) : List.of();
    for (ScriptedMod mod : List.of(sandbox, live)) {
      if (Files.exists(publish)) {
        int status = Integer.parseInt(CaseFiles.text(directory.resolve("publish.status")).strip());
        mod.on(PUT_PROTECTIONS.strip(), new Reply(status, CaseFiles.text(publish)));
      }
      // The run sends one transaction for each receipt it adds that holds a result, in order, and
      // the mod answers each with that receipt's transaction.
      var submissions = new ArrayList<Reply>();
      for (String receipt : receipts.stream().map(plan::output).toList()) {
        if (!receipt.contains("\"result\":")) {
          continue;
        }
        String result = resultOf(receipt);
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
        mod.on("GET /v1/transactions/" + id, new Reply(200, result));
      }
      if (!submissions.isEmpty()) {
        mod.on("POST /v1/transactions", submissions.toArray(Reply[]::new));
      }
      if (Files.exists(submit)) {
        int status = Integer.parseInt(CaseFiles.text(directory.resolve("submit.status")).strip());
        mod.on("POST /v1/transactions", new Reply(status, plan.output(CaseFiles.text(submit))));
      }
    }
  }

  // The value of the `result` member of an apply receipt, which ends before the member that
  // follows it: `rollback_order`, which an apply receipt that has a request holds.
  private static String resultOf(String receipt) {
    int start = receipt.indexOf("\"result\":") + 9;

    return receipt.substring(start, receipt.indexOf(",\"rollback_order\":", start));
  }

  // The receipts the run adds, in the order of their ids: those of the store the case ends with
  // that
  // the store it starts with does not hold, which hold the results of a case. A staged plan adds
  // one
  // for each stage it sends.
  private List<String> receiptJsons(Path directory, String receiptCase) throws IOException {
    Set<String> started = new TreeSet<>();
    Path base = directory.resolve("receipts.base");
    if (Files.exists(base)) {
      started.addAll(
          CaseFiles.read(FIXTURES.resolve(CaseFiles.text(base).strip()).resolve("receipts"))
              .keySet());
    }
    var added = new ArrayList<String>();
    for (String file : CaseFiles.read(FIXTURES.resolve(receiptCase).resolve("receipts")).keySet()) {
      if (file.endsWith("/receipt.json") && !started.contains(file)) {
        added.add(
            Files.readString(
                FIXTURES.resolve(receiptCase).resolve("receipts").resolve(file),
                StandardCharsets.UTF_8));
      }
    }
    return added;
  }

  // A mod's answers to `GET /v1/info`, in the order of the requests: the body of each
  // `<mod>-info.<n>.json` from 1 up, the last repeated, or else the case's `<mod>-info.json` with
  // the status of its `<mod>-info.status`, 200 when it has none, or else the info of the streamed
  // fetch fixtures.
  private Reply[] info(Path directory, String mod) throws IOException {
    var replies = new ArrayList<Reply>();
    // Settlement is the first command to contact this server. Its invalid answer was originally
    // the second reply, after the initial info request from the new apply.
    int first =
        mod.equals("sandbox") && directory.getFileName().toString().equals("refused-reconcile-info")
            ? 2
            : 1;
    for (int n = first; Files.exists(directory.resolve(mod + "-info." + n + ".json")); n++) {
      replies.add(new Reply(200, CaseFiles.text(directory.resolve(mod + "-info." + n + ".json"))));
    }
    if (replies.isEmpty()) {
      Path given = directory.resolve(mod + "-info.json");
      Path status = directory.resolve(mod + "-info.status");
      Path file = Files.exists(given) ? given : FIXTURES.resolve(INFO);
      int code = Files.exists(status) ? Integer.parseInt(CaseFiles.text(status).strip()) : 200;
      replies.add(new Reply(code, Files.readString(file, StandardCharsets.UTF_8)));
    }
    return replies.toArray(Reply[]::new);
  }

  // A mod's answer to `GET /v1/registry`: the case's `<mod>-registry.json` with the status of its
  // `<mod>-registry.status`, 200 when it has none, or else the registry dump the plan was compiled
  // against.
  private Reply registry(Path directory, String mod) throws IOException {
    Path given = directory.resolve(mod + "-registry.json");
    Path status = directory.resolve(mod + "-registry.status");
    Path file = Files.exists(given) ? given : storedRegistry(directory);
    int code = Files.exists(status) ? Integer.parseInt(CaseFiles.text(status).strip()) : 200;
    return new Reply(code, Files.readString(file, StandardCharsets.UTF_8));
  }

  // The one registry dump the starting site stores.
  private Path storedRegistry(Path directory) throws IOException {
    List<Path> dumps;
    try (Stream<Path> entries = Files.list(FIXTURES.resolve(site(directory)).resolve(REGISTRY))) {
      dumps = entries.toList();
    }
    assertEquals(1, dumps.size(), "the starting site stores one registry dump");
    return dumps.getFirst();
  }

  // Scripts a mod's answers to `GET /v1/snapshot`, in the order of the requests: the body of each
  // `<name>-snapshot.<n>.json` from 1 up, with the status of its `<name>-snapshot.<n>.status`, 200
  // when it has none. The mod repeats the last, and answers 404 when the case gives none.
  private void snapshots(Path directory, ScriptedMod mod, String name) throws IOException {
    var replies = new ArrayList<Reply>();
    for (int n = 1; Files.exists(directory.resolve(name + "-snapshot." + n + ".json")); n++) {
      Path status = directory.resolve(name + "-snapshot." + n + ".status");
      int code = Files.exists(status) ? Integer.parseInt(CaseFiles.text(status).strip()) : 200;
      replies.add(
          new Reply(code, CaseFiles.text(directory.resolve(name + "-snapshot." + n + ".json"))));
    }
    if (!replies.isEmpty()) {
      mod.on("GET /v1/snapshot", replies.toArray(Reply[]::new));
    }
  }

  // The requests a mod must have received, one to a line, or none for a mod without a file.
  private List<String> requests(Path directory, String mod, WorldApplyPlan plan)
      throws IOException {
    Path file = directory.resolve(mod + ".requests.txt");
    return Files.exists(file)
        ? CaseFiles.lines(file).stream().map(plan::output).toList()
        : List.of();
  }

  // The protection list each PUT a mod received must hold: the case's own, or else the list of a
  // site with no protection, one version past the info's `protection_version`.
  private List<String> puts(Path directory, List<String> received) throws IOException {
    Path given = directory.resolve(PROTECTION_LIST);
    Path file = Files.exists(given) ? given : CASES.resolve(PROTECTION_LIST);
    String list = CaseFiles.text(file);
    return received.stream()
        .filter(request -> request.startsWith(PUT_PROTECTIONS))
        .map(request -> list)
        .toList();
  }

  private byte[] substitute(byte[] bytes, Map<String, String> placeholders) {
    String result = new String(bytes, StandardCharsets.UTF_8);
    for (Map.Entry<String, String> placeholder : placeholders.entrySet()) {
      result = result.replace(placeholder.getKey(), placeholder.getValue());
    }
    return result.getBytes(StandardCharsets.UTF_8);
  }
}
