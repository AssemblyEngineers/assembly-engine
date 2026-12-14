package org.assemblyengine.build.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;

/// Exercises the complete turn driver with an independently scripted subprocess.
class LspRuntimeReplayTest {
  private static final long SERVE_REPLAY_TIMEOUT_SECONDS = 5;
  private static final Path ENGINE = Path.of(System.getProperty("assembly.engineDir"));
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));

  @TempDir Path temporary;

  @Test
  void pinsCompileAndWorkerLaunchesSeparately() throws Exception {
    var front =
        List.of(
            "java",
            "--module-path",
            "modules",
            "--module",
            "cli/main",
            "serve",
            "--snapshot",
            "abc");
    var compile =
        List.of(
            "java",
            "--module-path",
            "modules",
            "--module",
            "org.assemblyengine.cli/org.assemblyengine.cli.ServeChild",
            "compile",
            "--snapshot",
            "abc");
    var worker =
        List.of(
            "java",
            "--add-modules",
            "ALL-DEFAULT",
            "--enable-native-access=org.assemblyengine.cli",
            "--module-path",
            "modules",
            "--module",
            "org.assemblyengine.cli/org.assemblyengine.cli.ServeChild",
            "worker");
    assertEquals(List.of(compile, worker), LspRuntimeReplay.compileChild(front, true).commands());
    assertEquals(List.of(compile), LspRuntimeReplay.compileChild(front, false).commands());
    var wrong =
        List.of(
            "java",
            "--add-modules",
            "ALL-DEFAULT",
            "--enable-native-access=org.assemblyengine.cli",
            "--module-path",
            "modules",
            "--module",
            "org.assemblyengine.cli/org.assemblyengine.cli.ServeChild",
            "other");
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new LspOperationObserver.DescendantLaunch(
                "caller", "org.assemblyengine.cli.ServeChild", List.of(wrong)));
  }

  @Test
  void replaysLifecycleAndRejectsAnUnexpectedPublication() throws Exception {
    var fixture = lifecycle();
    LspRuntimeReplay.run(
        ENGINE.getParent(),
        fixture.path(),
        temporary.resolve("good"),
        fixture.command("good"),
        Duration.ofSeconds(5));
    IOException failure =
        assertThrows(
            IOException.class,
            () ->
                LspRuntimeReplay.run(
                    ENGINE.getParent(),
                    fixture.path(),
                    temporary.resolve("bad"),
                    fixture.command("extra"),
                    Duration.ofSeconds(5)));
    assertEquals(
        "lifecycle turn 2: unexpected frame: {\"jsonrpc\":\"2.0\",\"method\":\"unexpected\"}",
        failure.getMessage());
    assertEquals(0, failure.getSuppressed().length);
  }

  @Test
  void retriesThePendingInitialProbeAndRequiresTheExpectedSnapshot() throws Exception {
    var fixture = lifecycle();
    Duration timeout = Duration.ofSeconds(5);
    LspRuntimeReplay.run(
        ENGINE.getParent(),
        fixture.path(),
        temporary.resolve("pending"),
        fixture.command("pending"),
        timeout);
    IOException failure =
        assertThrows(
            IOException.class,
            () ->
                LspRuntimeReplay.run(
                    ENGINE.getParent(),
                    fixture.path(),
                    temporary.resolve("other-snapshot"),
                    fixture.command("pending-wrong-snapshot"),
                    timeout));
    String message = failure.getMessage();
    assertTrue(
        message.startsWith(
            "lifecycle turn 2: initial barrier expected clean snapshot "
                + fixture.snapshot()
                + ", got "),
        message);
    assertTrue(
        message.contains("\"snapshot\":\"" + FakeServer.otherSnapshot(fixture.snapshot()) + "\""),
        message);
    assertEquals(0, failure.getSuppressed().length);
  }

  @Test
  void reportsSiteChangesAlongsideOutputTimeoutAndExitFailures() throws Exception {
    var fixture = lifecycle();

    for (String behavior : List.of("wrong-write", "hang-write", "exit-write")) {
      IOException failure =
          assertThrows(
              IOException.class,
              () ->
                  LspRuntimeReplay.run(
                      ENGINE.getParent(),
                      fixture.path(),
                      temporary.resolve(behavior),
                      fixture.command(behavior),
                      Duration.ofSeconds(2)));
      String primary = failure.getMessage();
      assertTrue(
          behavior.equals("wrong-write")
              ? primary.contains("turn 1")
              : behavior.equals("hang-write")
                  ? primary.contains("timed out")
                  : primary.contains("exited 7"),
          primary);
      assertTrue(failure.getSuppressed().length == 1, primary);
      String siteFailure = failure.getSuppressed()[0].getMessage();
      assertTrue(siteFailure.contains("site contents changed"), siteFailure);
      assertTrue(siteFailure.contains("empty-dir"), siteFailure);
      assertTrue(siteFailure.contains("ae.lock"), siteFailure);
      assertTrue(siteFailure.contains("test-link"), siteFailure);
      var expected = LspRuntimeCases.contents(temporary.resolve(behavior + "-expected"));
      var actual = LspRuntimeCases.contents(temporary.resolve(behavior));
      assertTrue(actual.containsKey("empty-dir") && !expected.containsKey("empty-dir"));
      assertNotEquals(expected.get("ae.lock"), actual.get("ae.lock"));
      assertTrue(expected.keySet().stream().anyMatch(path -> !actual.containsKey(path)));
      assertTrue(actual.get("test-link").startsWith("link:"));
    }
  }

  @Test
  void detectsEachEntryChangeOnItsOwn() throws Exception {
    var fixture = lifecycle();

    for (String behavior : List.of("wrong-dir", "wrong-bytes", "wrong-delete", "wrong-link")) {
      IOException failure =
          assertThrows(
              IOException.class,
              () ->
                  LspRuntimeReplay.run(
                      ENGINE.getParent(),
                      fixture.path(),
                      temporary.resolve(behavior),
                      fixture.command(behavior),
                      Duration.ofSeconds(2)));
      assertTrue(failure.getMessage().contains("turn 1"));
      assertTrue(failure.getSuppressed().length == 1);
      assertTrue(failure.getSuppressed()[0].getMessage().contains("site contents changed"));
    }
  }

  @Test
  void checksTheExactServeLedgerThroughoutTheSession() throws Throwable {
    var fixture = lifecycle();

    for (String behavior :
        List.of("serve-good", "serve-ledger", "serve-extra", "serve-design", "serve-leak")) {
      Executable action =
          () ->
              LspRuntimeReplay.run(
                  ENGINE.getParent(),
                  fixture.path(),
                  temporary.resolve(behavior),
                  fixture.command(behavior),
                  Duration.ofSeconds(SERVE_REPLAY_TIMEOUT_SECONDS),
                  LspRuntimeProcess.Observation.DISABLED,
                  UnaryOperator.identity(),
                  (_, _) -> {},
                  LspRuntimeReplay.ServeMode.TRACK_EXPECTED_LEDGER);
      if (behavior.equals("serve-good")) {
        action.execute();
      } else {
        IOException failure = assertThrows(IOException.class, action);
        assertTrue(failure.getMessage().contains("site contents changed"), failure.toString());
      }
    }
  }

  private LifecycleFixture lifecycle() throws IOException {
    Path fixture = FIXTURES.resolve("lsp/lifecycle");
    Path identitySite = temporary.resolve("identity");
    LspRuntimeCases.materialize(FIXTURES, fixture, identitySite);
    String snapshot = LspRuntimeInitialSnapshot.of(ENGINE.getParent(), identitySite);
    String initialize =
        LspRuntimeCases.lines(fixture.resolve("server.jsonl"), identitySite).getFirst();
    return new LifecycleFixture(fixture, snapshot, initialize);
  }

  private record LifecycleFixture(Path path, String snapshot, String initialize) {
    List<String> command(String behavior) throws URISyntaxException {
      String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
      String classes =
          Path.of(FakeServer.class.getProtectionDomain().getCodeSource().getLocation().toURI())
              .toString();
      return List.of(
          java, "-cp", classes, FakeServer.class.getName(), snapshot, initialize, behavior);
    }
  }

  /// Supplies a deterministic lifecycle transcript from a separate JVM.
  public static final class FakeServer {
    private static final String INITIAL_PROBE = "__ae_runtime_barrier_1_0";
    private static final String RETRY_PROBE = "__ae_runtime_barrier_1_1";
    private static final Path LEDGER = Path.of(".ae/jobs/serve-1");
    private final String snapshot;
    private final String initialized;
    private final String behavior;

    private FakeServer(String snapshot, String initialized, String behavior) {
      this.snapshot = snapshot;
      this.initialized = initialized;
      this.behavior = behavior;
    }

    public static void main(String[] args) throws IOException, InterruptedException {
      var server = new FakeServer(args[0], args[1], args[2]);
      if (server.behavior.startsWith("serve-")) {
        server.createLedger();
      }
      server.replay();
    }

    private void createLedger() throws IOException {
      Files.createDirectories(LEDGER.getParent());
      Files.writeString(LEDGER, behavior.equals("serve-ledger") ? "wrong" : "");
      if (behavior.equals("serve-extra")) {
        Files.writeString(Path.of(".ae/jobs/extra"), "");
      }
      if (behavior.equals("serve-design")) {
        Files.writeString(Path.of("unexpected.ae"), "wrong");
      }
    }

    private void replay() throws IOException, InterruptedException {
      for (var next = LspRuntimeFrames.read(System.in);
          next.isPresent();
          next = LspRuntimeFrames.read(System.in)) {
        String input = next.orElseThrow();
        if (input.contains("\"method\":\"initialize\"")) {
          initialize();
        } else if (input.contains("\"method\":\"ae/elements\"")) {
          elements(input);
        } else if (input.contains("\"method\":\"shutdown\"")) {
          frame("{\"jsonrpc\":\"2.0\",\"id\":2,\"result\":null}");
        } else if (input.contains("\"method\":\"exit\"")) {
          exit();
          return;
        }
      }
    }

    private void initialize() throws IOException, InterruptedException {
      if (behavior.startsWith("wrong-") || behavior.equals("hang-write")) {
        changeSite(behavior);
        if (behavior.equals("hang-write")) {
          Thread.sleep(30000);
        }
        frame("{}");
        return;
      }
      frame(initialized);
    }

    private void elements(String input) throws IOException {
      if (behavior.equals("extra")) {
        frame("{\"jsonrpc\":\"2.0\",\"method\":\"unexpected\"}");
      }
      boolean retry = behavior.startsWith("pending");
      if (retry && input.contains("\"id\":\"" + INITIAL_PROBE + "\"")) {
        elementsResult(INITIAL_PROBE, "null", true);
        return;
      }
      String identity =
          behavior.equals("pending-wrong-snapshot") ? otherSnapshot(snapshot) : snapshot;
      elementsResult(retry ? RETRY_PROBE : INITIAL_PROBE, "\"" + identity + "\"", false);
    }

    private static void elementsResult(String id, String snapshot, boolean stale)
        throws IOException {
      frame(
          "{\"jsonrpc\":\"2.0\",\"id\":\""
              + id
              + "\",\"result\":{\"versions\":{},\"snapshot\":"
              + snapshot
              + ",\"stale\":"
              + stale
              + ",\"elements\":[]}}");
    }

    private static String otherSnapshot(String snapshot) {
      return (snapshot.charAt(0) == '0' ? "1" : "0") + snapshot.substring(1);
    }

    private void exit() throws IOException {
      if (behavior.equals("exit-write")) {
        // Let the replay verify this turn before reporting the site mutation.
        while (LspRuntimeFrames.read(System.in).isPresent()) {}
        changeSite(behavior);
        System.exit(7);
      }
      if (behavior.startsWith("serve-") && !behavior.equals("serve-leak")) {
        Files.delete(LEDGER);
      }
    }

    /// Changes distinct entry types in the disposable site owned by the replay.
    private static void changeSite(String behavior) throws IOException {
      if (behavior.endsWith("write") || behavior.endsWith("dir")) {
        Files.createDirectory(Path.of("empty-dir"));
      }
      if (behavior.endsWith("write") || behavior.endsWith("bytes")) {
        Files.writeString(Path.of("ae.lock"), "changed bytes");
      }
      if (behavior.endsWith("write") || behavior.endsWith("delete")) {
        try (var paths = Files.walk(Path.of(".ae"))) {
          Files.delete(paths.filter(Files::isRegularFile).sorted().findFirst().orElseThrow());
        }
      }
      if (behavior.endsWith("write") || behavior.endsWith("link")) {
        Files.createSymbolicLink(Path.of("test-link"), Path.of("ae.lock"));
      }
    }

    private static void frame(String message) throws IOException {
      byte[] body = message.getBytes(StandardCharsets.UTF_8);
      System.out.write(
          ("Content-Length: " + body.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
      System.out.write(body);
      System.out.flush();
    }
  }
}
