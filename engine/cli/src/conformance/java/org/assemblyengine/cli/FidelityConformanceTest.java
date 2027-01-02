package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.apply.JsonPaths;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/// Runs every case of `engine/conformance/fixtures/fidelity` through `ae apply` against two sync
/// mods, a sandbox and a live server, that share one script: each request must be the next exchange
/// of the case's `exchanges.txt`, on that server, with that method, path, query and body and that
/// server's key, and gets that exchange's answer, or loses its connection. Then it checks the exit
/// status, standard error, the standard output, the findings it prints against `findings.txt`, and
/// the files the world holds, the records under `.ae-world/fidelity/` byte for byte. It enumerates
/// the directory, so a new case is run without being listed, and it fails when the directory holds
/// none.
class FidelityConformanceTest {
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final Path CASES = FIXTURES.resolve("fidelity");
  // The site a case starts from unless its `site.base` names another.
  private static final String SITE = "plan-directory/chest-payload";
  private static final String SERVERS =
      """
      {"live":{"key":"live-key","port":{live},"sandbox":false,"sites":["{site}"]},\
      "sandbox":{"key":"sandbox-key","port":{sandbox},"sandbox":true,"sites":["{site}"]}}
      """;
  private static final String SITE_RECORDS = ".ae/fidelity/";
  private static final String RECORDS = ".ae-world/fidelity/";
  private static final String NONE = "-";
  private static final String LOST = "lost";
  private static final String COMMAND = "command.txt";
  private static final String DRY_RUN = "--dry-run";
  private static final int PASSED = 0;
  private static final int REFUSED = 1;
  private static final int IO_FAILURE = 4;
  private static final Pattern FINDING =
      Pattern.compile("(AE\\d{4}) ([a-z_]+)(?: at ([^:]+))?: .*");
  // The one line an I/O failure prints to standard error (`Lines`).
  private static final Pattern FAILURE_LINE = Pattern.compile("io failure .+: .+\n");

  @TestFactory
  Stream<DynamicTest> everyCase() throws IOException {
    List<Path> cases;
    try (Stream<Path> entries = Files.list(CASES)) {
      cases =
          entries
              .filter(Files::isDirectory)
              .filter(path -> !List.of("answers", "sites").contains(path.getFileName().toString()))
              .sorted()
              .toList();
    }

    assertFalse(cases.isEmpty(), "the fidelity fixtures hold no case");
    return cases.stream()
        .map(directory -> dynamicTest(directory.getFileName().toString(), () -> run(directory)));
  }

  @Test
  void restoresTheRunWhenTheWaitForALookupIsInterrupted() throws IOException {
    interruptedInsteadOfLost("follow-lost");
  }

  @Test
  void restoresADoneRunWhenTheWaitForTheReadbackIsInterrupted() throws IOException {
    interruptedInsteadOfLost("readback-lost");
  }

  @Test
  void sendsNothingMoreWhenTheWaitForACleanupLookupIsInterrupted() throws IOException {
    interruptedInsteadOfLost("cleanup-lost");
  }

  // A case with one lost answer, run without that exchange, with the apply interrupted instead in
  // the wait that comes before the request. `exchanges.txt` scripts only answers, so this is the
  // other I/O failure of a sample: the apply must send the rest of the case's
  // requests and nothing else, fail as for the lost answer, leave the interrupt set, and write no
  // record.
  private void interruptedInsteadOfLost(String name) throws IOException {
    Path directory = CASES.resolve(name);
    List<Exchange> all = exchanges(directory);
    List<Integer> lost =
        IntStream.range(0, all.size()).filter(i -> all.get(i).lost()).boxed().toList();
    assertEquals(1, lost.size(), "the lost exchanges of " + name);
    int at = lost.getFirst();
    assertTrue(at > 0, "an exchange comes before the lost one");
    var script = new ArrayList<>(all);
    script.remove(at);
    Path work = Files.createTempDirectory("fidelity-case");
    try (var mods = new Mods(script, at - 1, Thread.currentThread())) {
      var fixture = start(directory, work, mods);
      CaseFiles.Run run = CaseFiles.run(fixture.arguments(), work);
      boolean interrupted = Thread.interrupted();

      String printed = run.out();
      String errors = run.err();
      assertEquals(List.of(), mods.unexpected(), "requests the case does not script: " + errors);
      assertEquals(script.size(), mods.answered(), "exchanges answered: " + errors);
      assertEquals(IO_FAILURE, run.status(), "exit status of an I/O failure: " + printed);
      assertTrue(FAILURE_LINE.matcher(errors).matches(), "stderr: " + errors);
      assertEquals("", printed, "stdout");
      assertTrue(interrupted, "the interrupt is left set");
      assertFalse(Files.exists(work.resolve(RECORDS)), "no record of a sample that did not pass");
      fixture.checkFiles(work);
    } finally {
      CaseFiles.delete(work);
    }
  }

  private void run(Path directory) throws IOException {
    List<Exchange> exchanges = exchanges(directory);
    boolean lost = exchanges.stream().anyMatch(Exchange::lost);
    Path work = Files.createTempDirectory("fidelity-case");
    try (var mods = new Mods(exchanges, -1, null)) {
      var fixture = start(directory, work, mods);
      boolean dryRun = fixture.arguments().contains(DRY_RUN);
      CaseFiles.Run run = CaseFiles.run(fixture.arguments(), work);

      String printed = run.out();
      String errors = run.err();
      assertEquals(List.of(), mods.unexpected(), "requests the case does not script: " + printed);
      assertEquals(exchanges.size(), mods.answered(), "exchanges answered: " + printed);
      if (lost) {
        assertEquals(IO_FAILURE, run.status(), "exit status of an I/O failure: " + errors);
        assertTrue(FAILURE_LINE.matcher(errors).matches(), "stderr: " + errors);
      } else {
        // A dry run that skips step 7 passes, and any other case refuses.
        assertEquals(dryRun ? PASSED : REFUSED, run.status(), "exit status: " + errors);
        assertEquals("", errors, "stderr");
      }
      assertEquals(
          fixture.output(CaseFiles.text(directory.resolve("stdout.txt"))), printed, "stdout");
      // A dry run that passes prints no finding, only the line that it passed.
      assertEquals(
          CaseFiles.lines(directory.resolve("findings.txt")).stream().map(fixture::output).toList(),
          dryRun ? List.of() : findings(printed),
          "findings");
      fixture.checkFiles(work);
    } finally {
      CaseFiles.delete(work);
    }
  }

  /// The world command and complete expected files for one case. Sampling keys depend on the family
  /// and tick. Only the plan place, record place and successful dry-run line change, so the wire
  /// script and record bytes stay exact.
  private record Fixture(
      String original, String selected, List<String> arguments, Map<String, byte[]> expected) {
    String output(String text) {
      return text.replace(".ae/plans/" + original, ".ae-world/plans/" + selected)
          .replace(SITE_RECORDS, RECORDS)
          .replace("dry run passed: " + original, "dry run passed: " + selected);
    }

    void checkFiles(Path work) throws IOException {
      CaseFiles.assertSameFiles(expected, CaseFiles.read(work));
    }
  }

  // The arguments after `ae`: the case's own, or the apply of the site's plan to the sandbox.
  private static List<String> command(Path directory, String original) throws IOException {
    Path file = directory.resolve(COMMAND);
    if (Files.exists(file)) {
      return CaseFiles.lines(file);
    }
    return List.of("apply", original, "--servers", "servers.json", "--server", "sandbox");
  }

  // Convert the clean base before staging a changed lock or a deliberately invalid record.
  private Fixture start(Path directory, Path work, Mods mods) throws IOException {
    Path base = directory.resolve("site.base");
    String site = Files.exists(base) ? CaseFiles.text(base).strip() : SITE;
    CaseFiles.copy(FIXTURES.resolve(site), work);
    String original = plan(work);
    var arguments = new ArrayList<>(command(directory, original));
    assertEquals(original, arguments.get(1), "fixture plan");
    var overlay = blockPacks(work);
    if (Files.isDirectory(directory.resolve("site"))) {
      overlay.putAll(CaseFiles.read(directory.resolve("site")));
    }
    var history = WorldHistoryCases.install(work);
    var publication = history.prepareApply(original, overlay);
    checkInputs(work, overlay);
    var layout = WorldLayout.open(work);
    String selected = WorldPlanCases.expectedId(layout, history.original());
    assertEquals(selected, publication.selector(original), "world plan");
    assertFalse(original.equals(selected), "the active plan has a new identity");
    arguments.set(1, selected);
    var expected = history.expected(history.original());
    WorldPlanCases.check(layout, history.original(), CaseFiles.read(work));
    String servers =
        SERVERS
            .replace("{site}", JsonPaths.inString(work.toString()))
            .replace("{sandbox}", Integer.toString(mods.port("sandbox")))
            .replace("{live}", Integer.toString(mods.port("live")));
    Files.writeString(work.resolve("servers.json"), servers, StandardCharsets.UTF_8);
    expected.put("servers.json", servers.getBytes(StandardCharsets.UTF_8));
    expected.keySet().removeIf(name -> name.startsWith(RECORDS));
    Path records = directory.resolve("fidelity");
    if (Files.isDirectory(records)) {
      CaseFiles.read(records).forEach((name, bytes) -> expected.put(RECORDS + name, bytes));
    }
    if (!arguments.contains(DRY_RUN)) expected.put(WorldHistoryCases.LOCK, new byte[0]);
    return new Fixture(original, selected, arguments, expected);
  }

  // Check the staged inputs against the fixture itself, including noncanonical bytes and
  // the file that makes a record path a directory.
  private static void checkInputs(Path work, Map<String, byte[]> overlay) throws IOException {
    for (var input : overlay.entrySet()) {
      String path = input.getKey();
      String target = path.equals("ae.lock") ? "world.lock" : path.replace(".ae/", ".ae-world/");
      assertArrayEquals(input.getValue(), Files.readAllBytes(work.resolve(target)), target);
    }
  }

  // The fixtures include packs whose entry classes must never run during apply. Conversion
  // inspects source components, so install the exact pack bytes only after that inspection.
  private static Map<String, byte[]> blockPacks(Path work) throws IOException {
    var overlay = new TreeMap<String, byte[]>();
    Path lock = work.resolve("ae.lock");
    if (Files.exists(lock)) {
      overlay.put("ae.lock", Files.readAllBytes(lock));
      Files.delete(lock);
    }
    Path components = work.resolve(".ae/components");
    if (Files.isDirectory(components)) {
      CaseFiles.read(components)
          .forEach((name, bytes) -> overlay.put(".ae/components/" + name, bytes));
      CaseFiles.delete(components);
    }
    return overlay;
  }

  // The printed finding lines as `findings.txt` lists them: code, cause, path or `-`, and `-`,
  // since no finding of an apply has a line and column.
  private static List<String> findings(String printed) {
    var findings = new ArrayList<String>();
    for (String line : printed.lines().toList()) {
      Matcher finding = FINDING.matcher(line);
      assertTrue(finding.matches(), "a finding line: " + line);
      String place = finding.group(3) == null ? NONE : finding.group(3);
      findings.add(finding.group(1) + " " + finding.group(2) + " " + place + " " + NONE);
    }
    return findings;
  }

  // The one plan of the site.
  private static String plan(Path work) throws IOException {
    try (Stream<Path> plans = Files.list(work.resolve(".ae/plans"))) {
      List<String> names = plans.map(path -> path.getFileName().toString()).toList();
      assertEquals(1, names.size(), "plans of the site");
      return names.getFirst();
    }
  }

  /// One line of `exchanges.txt`: the request a server must receive next and its answer.
  ///
  /// @param server `sandbox` or `live`
  /// @param request the method and the path with its query
  /// @param body the text the request must carry
  /// @param lost whether the connection loses the answer, which then has no status or body
  /// @param status the answer's status
  /// @param answer the answer's body
  private record Exchange(
      String server, String request, String body, boolean lost, int status, String answer) {
    boolean matches(Request received) {
      return server.equals(received.server())
          && request.equals(received.target())
          && StandardCharsets.UTF_8.encode(body).equals(received.body())
          && ("Bearer " + server + "-key").equals(received.authorization());
    }
  }

  /// The request as received, including the raw query and the body bytes.
  private record Request(String server, String target, ByteBuffer body, String authorization) {
    static Request read(String server, HttpExchange exchange) throws IOException {
      String query = exchange.getRequestURI().getRawQuery();
      String target =
          exchange.getRequestMethod()
              + " "
              + exchange.getRequestURI().getRawPath()
              + (query == null ? "" : "?" + query);
      return new Request(
          server,
          target,
          ByteBuffer.wrap(exchange.getRequestBody().readAllBytes()).asReadOnlyBuffer(),
          exchange.getRequestHeaders().getFirst("Authorization"));
    }

    String retryKey() {
      return server + " " + target;
    }

    String describe() {
      return retryKey()
          + " "
          + authorization
          + " "
          + StandardCharsets.UTF_8.decode(body.duplicate());
    }
  }

  /// The answer and whether completing it should arm the interruption of the next wait.
  private record Reply(int status, String body, boolean lost, boolean interrupt) {
    private static final Reply DISCONNECTED = new Reply(0, "", true, false);
    private static final Reply UNEXPECTED = new Reply(404, "", false, false);

    void send(HttpExchange exchange) throws IOException {
      if (lost) {
        // Advertise one byte and close before writing it, so the client sees a truncated answer.
        exchange.sendResponseHeaders(HttpURLConnection.HTTP_OK, 1);
        exchange.close();
        return;
      }
      byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
      exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
      try (OutputStream out = exchange.getResponseBody()) {
        out.write(bytes);
      }
    }
  }

  private static List<Exchange> exchanges(Path directory) throws IOException {
    var exchanges = new ArrayList<Exchange>();
    for (String line : CaseFiles.lines(directory.resolve("exchanges.txt"))) {
      String[] parts = line.split(" ", -1);
      assertEquals(6, parts.length, "an exchange line: " + line);
      boolean lost = parts[4].equals(LOST);
      exchanges.add(
          new Exchange(
              parts[0],
              parts[1] + " " + parts[2],
              file(parts[3]),
              lost,
              lost ? 0 : Integer.parseInt(parts[4]),
              file(parts[5])));
    }
    return exchanges;
  }

  // A body named relative to the fixtures directory, or none.
  private static String file(String name) throws IOException {
    return name.equals(NONE) ? "" : Files.readString(CASES.resolve(name), StandardCharsets.UTF_8);
  }

  /// The two mods on free ports of 127.0.0.1, which answer the exchanges of one case in order
  /// across both, and answer 404 to any request that is not the next one, which they record.
  private static final class Mods implements AutoCloseable {
    private static final Duration WAIT = Duration.ofSeconds(10);

    private final List<Exchange> exchanges;
    private final Map<String, HttpServer> servers = new TreeMap<>();
    private final List<String> unexpected = new ArrayList<>();
    private final int interruptAfter;
    private final Thread apply;
    private int next;
    // The server and request of a GET whose answer was lost. Java's HTTP client sends an
    // idempotent request whose answer was cut short once more on its own, so the mods lose that
    // one copy too. A POST is never sent again, so its copy would be unexpected.
    private String resent;

    /// Mods that answer `exchanges`. After answering the exchange at index `interruptAfter`, they
    /// interrupt the `apply` thread once it waits before its next request; -1 interrupts nothing.
    Mods(List<Exchange> exchanges, int interruptAfter, Thread apply) throws IOException {
      this.exchanges = List.copyOf(exchanges);
      this.interruptAfter = interruptAfter;
      this.apply = apply;
      for (String name : List.of("live", "sandbox")) {
        HttpServer server =
            HttpServer.create(
                new InetSocketAddress(InetAddress.getByAddress(new byte[] {127, 0, 0, 1}), 0), 0);
        server.createContext("/", exchange -> answer(name, exchange));
        server.start();
        servers.put(name, server);
      }
    }

    private void answer(String name, HttpExchange exchange) throws IOException {
      Reply reply = nextReply(Request.read(name, exchange));
      reply.send(exchange);
      if (reply.interrupt()) {
        interruptWhenWaiting();
      }
    }

    /// Both servers share one cursor. A retry of a lost GET consumes no scripted exchange.
    private synchronized Reply nextReply(Request request) {
      if (request.retryKey().equals(resent)) {
        resent = null;
        return Reply.DISCONNECTED;
      }
      Exchange expected = next < exchanges.size() ? exchanges.get(next) : null;
      if (!unexpected.isEmpty() || expected == null || !expected.matches(request)) {
        unexpected.add("exchange " + (next + 1) + ": " + request.describe());
        return Reply.UNEXPECTED;
      }
      int answered = next++;
      if (expected.lost()) {
        if (request.target().startsWith("GET ")) {
          resent = request.retryKey();
        }
        return Reply.DISCONNECTED;
      }
      return new Reply(expected.status(), expected.answer(), false, answered == interruptAfter);
    }

    // Interrupts the apply thread once it is in the pause between two requests, so that the
    // interrupt never lands in a request.
    private void interruptWhenWaiting() throws IOException {
      long deadline = System.nanoTime() + WAIT.toNanos();
      try {
        while (!waiting()) {
          if (System.nanoTime() > deadline) {
            throw new IOException("the apply never waited");
          }
          Thread.sleep(5);
        }
      } catch (InterruptedException e) {
        throw new IOException(e);
      }
      apply.interrupt();
    }

    private boolean waiting() {
      return Stream.of(apply.getStackTrace())
          .anyMatch(frame ->
              frame.getClassName().endsWith("Submission") && frame.getMethodName().equals("pause"));
    }

    int port(String name) {
      return servers.get(name).getAddress().getPort();
    }

    synchronized int answered() {
      return next;
    }

    synchronized List<String> unexpected() {
      return List.copyOf(unexpected);
    }

    @Override
    public void close() {
      servers.values().forEach(server -> server.stop(0));
    }
  }
}
