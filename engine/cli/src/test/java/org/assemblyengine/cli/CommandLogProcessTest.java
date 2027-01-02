package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.engine.apply.JsonPaths;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/// The log file of `ae`: a failed command and a crash can be explained from it alone, it holds
/// nothing a design says, and neither it nor its clock changes anything else the command leaves.
@Timeout(180)
class CommandLogProcessTest {
  private static final String EARLY = "2027-01-31T10:00:00Z";
  private static final String LATE = "2031-08-09T21:43:05.678Z";
  // Written into the design and typed on the command line, and never to be found in a log.
  private static final String PRIVATE = "privateword";
  private static final String INPUTS =
      " --snapshot " + PlanHashTest.SNAPSHOT + " --registry " + PlanHashTest.REGISTRY;
  private static final String PLAN = "plan --assembly bay" + INPUTS;

  @TempDir Path temp;

  /// What a user and a script see of a run, and every file it leaves in the world.
  private record Outcome(int status, String out, String err, Map<String, String> files) {}

  @ParameterizedTest
  @ValueSource(
      strings = {
        PLAN,
        "--json " + PLAN,
        "plan --assembly bay --snapshot f --registry 8",
        "--json plan --assembly other" + INPUTS,
        "check --assembly bay",
        "world inspect --json",
        "plan --no-such-option",
        "--version"
      })
  void nothingButTheLogDependsOnTheLogOrItsClock(String line)
      throws IOException, InterruptedException {
    String[] arguments = line.split(" ", -1);
    Outcome without = run("without", "off", EARLY, arguments);
    Path early = temp.resolve("early-logs");
    Path late = temp.resolve("late-logs");

    assertEquals(without, run("early", early.toString(), EARLY, arguments));
    assertEquals(without, run("late", late.toString(), LATE, arguments));

    if (line.endsWith(PLAN)) {
      String manifest = ".ae-world/plans/" + PlanHashTest.PLAN_ID + "/manifest.json";
      assertTrue(without.files().containsKey(manifest), without.toString());
    }
    // The clocks did differ, so that the outcomes had something to depend on.
    assertTrue(log(early).startsWith("2027-01-3"), log(early));
    assertTrue(log(late).startsWith("2031-08-"), log(late));
  }

  @Test
  void keepsUnknownAssemblyNamesOutOfTheSharedWorldLog() throws IOException, InterruptedException {
    var site = temp.resolve("site");
    SharedPlanCommandTest.sharedWorld(site);
    var command = "--json plan --assembly " + PRIVATE + INPUTS;
    var refusal = runIn(site, logs(), EARLY, command.split(" ", -1));
    assertEquals(1, refusal.status(), refusal.err());
    assertTrue(refusal.out().contains(PRIVATE), refusal.out());
    var log = log(Path.of(logs()));
    assertTrue(log.contains("the world has no assembly of the name that was given"), log);
    assertFalse(log.contains(PRIVATE), log);
  }

  @Test
  void keepsUnknownYieldNamesOutOfTheSharedWorldLog() throws IOException, InterruptedException {
    var site = temp.resolve("site");
    SharedPlanCommandTest.sharedWorld(site);
    var header = site.resolve("world.ae");
    Files.writeString(
        header, Files.readString(header) + "\nyields bay { to = [" + PRIVATE + "] }\n");
    var refusal = runIn(site, logs(), EARLY, ("--json " + PLAN).split(" ", -1));
    assertEquals(1, refusal.status(), refusal.err());
    assertTrue(refusal.out().contains(PRIVATE), refusal.out());
    var log = log(Path.of(logs()));
    assertTrue(log.contains("a yield in world.ae is invalid"), log);
    assertFalse(log.contains(PRIVATE), log);
  }

  @Test
  void recordsTheSharedPlanOutcomeWithoutQuotingReviewData()
      throws IOException, InterruptedException {
    var site = temp.resolve("site");
    SharedPlanCommandTest.sharedWorld(site);
    var design = site.resolve("loft/cells.ae");
    Files.writeString(design, Files.readString(design).replace("tile", PRIVATE));
    var planned = runIn(site, logs(), EARLY, PLAN.split(" ", -1));
    assertEquals(0, planned.status(), planned.err());
    assertTrue(planned.out().contains(PRIVATE), planned.out());
    Files.writeString(design, "cells " + PRIVATE + " {");
    var refused = runIn(site, logs(), EARLY, PLAN.split(" ", -1));
    assertEquals(1, refused.status(), refused.err());
    var log = log(Path.of(logs()));
    assertTrue(log.contains("assembly plan published"), log);
    assertTrue(log.contains("the assembly plan was refused"), log);
    assertFalse(log.contains(PRIVATE), log);
  }

  @Test
  void recordsTheVersionTheCommandTheTimeAndTheEnd() throws IOException, InterruptedException {
    Outcome outcome = run("site", logs(), EARLY, PLAN.split(" ", -1));

    assertEquals(0, outcome.status(), outcome.err());
    String log = log(Path.of(logs()));
    String java = " started (Java " + Runtime.version() + ", ";
    assertTrue(log.contains("ae " + ToolVersion.current() + java), log);
    assertTrue(log.contains("command: ae plan\n"), log);
    assertTrue(log.contains("ended with status 0 (FINISHED) after 1500 ms"), log);
  }

  @Test
  void explainsARefusalWithoutQuotingTheDesign() throws IOException, InterruptedException {
    Path site = world("site");
    Files.writeString(site.resolve("bay/floor.ae"), "box " + PRIVATE + " {\n  " + PRIVATE + "\n");
    Outcome outcome = runIn(site, logs(), EARLY, PLAN.split(" ", -1));

    assertEquals(1, outcome.status(), outcome.err());
    assertTrue(outcome.out().contains(PRIVATE), outcome.out() + outcome.err());
    String log = log(Path.of(logs()));
    assertTrue(log.matches("(?s).*refused: AE\\d{4} [a-z_]+ at bay/floor\\.ae:\\d+:\\d+\n.*"), log);
    assertFalse(log.contains(PRIVATE), log);
  }

  @Test
  void logsTheFirstFindingsOfManyAndCountsTheRest() throws IOException, InterruptedException {
    Path site = world("site");
    var design = new StringBuilder();
    for (int i = 0; i < 25; i++) {
      design.append("cells c").append(i).append(" { ").append(PRIVATE).append(" = 1 }\n");
    }
    Files.writeString(site.resolve("bay/floor.ae"), design);
    Outcome outcome = runIn(site, logs(), EARLY, ("--json " + PLAN).split(" ", -1));

    int printed = outcome.out().split("\"cause\":", -1).length - 1;
    assertTrue(printed > 20, outcome.out());
    String log = log(Path.of(logs()));
    assertEquals(20, log.split("refused: AE", -1).length - 1, log);
    assertTrue(log.contains("refused: and " + (printed - 20) + " more findings\n"), log);
  }

  @Test
  void keepsWhatWasTypedOut() throws IOException, InterruptedException {
    String unknown = "plan --assembly " + PRIVATE + INPUTS;
    Outcome assembly = run("a", logs(), EARLY, unknown.split(" ", -1));
    Outcome option = run("b", logs(), EARLY, "plan", "--" + PRIVATE);

    assertEquals(1, assembly.status(), assembly.err());
    assertEquals(2, option.status(), option.err());
    String log = log(Path.of(logs()));
    assertTrue(log.contains("ended with status 2 (USAGE)"), log);
    assertEquals(2, log.split("refused: ", -1).length - 1, log);
    assertEquals(2, log.split("command: ae plan\n", -1).length - 1, log);
    assertFalse(log.contains(PRIVATE), log);
  }

  @Test
  void explainsAFailureWithItsStackTrace() throws IOException, InterruptedException {
    Path site = world("site");
    // A file where the directory of the plans belongs.
    Files.writeString(site.resolve(".ae-world/plans"), "");
    Outcome outcome = runIn(site, logs(), EARLY, PLAN.split(" ", -1));

    String log = log(Path.of(logs()));
    assertEquals(4, outcome.status(), outcome.err() + log);
    String failure =
        "failed: org\\.assemblyengine\\.engine\\.core\\.EngineIoException: "
            + "[a-z ]+ failed: [A-Za-z]+: \\.ae-world/plans[^ \n]*\n    at ";
    assertTrue(log.matches("(?s).*" + failure + ".*"), log);
    assertTrue(log.contains("at org.assemblyengine.engine.plan.PlanPublisher.publish("), log);
  }

  /// A fault can quote what it found in a damaged file.
  @Test
  void keepsTheContentOfADamagedPlanOut() throws IOException, InterruptedException {
    Path site = world("site");
    String[] plan = PLAN.split(" ", -1);
    assertEquals(0, runIn(site, logs(), EARLY, plan).status(), this::logged);
    Path manifest = site.resolve(".ae-world/plans/" + PlanHashTest.PLAN_ID + "/manifest.json");
    // The member comes first, so that the file stays in canonical order.
    String content = PRIVATE.replace('p', 'a');
    String valid = Files.readString(manifest);
    String damaged = valid.replaceFirst("\"info\":\\{", "\"info\":{\"" + content + "\":1,");
    assertNotEquals(valid, damaged);
    Files.writeString(manifest, damaged);
    Outcome outcome = runIn(site, logs(), EARLY, plan);

    assertEquals(3, outcome.status(), outcome.out() + outcome.err());
    String log = log(Path.of(logs()));
    assertTrue(log.contains("EngineFault: published-plan-is-its-id\n    at "), log);
    assertFalse(log.contains(content), log);
  }

  @Test
  void explainsARefusedSolveReviewWithoutQuotingIt() throws IOException, InterruptedException {
    Path site = world("site");
    var review = new Input("{\"" + PRIVATE + "\":1}\n", "");
    String line = "--json check-solve" + INPUTS;
    Outcome outcome = runWith(review, site, logs(), EARLY, line.split(" ", -1));

    assertEquals(1, outcome.status(), outcome.out() + outcome.err());
    String log = log(Path.of(logs()));
    assertTrue(
        log.contains(
            "refused: the solve review was refused: java.lang.IllegalArgumentException\n    at "),
        log);
    assertTrue(log.contains("SolveReviewRequest."), log);
    assertFalse(log.contains(PRIVATE), log);
  }

  @ParameterizedTest
  @ValueSource(strings = {"throw", "throw-in-session"})
  void explainsACrashWithItsStackTrace(String how) throws IOException, InterruptedException {
    Outcome without = run("without", "off", EARLY, how);
    assertEquals(without, run("site", logs(), EARLY, how));

    assertEquals(3, without.status(), without.err());
    String log = log(Path.of(logs()));
    assertTrue(log.contains("nothing caught this error, so the process ends: java.lang."), log);
    assertTrue(log.contains("LoggedRun.main(LoggedRun.java:"), log);
  }

  @Test
  void endsAChainOfCausesThatLeadsBackToItsStart() throws IOException, InterruptedException {
    assertEquals(3, run("site", logs(), EARLY, "throw").status());

    String log = log(Path.of(logs()));
    assertEquals(9, log.split("Caused by: ", -1).length - 1, log);
    assertFalse(log.contains(LoggedRun.MESSAGE), log);
  }

  @Test
  void explainsARefusedConversion() throws IOException, InterruptedException {
    Path site = Files.createDirectories(temp.resolve("original"));
    Path header = site.resolve("site.ae");
    Files.writeString(header, "site " + PRIVATE + " {\n  language = 1\n");
    Outcome preview = convert(site, "--preview");

    assertEquals(1, preview.status(), preview.err());
    assertTrue(preview.out().contains(PRIVATE), preview.out());
    String log = log(Path.of(logs()));
    assertTrue(log.matches("(?s).*refused: (site\\.ae: )?AE1001.*"), log);
    assertFalse(log.contains(PRIVATE), log);

    Files.writeString(
        header,
        "site hall { language = 1 dimension = \"minecraft:overworld\" "
            + "bounds = { min = [0,0,0] max = [1,1,1] } }");
    Files.writeString(
        Files.createDirectories(site.resolve(".ae/index")).resolve("pending.json"), "{}");
    assertEquals(1, convert(site, "--preview").status());
    assertTrue(log(Path.of(logs())).contains("refused: .ae/index/pending.json: "), this::logged);

    Outcome confirmed = convert(site, "--confirm", "0".repeat(64));
    assertEquals(1, confirmed.status(), confirmed.out() + confirmed.err());
    assertTrue(log(Path.of(logs())).contains("Preview changed. Review it again.\n"), this::logged);
  }

  /// What a reader says about a damaged receipt can name what is in it.
  @Test
  void keepsTheContentOfADamagedReceiptOut() throws IOException, InterruptedException {
    Path site = Files.createDirectories(temp.resolve("damaged"));
    Files.writeString(
        site.resolve("site.ae"),
        "site hall { language = 1 dimension = \"minecraft:overworld\" "
            + "bounds = { min = [0,0,0] max = [1,1,1] } }");
    String receipt = "receipts/r-000000000001";
    Path base = Path.of(System.getProperty("assembly.fixtureRoot"), "receipt/prepared", receipt);
    Path target = Files.createDirectories(site.resolve(receipt));
    Files.copy(base.resolve("request.json"), target.resolve("request.json"));
    String valid = Files.readString(base.resolve("receipt.json"));
    Files.writeString(
        target.resolve("receipt.json"),
        valid.replaceFirst("\\{", "{\"" + PRIVATE.replace('p', 'a') + "\":1,"));
    Outcome preview = convert(site, "--preview");

    assertEquals(1, preview.status(), preview.err());
    assertTrue(preview.out().contains(PRIVATE.replace('p', 'a')), preview.out());
    String log = log(Path.of(logs()));
    assertTrue(log.contains("receipts: its content cannot be used\n"), log);
    assertFalse(log.contains(PRIVATE.replace('p', 'a')), log);
  }

  private Outcome convert(Path site, String... options) throws IOException, InterruptedException {
    var arguments = new ArrayList<>(List.of("world", "convert", "--assembly", "bay"));
    arguments.addAll(List.of(options));
    return runIn(site, logs(), EARLY, arguments.toArray(String[]::new));
  }

  @Test
  void explainsAFailedSolverWithoutWhatItSaid() throws IOException, InterruptedException {
    Path site = Files.createDirectories(temp.resolve("solve"));
    TransportJobSite.installWorld(site, WorkerListFixtures.Variant.SOLVE, "transport track {}\n");
    Files.writeString(site.resolve("solve-fail"), "");
    Outcome outcome =
        runIn(
            site,
            logs(),
            EARLY,
            "--json solve bay.track --component fixture.transport --solver route".split(" ", -1));

    assertEquals(1, outcome.status(), outcome.out() + outcome.err());
    assertTrue(outcome.out().contains("fixture failure"), outcome.out());
    String log = log(Path.of(logs()));
    assertTrue(log.contains("running as the standalone child process\n"), log);
    assertTrue(
        log.contains("the solver or the survey failed: java.lang.IllegalStateException\n    at "),
        log);
    assertTrue(log.contains("SolveTools."), log);
    assertFalse(log.contains("fixture failure"), log);
  }

  /// The solver ends well, and what it solved no longer fits the world that was edited meanwhile.
  @Test
  void explainsASolveThatWasRefusedAfterItsSolver() throws IOException, InterruptedException {
    Path site = Files.createDirectories(temp.resolve("solve"));
    TransportJobSite.installWorld(site, WorkerListFixtures.Variant.SOLVE, "transport track {}\n");
    Files.writeString(site.resolve("solve-done"), "");
    Path hold = Files.writeString(site.resolve("solve-hold"), "");
    var edit =
        CompletableFuture.runAsync(() -> {
          try {
            while (Files.notExists(site.resolve("solve-waiting"))) Thread.sleep(20);
            Files.writeString(
                site.resolve("bay/extra.ae"), "box " + PRIVATE + " {\n  " + PRIVATE + "\n");
            Files.delete(hold);
          } catch (IOException | InterruptedException failure) {
            throw new IllegalStateException(failure);
          }
        });
    Outcome outcome =
        runIn(
            site,
            logs(),
            EARLY,
            "--json solve bay.track --component fixture.transport --solver route".split(" ", -1));
    assertTrue(edit.isDone(), outcome.toString());
    edit.join();

    assertEquals(1, outcome.status(), outcome.out() + outcome.err());
    String log = log(Path.of(logs()));
    String line =
        "refused: the solved result cannot be offered for review:"
            + " java.lang.IllegalArgumentException\n    at ";
    assertTrue(log.contains(line), log);
    assertTrue(log.contains("SolveAcceptance."), log);
    assertFalse(log.contains(PRIVATE), log);
  }

  /// The solver ends well, and its result cannot be kept.
  @Test
  void explainsASolvedResultThatCannotBeUsed() throws IOException, InterruptedException {
    Path site = Files.createDirectories(temp.resolve("solve"));
    TransportJobSite.installWorld(site, WorkerListFixtures.Variant.SOLVE, "transport track {}\n");
    Files.writeString(site.resolve("solve-collide"), "");
    Outcome outcome =
        runIn(
            site,
            logs(),
            EARLY,
            "--json solve bay.track --component fixture.transport --solver route".split(" ", -1));

    assertEquals(1, outcome.status(), outcome.out() + outcome.err());
    assertTrue(outcome.out().contains("cannot stage solution"), outcome.out());
    String log = log(Path.of(logs()));
    assertTrue(
        log.contains(
            "the solver or the survey failed: java.lang.IllegalArgumentException\n    at "),
        log);
    assertTrue(log.contains("WorkerResult."), log);
  }

  @Test
  void explainsAFailedRequestWithoutTheAddress() throws IOException, InterruptedException {
    Path site = world("site");
    int closed;
    try (var socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      closed = socket.getLocalPort();
    }
    // The key is the base point of the curve, since nothing is ever signed with it.
    Files.writeString(
        site.resolve("distribution.json"),
        "{\"index\":\"http://127.0.0.1:%d/%s/\",\"keys\":[\"58%s\"]}"
            .formatted(closed, PRIVATE, "66".repeat(31)));
    Outcome outcome =
        runIn(
            site,
            logs(),
            EARLY,
            "component add sample.chime --distribution distribution.json".split(" ", -1));

    assertEquals(4, outcome.status(), outcome.out() + outcome.err());
    assertTrue((outcome.out() + outcome.err()).contains(PRIVATE), outcome.toString());
    String log = log(Path.of(logs()));
    assertTrue(
        log.matches("(?s).*EngineIoException: requesting the server failed: [A-Za-z]+\n    at .*"),
        log);
    assertFalse(log.contains(PRIVATE), log);
    assertFalse(log.contains("127.0.0.1"), log);
  }

  @Test
  void explainsAFailedRegistrationWithoutWhatItSaid() throws IOException, InterruptedException {
    Path site = Files.createDirectories(temp.resolve("solve"));
    TransportJobSite.installWorld(site, WorkerListFixtures.Variant.SOLVE, "transport track {}\n");
    Files.writeString(site.resolve("solve-fail-registration"), "");
    Outcome outcome =
        runIn(
            site,
            logs(),
            EARLY,
            "--json solve bay.track --component fixture.transport --solver route".split(" ", -1));

    assertEquals(1, outcome.status(), outcome.out() + outcome.err());
    String log = log(Path.of(logs()));
    assertTrue(log.contains("failed: java.lang.IllegalStateException\n    at "), log);
    assertTrue(log.contains("SolveTools.register("), log);
    assertFalse(log.contains("fixture failure"), log);
  }

  /// An exception and an error, which end the command on different ways.
  @ParameterizedTest
  @CsvSource({
    "refusing, failed: java.lang.IllegalStateException",
    "broken, 'nothing caught this error, so the process ends: java.lang.AssertionError'"
  })
  void explainsAFailedLowererWithoutWhatItSaid(String kind, String line, @TempDir Path classes)
      throws IOException, InterruptedException {
    Path site = Files.createDirectories(temp.resolve("lowerer"));
    MachineFailureProcessTest.writeSite(site, kind, MachineFailureProcessTest.jar(classes));
    String plan = "plan --assembly bay --snapshot bda5 --registry 505d";
    Outcome outcome = runIn(site, logs(), EARLY, plan.split(" ", -1));

    assertEquals(3, outcome.status(), outcome.out() + outcome.err());
    assertTrue((outcome.out() + outcome.err()).contains("a broken invariant"), outcome.toString());
    String log = log(Path.of(logs()));
    assertTrue(log.contains(line + "\n    at "), log);
    assertTrue(log.contains("fixture.faults.Entry$"), log);
    assertFalse(log.contains("a broken invariant"), log);
  }

  @Test
  void explainsARunThatItsTimeLimitEnded() throws IOException, InterruptedException {
    Path site = PlanTimeLimitTest.site("timed-out", temp.resolve("timed-out"));
    Outcome outcome =
        runIn(
            site,
            logs(),
            EARLY,
            "plan --assembly bay --snapshot bda5 --registry 505d --time-limit 1s".split(" ", -1));

    assertEquals(5, outcome.status(), outcome.err());
    String log = log(Path.of(logs()));
    assertTrue(log.contains("refused: the time limit ran out before the plan was decided\n"), log);
  }

  @Test
  void leavesTheRepliesOfABatchAlone() throws IOException, InterruptedException {
    Path first = world("first");
    Path second = world("second");
    String broken = "box " + PRIVATE + " {\n  " + PRIVATE + "\n";
    for (Path site : List.of(first, second)) {
      Files.writeString(site.resolve("bay/floor.ae"), broken);
    }
    Outcome without = runWith(batch(first), first, "off", EARLY, "batch");
    Outcome logged = runWith(batch(second), second, logs(), EARLY, "batch");

    assertEquals(without, logged);
    assertTrue(logged.out().contains(PRIVATE), logged.toString());
    String log = log(Path.of(logs()));
    assertTrue(log.contains("command: ae plan\n"), log);
    assertTrue(log.contains("refused: AE"), log);
    assertTrue(log.contains("request ended with status 1\n"), log);
    assertTrue(log.contains("refused: a batch session does not run this command\n"), log);
    assertTrue(log.contains("refused: a line of the batch session is not a request\n"), log);
    assertFalse(log.contains(PRIVATE), log);
  }

  /// A request that the design refuses, one for a command that a session does not run, and a line
  /// that is no request.
  private static Input batch(Path site) {
    String lines =
        request("1", site, PLAN) + request("2", site, "verify " + PRIVATE) + "no request\n";
    return new Input(lines, "invalid request");
  }

  private static String request(String id, Path site, String line) {
    String words = "\"" + String.join("\",\"", line.split(" ", -1)) + "\"";
    String folder = JsonPaths.inString(site.toString());
    return "{\"id\":\"" + id + "\",\"site\":\"" + folder + "\",\"args\":[" + words + "]}\n";
  }

  @ParameterizedTest
  @ValueSource(strings = {"lsp", "serve"})
  void leavesTheMessagesOfASessionAlone(String command) throws IOException, InterruptedException {
    Path site = world("session").toRealPath();
    String messages =
        frame(WorkerListFixtures.initialize(site, ""))
            + frame("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"shutdown\"}")
            + frame("{\"jsonrpc\":\"2.0\",\"method\":\"exit\"}");
    var input = new Input(messages, "\"id\":2");
    Outcome without = runWith(input, site, "off", EARLY, command);
    Outcome logged = runWith(input, site, logs(), EARLY, command);

    assertEquals(0, without.status(), without.toString());
    assertTrue(without.out().startsWith("Content-Length: "), without.toString());
    assertEquals(without, logged);
    String log = log(Path.of(logs()));
    assertTrue(log.contains("command: ae " + command + "\n"), log);
    assertEquals(command.equals("serve"), log.contains("started the compile process "), log);
  }

  @ParameterizedTest
  @CsvSource({
    "lsp, '\"bay\"', 'the client has another world, assembly or format'",
    "serve, '\"bay\"', 'The selected world or assembly differs from the inspection.'",
    "lsp, '\"rootUri\"', 'the parameters are not valid'",
    "serve, '\"rootUri\"', 'the parameters are not valid'"
  })
  void explainsASessionThatWasRefused(String command, String replaced, String reason)
      throws IOException, InterruptedException {
    Path site = world("session").toRealPath();
    String initialize =
        WorkerListFixtures.initialize(site, "").replace(replaced, "\"" + PRIVATE + "\"");
    String early = "{\"jsonrpc\":\"2.0\",\"id\":0,\"method\":\"" + PRIVATE + "\"}";
    String exit = "{\"jsonrpc\":\"2.0\",\"method\":\"exit\"}";
    var input =
        new Input(
            frame("{" + PRIVATE) + frame(early) + frame(initialize) + frame(exit), "\"id\":1");
    Outcome without = runWith(input, site, "off", EARLY, command);
    Outcome logged = runWith(input, site, logs(), EARLY, command);

    assertEquals(1, without.status(), without.toString());
    assertEquals(without, logged);
    String log = log(Path.of(logs()));
    assertTrue(log.contains("refused a message that is not JSON\n"), log);
    assertTrue(log.contains("refused a request that came before the session started\n"), log);
    assertTrue(log.contains("refused to start the session: " + reason), log);
    assertFalse(log.contains(PRIVATE), log);
  }

  /// The language server opens the world itself, so it can refuse a broken one.
  @Test
  void explainsASessionThatABrokenWorldRefused() throws IOException, InterruptedException {
    Path site = world("session").toRealPath();
    Files.writeString(site.resolve("world.ae"), "world " + PRIVATE + " {\n");
    var input = new Input(frame(WorkerListFixtures.initialize(site, "")), "\"id\":1");
    Outcome outcome = runWith(input, site, logs(), EARLY, "lsp");

    String log = log(Path.of(logs()));
    String line = "refused to start the session: the world cannot be opened: AE\\d{4}\n";
    assertTrue(log.matches("(?s).*" + line + ".*"), outcome + log);
    assertFalse(log.contains(PRIVATE), log);
  }

  private static String frame(String body) {
    return "Content-Length: " + body.length() + "\r\n\r\n" + body;
  }

  @ParameterizedTest
  @ValueSource(strings = {"compile", "worker", "standalone"})
  void namesTheRoleOfAChildProcess(String role) throws IOException, InterruptedException {
    Path site = world("site");
    Outcome without = runIn(site, "off", EARLY, LoggedRun.CHILD, role);

    assertEquals(without, runIn(site, logs(), EARLY, LoggedRun.CHILD, role));
    assertTrue(
        log(Path.of(logs())).contains("running as the " + role + " child process\n"), this::logged);
  }

  /// The log for the message of a failed assertion.
  private String logged() {
    try {
      return log(Path.of(logs()));
    } catch (IOException failure) {
      return failure.toString();
    }
  }

  private String logs() {
    return temp.resolve("logs").toString();
  }

  private Path world(String name) throws IOException {
    Path site = temp.resolve(name).resolve("site");
    PlanHashTest.oneBoxWorld(site);
    return site;
  }

  private Outcome run(String name, String logs, String time, String... arguments)
      throws IOException, InterruptedException {
    return runIn(world(name), logs, time, arguments);
  }

  /// Runs `ae` in the world in a process of its own, as logging starts once for each process.
  private Outcome runIn(Path site, String logs, String time, String... arguments)
      throws IOException, InterruptedException {
    return runWith(new Input("", ""), site, logs, time, arguments);
  }

  /// What a command reads, and the text of its last reply. Its input stays open until that reply,
  /// as the end of the input ends a session at once.
  private record Input(String text, String lastReply) {}

  /// Runs `ae` as [#runIn] does, with the input.
  private Outcome runWith(Input input, Path site, String logs, String time, String... arguments)
      throws IOException, InterruptedException {
    var command = LoggedRun.command();
    command.addAll(List.of(logs, time));
    command.addAll(List.of(arguments));
    Path out = Files.createTempFile(temp, "out", "");
    Path err = Files.createTempFile(temp, "err", "");
    Process process =
        new ProcessBuilder(command)
            .directory(site.toFile())
            .redirectOutput(out.toFile())
            .redirectError(err.toFile())
            .start();
    try {
      try (var in = process.getOutputStream()) {
        in.write(input.text().getBytes(StandardCharsets.UTF_8));
        in.flush();
        while (process.isAlive() && !Files.readString(out).contains(input.lastReply())) {
          Thread.sleep(20);
        }
      }
      assertTrue(process.waitFor(60, TimeUnit.SECONDS), "the command did not end");
    } finally {
      process.destroyForcibly();
    }
    return new Outcome(
        process.exitValue(), Files.readString(out), Files.readString(err), files(site));
  }

  /// The content of every file below the folder, by its path with `/` on every system.
  static Map<String, String> files(Path folder) throws IOException {
    var files = new TreeMap<String, String>();
    try (var walk = Files.walk(folder)) {
      for (Path file : walk.filter(Files::isRegularFile).toList()) {
        String path = folder.relativize(file).toString().replace(File.separatorChar, '/');
        files.put(path, HexFormat.of().formatHex(Files.readAllBytes(file)));
      }
    }
    return files;
  }

  private static String log(Path folder) throws IOException {
    var text = new StringBuilder();
    try (var files = Files.list(folder)) {
      for (Path file : files.sorted().toList()) {
        text.append(Files.readString(file, StandardCharsets.UTF_8));
      }
    }
    return text.toString();
  }
}
