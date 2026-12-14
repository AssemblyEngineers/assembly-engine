package org.assemblyengine.build.fixtures;

import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Exercises the complete turn driver with an independently scripted subprocess.
class LspRuntimeReplayTest {
  private static final long SERVE_REPLAY_TIMEOUT_SECONDS = 5;
  private static final Path ENGINE = Path.of(System.getProperty("assembly.engineDir"));
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));

  @TempDir Path temporary;

  @Test
  void pinsCompileAndWorkerLaunchesSeparately() throws Exception {
    var front = List.of("java", "--module-path", "modules", "--module", "cli/main", "serve",
        "--snapshot", "abc");
    var compile = List.of("java", "--module-path", "modules", "--module",
        "org.assemblyengine.cli/org.assemblyengine.cli.ServeChild", "compile", "--snapshot", "abc");
    var worker = List.of("java", "--add-modules", "ALL-DEFAULT", "--enable-native-access=org.assemblyengine.cli", "--module-path", "modules",
        "--module", "org.assemblyengine.cli/org.assemblyengine.cli.ServeChild", "worker");
    assertEquals(List.of(compile, worker), LspRuntimeReplay.compileChild(front, true).commands());
    assertEquals(List.of(compile), LspRuntimeReplay.compileChild(front, false).commands());
    var wrong = List.of("java", "--add-modules", "ALL-DEFAULT", "--enable-native-access=org.assemblyengine.cli", "--module-path", "modules",
        "--module", "org.assemblyengine.cli/org.assemblyengine.cli.ServeChild", "other");
    assertThrows(IllegalArgumentException.class, () -> new LspOperationObserver.DescendantLaunch(
        "caller", "org.assemblyengine.cli.ServeChild", List.of(wrong)));
  }

  @Test
  void replaysLifecycleAndRejectsAnUnexpectedPublication() throws Exception {
    Path fixture = FIXTURES.resolve("lsp/lifecycle");
    Path identitySite = temporary.resolve("identity");
    LspRuntimeCases.materialize(FIXTURES, fixture, identitySite);
    String snapshot = LspRuntimeInitialSnapshot.of(ENGINE.getParent(), identitySite);
    String initialize = LspRuntimeCases.lines(fixture.resolve("server.jsonl"), identitySite).getFirst();
    LspRuntimeReplay.run(ENGINE.getParent(), fixture, temporary.resolve("good"), command(snapshot, initialize, "good"), Duration.ofSeconds(5));
    IOException failure = assertThrows(IOException.class, () -> LspRuntimeReplay.run(ENGINE.getParent(), fixture,
        temporary.resolve("bad"), command(snapshot, initialize, "extra"), Duration.ofSeconds(5)));
    assertTrue(failure.getSuppressed().length == 0);
  }

  @Test
  void reportsSiteChangesAlongsideOutputTimeoutAndExitFailures() throws Exception {
    Path fixture = FIXTURES.resolve("lsp/lifecycle");
    Path identitySite = temporary.resolve("identity");
    LspRuntimeCases.materialize(FIXTURES, fixture, identitySite);
    String snapshot = LspRuntimeInitialSnapshot.of(ENGINE.getParent(), identitySite);
    String initialize = LspRuntimeCases.lines(fixture.resolve("server.jsonl"), identitySite).getFirst();

    for (String behavior : List.of("wrong-write", "hang-write", "exit-write")) {
      IOException failure = assertThrows(IOException.class, () -> LspRuntimeReplay.run(ENGINE.getParent(), fixture,
          temporary.resolve(behavior), command(snapshot, initialize, behavior), Duration.ofSeconds(2)));
      String primary = failure.getMessage();
      assertTrue(behavior.equals("wrong-write") ? primary.contains("turn 1")
          : behavior.equals("hang-write") ? primary.contains("timed out") : primary.contains("exited 7"), primary);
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
    Path fixture = FIXTURES.resolve("lsp/lifecycle");
    Path identitySite = temporary.resolve("identity");
    LspRuntimeCases.materialize(FIXTURES, fixture, identitySite);
    String snapshot = LspRuntimeInitialSnapshot.of(ENGINE.getParent(), identitySite);
    String initialize = LspRuntimeCases.lines(fixture.resolve("server.jsonl"), identitySite).getFirst();

    for (String behavior : List.of("wrong-dir", "wrong-bytes", "wrong-delete", "wrong-link")) {
      IOException failure = assertThrows(IOException.class, () -> LspRuntimeReplay.run(ENGINE.getParent(), fixture,
          temporary.resolve(behavior), command(snapshot, initialize, behavior), Duration.ofSeconds(2)));
      assertTrue(failure.getMessage().contains("turn 1"));
      assertTrue(failure.getSuppressed().length == 1);
      assertTrue(failure.getSuppressed()[0].getMessage().contains("site contents changed"));
    }
  }

  @Test
  void checksTheExactServeLedgerThroughoutTheSession() throws Throwable {
    Path fixture = FIXTURES.resolve("lsp/lifecycle");
    Path identitySite = temporary.resolve("identity");
    LspRuntimeCases.materialize(FIXTURES, fixture, identitySite);
    String snapshot = LspRuntimeInitialSnapshot.of(ENGINE.getParent(), identitySite);
    String initialize = LspRuntimeCases.lines(fixture.resolve("server.jsonl"), identitySite).getFirst();

    for (String behavior : List.of("serve-good", "serve-ledger", "serve-extra", "serve-design", "serve-leak")) {
      var action = (org.junit.jupiter.api.function.Executable) () -> LspRuntimeReplay.run(
          ENGINE.getParent(), fixture, temporary.resolve(behavior), command(snapshot, initialize, behavior),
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

  private static List<String> command(String snapshot, String initialize, String behavior) throws Exception {
    String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
    String classes = Path.of(FakeServer.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
    return List.of(java, "-cp", classes, FakeServer.class.getName(), snapshot, initialize, behavior);
  }

  /// Supplies a deterministic lifecycle transcript from a separate JVM.
  public static final class FakeServer {
    private FakeServer() {}

    public static void main(String[] args) throws Exception {
      if (args[2].startsWith("serve-")) {
        Files.createDirectories(Path.of(".ae/jobs"));
        Files.writeString(Path.of(".ae/jobs/serve-1"), args[2].equals("serve-ledger") ? "wrong" : "");
        if (args[2].equals("serve-extra")) Files.writeString(Path.of(".ae/jobs/extra"), "");
        if (args[2].equals("serve-design")) Files.writeString(Path.of("unexpected.ae"), "wrong");
      }
      while (true) {
        var next = LspRuntimeFrames.read(System.in);
        if (next.isEmpty()) {
          return;
        }
        String input = next.orElseThrow();
        if (input.contains("\"method\":\"initialize\"")) {
          if (args[2].startsWith("wrong-") || args[2].equals("hang-write")) {
            changeSite(args[2]);
            if (args[2].equals("hang-write")) {
              Thread.sleep(30000);
            }
            frame("{}");
            continue;
          }
          frame(args[1]);
        } else if (input.contains("\"method\":\"ae/elements\"")) {
          if (args[2].equals("extra")) {
            frame("{\"jsonrpc\":\"2.0\",\"method\":\"unexpected\"}");
          }
          frame("{\"jsonrpc\":\"2.0\",\"id\":\"__ae_runtime_barrier_1_0\",\"result\":{\"versions\":{},\"snapshot\":\""
              + args[0] + "\",\"stale\":false,\"elements\":[]}}");
        } else if (input.contains("\"method\":\"shutdown\"")) {
          frame("{\"jsonrpc\":\"2.0\",\"id\":2,\"result\":null}");
        } else if (input.contains("\"method\":\"exit\"")) {
          if (args[2].equals("exit-write")) {
            // Let the replay verify this turn before reporting the site mutation.
            while (LspRuntimeFrames.read(System.in).isPresent()) {}
            changeSite(args[2]);
            System.exit(7);
          }
          if (args[2].startsWith("serve-") && !args[2].equals("serve-leak")) {
            Files.delete(Path.of(".ae/jobs/serve-1"));
          }
          return;
        }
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
      System.out.write(("Content-Length: " + body.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
      System.out.write(body);
      System.out.flush();
    }
  }
}
