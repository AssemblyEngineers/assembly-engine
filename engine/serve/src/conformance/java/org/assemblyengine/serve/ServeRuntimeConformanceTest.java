package org.assemblyengine.serve;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.assemblyengine.build.fixtures.AuthoringListRuntime;
import org.assemblyengine.build.fixtures.ServeRuntimeConformance;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.cli.WorkerDiagnosticsProbe;
import org.assemblyengine.cli.WorkerListFixtures;
import org.assemblyengine.engine.core.EditorResult;
import org.assemblyengine.workspace.BoundSnapshot;
import org.assemblyengine.workspace.CheckpointCodec;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/// Replays the language server's cases and the cases of `ae serve` against the packaged command,
/// one test per case.
class ServeRuntimeConformanceTest {
  private static final int SHA256_PREFIX_LENGTH = "sha256:".length();
  private static final int INITIAL_DOCUMENT_VERSION = 0;
  private static final long ORIGIN_COORDINATE = 0;
  private static final String REGISTRATION_FAULT = "engine fault UncheckedIOException:";
  private static final String FINGERPRINT_FAULT = "AE8006 fingerprint_mismatch at ";
  @TempDir Path temporary;

  @TestFactory
  Stream<DynamicTest> replaysPackagedServe() throws Exception {
    return ServeRuntimeConformance.tests(Path.of(System.getProperty("assembly.engineDir")));
  }

  @Test
  void acceptsAutomaticConcurrentShutdown() throws Exception {
    ServeRuntimeConformance.shutdownControl(temporary, true, false);
  }

  @Test
  void acceptsExpectedConcurrentShutdown() throws Exception {
    ServeRuntimeConformance.shutdownControl(temporary, false, false);
  }

  @Test
  void rejectsUnrelatedShutdownAfterIntent() throws Exception {
    ServeRuntimeConformance.shutdownControl(temporary, true, true);
  }

  @Test
  void observesDaemonStopBeforeFrontShutdown() throws Exception {
    ServeRuntimeConformance.daemonStopDuringShutdown(temporary);
  }

  @Test
  void replaysInitializeOptions() throws Throwable {
    var selected =
        ServeRuntimeConformance.tests(Path.of(System.getProperty("assembly.engineDir")))
            .filter(test -> test.getDisplayName().equals("serve initialize-options"))
            .toList();
    org.junit.jupiter.api.Assertions.assertEquals(1, selected.size());
    selected.getFirst().getExecutable().execute();
  }

  @Test
  @Timeout(120)
  void replacesTheRealPackagedCompileChildCheckpoint() throws Exception {
    ServeRuntimeConformance.checkpointReplacement(temporary);
  }

  @Test
  @Timeout(60)
  void refusesARequestBeforeAnyCheckpointExists() throws Exception {
    ServeRuntimeConformance.checkpointBeforeCompile(temporary, false);
  }

  @Test
  @Timeout(60)
  void stopsTheChildWhenTheCheckpointEntryTimesOut() throws Exception {
    ServeRuntimeConformance.checkpointBeforeCompile(temporary, true);
  }

  @Test
  void inspectorReplaysIndependentSolvedMemberFacts() throws Exception {
    installSolvedEditorSite();
    AuthoringListRuntime.solvedEditor(Path.of(System.getProperty("assembly.engineDir")), temporary);
  }

  @Test
  void solvedMemberFactsAgreeWithTheFindingOfTheirCompile() throws Exception {
    installSolvedEditorSite();
    AuthoringListRuntime.solvedFinding(
        Path.of(System.getProperty("assembly.engineDir")), temporary);
  }

  /// Selectable world inputs let the inspector run the real fixture lowerer.
  private void installSolvedEditorSite() throws Exception {
    WorkerListFixtures.install(temporary, WorkerListFixtures.Variant.ACCEPTANCE);
    authoringSite("\"fixture.transport\"");
    Path fixture = Path.of(System.getProperty("assembly.fixtureRoot"), "plan-directory", "one-box");
    for (String path :
        List.of(
            ".ae/snapshots/bda553f67f242b910b86c6b2b82363ecbf609b26942769601719cf945125a3a7.json",
            ".ae/registry/0fd2c7aea8b8fe911e218e2fc73dfbda98a8421aa3bb9d315ae9e4d4804c40e0.json")) {
      Files.createDirectories(temporary.resolve(path).getParent());
      Files.copy(fixture.resolve(path), temporary.resolve(path));
    }
  }

  @Test
  void packagedAuthoringListsUseTheBoundComponents() throws Exception {
    WorkerListFixtures.install(temporary);
    authoringSite("\"fixture.transport\", \"fixture.infrastructure\", \"fixture.earthworks\"");
    AuthoringListRuntime.lists(Path.of(System.getProperty("assembly.engineDir")), temporary);
    org.junit.jupiter.api.Assertions.assertTrue(
        Files.exists(temporary.resolve("roads-registered")));
  }

  @Test
  void packagedChangedJarRefusesEveryPart() throws Exception {
    var mapping = WorkerListFixtures.install(temporary);
    authoringSite("\"fixture.transport\"");
    Path jars = temporary.resolve(".ae/components");
    Path changed = jars.resolve(mapping.get("fixture.transport").substring(7) + ".jar");
    Path sibling = jars.resolve(mapping.get("fixture.roads").substring(7) + ".jar");
    AuthoringListRuntime.changedJar(
        Path.of(System.getProperty("assembly.engineDir")),
        temporary,
        () -> Files.copy(sibling, changed, StandardCopyOption.REPLACE_EXISTING));
  }

  @Test
  void changedIdleLoadRetiresPackagedWorkerAndStartsReplacement() throws Exception {
    WorkerListFixtures.install(temporary);
    authoringSite("\"fixture.transport\"");
    AuthoringListRuntime.idle(
        Path.of(System.getProperty("assembly.engineDir")),
        temporary,
        () -> WorkerListFixtures.install(temporary, WorkerListFixtures.Variant.CHANGED));
  }

  @Test
  void changedSiteUsesReuseThePackagedWorkerAndRegistrations() throws Exception {
    WorkerListFixtures.install(temporary);
    authoringSite("\"fixture.transport\"");
    AuthoringListRuntime.changedUses(
        Path.of(System.getProperty("assembly.engineDir")),
        temporary,
        () -> authoringSite("\"fixture.infrastructure\""));
  }

  @Test
  void registeredPackagedOperationsRefuseUnknownTargets() throws Exception {
    WorkerListFixtures.install(temporary);
    authoringSite("\"fixture.transport\"");
    AuthoringListRuntime.targetRefusals(
        Path.of(System.getProperty("assembly.engineDir")), temporary);
  }

  @Test
  void failedPackagedCompileRetainsThePreviousLists() throws Exception {
    WorkerListFixtures.install(temporary);
    authoringSite("\"fixture.transport\"");
    AuthoringListRuntime.failedCompile(
        Path.of(System.getProperty("assembly.engineDir")),
        temporary,
        () -> Files.writeString(temporary.resolve("site.ae"), "invalid"));
  }

  @Test
  void queuedPackagedStartPrecedesInvalidToolList() throws Exception {
    WorkerListFixtures.install(temporary);
    authoringSite("\"fixture.transport\"");
    AuthoringListRuntime.queuedStart(Path.of(System.getProperty("assembly.engineDir")), temporary);
  }

  @Test
  @Timeout(60)
  void packagedWorkerAcceptsRetainedControls() throws Exception {
    var mapping = WorkerListFixtures.install(temporary);
    var worker = new PackagedWorker(temporary);
    try (worker) {
      worker.retain(new Delivery.Retained(Optional.empty(), false, Optional.empty()));
      org.junit.jupiter.api.Assertions.assertEquals(
          "{\"error\":{\"code\":-32801,\"message\":\"Content modified\"},\"id\":1,\"jsonrpc\":\"2.0\"}",
          worker.request("ae/tool/list", null));
      worker.retain(
          new Delivery.Retained(
              Optional.of("abc"),
              false,
              Optional.of(
                  new Delivery.Load(mapping, List.of("fixture.transport"), java.util.List.of()))));
      org.junit.jupiter.api.Assertions.assertEquals(
          "{\"id\":1,\"jsonrpc\":\"2.0\",\"result\":{\"tools\":[{\"component\":\"fixture.transport\",\"handles\":[],\"kinds\":[\"rail\"],\"name\":\"track\",\"picks\":[],\"ranges\":[]}]}}",
          worker.request("ae/tool/list", null));
      org.junit.jupiter.api.Assertions.assertTrue(
          Files.exists(temporary.resolve("roads-registered")));
    }
    assertSilentWorker("retained controls", worker.diagnostics());
  }

  @Test
  @Timeout(120)
  void packagedWorkerRefusesUnknownAndAbsentOperations() throws Exception {
    var mapping = WorkerListFixtures.install(temporary);
    var worker = new PackagedWorker(temporary);
    try (worker) {
      String target = "\"target\":{\"path\":\"missing.ae\",\"start\":{\"line\":0,\"character\":0}}";
      String tool = "\"component\":\"fixture.transport\",\"tool\":\"track\",";
      String solver = "\"component\":\"fixture.transport\",\"solver\":\"route\",";
      String[][] operations = {
        {"ae/tool/begin", "{" + tool + target + "}"},
        {
          "ae/tool/scratch",
          "{" + tool + "\"path\":\"missing.ae\",\"kind\":\"missing\",\"name\":\"item\"}"
        },
        {"ae/job/start", "{" + solver + target + "}"}
      };
      worker.retain(new Delivery.Retained(Optional.of("abc"), false, Optional.empty()));
      for (String[] operation : operations) {
        org.junit.jupiter.api.Assertions.assertEquals(
            "{\"error\":{\"code\":-32801,\"message\":\"Content modified\"},\"id\":1,\"jsonrpc\":\"2.0\"}",
            worker.request(operation[0], operation[1]));
      }
      org.junit.jupiter.api.Assertions.assertFalse(
          Files.exists(temporary.resolve("roads-registered")));
      worker.retain(
          new Delivery.Retained(
              Optional.of("abc"),
              false,
              Optional.of(new Delivery.Load(mapping, List.of(), java.util.List.of()))));
      for (String[] operation : List.of(operations[0], operations[1])) {
        org.junit.jupiter.api.Assertions.assertEquals(
            "{\"error\":{\"code\":-32801,\"message\":\"Content modified\"},\"id\":1,\"jsonrpc\":\"2.0\"}",
            worker.request(operation[0], operation[1]));
      }
      worker.retain(
          new Delivery.Retained(
              Optional.of("abc"), false, Optional.of(boundLoad(temporary, mapping, List.of()))));
      for (String[] operation : operations) {
        boolean solverRequest = operation[0].equals("ae/job/start");
        String member = solverRequest ? "solver" : "tool";
        String name = solverRequest ? "route" : "track";
        String message = solverRequest ? "Unknown solver" : "Unknown tool";
        org.junit.jupiter.api.Assertions.assertEquals(
            "{\"error\":{\"code\":-32602,\"data\":{\""
                + member
                + "\":\""
                + name
                + "\"},\"message\":\""
                + message
                + "\"},\"id\":1,\"jsonrpc\":\"2.0\"}",
            worker.request(operation[0], operation[1]));
      }
      org.junit.jupiter.api.Assertions.assertTrue(
          Files.exists(temporary.resolve("roads-registered")));
    }
    assertSilentWorker("unknown and absent operations", worker.diagnostics());
  }

  @Test
  @Timeout(60)
  void packagedWorkerReportsRegistrationFailureWithoutEntries() throws Exception {
    var mapping = WorkerListFixtures.install(temporary);
    Files.createDirectory(temporary.resolve("roads-registered"));
    var worker = new PackagedWorker(temporary);
    try (worker) {
      worker.retain(
          new Delivery.Retained(
              Optional.of("abc"),
              false,
              Optional.of(
                  new Delivery.Load(mapping, List.of("fixture.transport"), java.util.List.of()))));
      org.junit.jupiter.api.Assertions.assertEquals(
          "{\"id\":1,\"jsonrpc\":\"2.0\",\"result\":{\"tools\":[]}}",
          worker.request("ae/tool/list", null));
      org.junit.jupiter.api.Assertions.assertEquals(
          "{\"id\":1,\"jsonrpc\":\"2.0\",\"result\":{\"jobs\":[]}}",
          worker.request("ae/job/list", null));
    }
    assertWorkerFault("registration failure", worker.diagnostics(), REGISTRATION_FAULT);
  }

  @Test
  void packagedWorkerKeepsLauncherNoticesOutOfDiagnostics() throws Exception {
    String option = "-Dassembly.workerDiagnosticsProbe=true";
    var environment =
        Map.of("JDK_JAVA_OPTIONS", option, "JAVA_TOOL_OPTIONS", option, "_JAVA_OPTIONS", option);
    var worker = new PackagedWorker(temporary, environment);
    try (worker) {
      assertEquals(
          "{\"error\":{\"code\":-32801,\"message\":\"Content modified\"},\"id\":1,\"jsonrpc\":\"2.0\"}",
          worker.request("ae/job/list", null));
    }

    String stderr = Files.readString(temporary.resolve("worker-stderr"));
    assertTrue(stderr.contains("NOTE: Picked up JDK_JAVA_OPTIONS: " + option), stderr);
    assertTrue(stderr.contains("Picked up JAVA_TOOL_OPTIONS: " + option), stderr);
    assertTrue(stderr.contains("Picked up _JAVA_OPTIONS: " + option), stderr);
    assertSilentWorker("launcher notices", worker.diagnostics());
  }

  @Test
  void packagedWorkerAcceptsMultilineLauncherNotice() throws Exception {
    String options =
        """
        -Dassembly.workerDiagnosticsProbe.first=true
        -Dassembly.workerDiagnosticsProbe.second=true\
        """;
    var worker = new PackagedWorker(temporary, Map.of("JAVA_TOOL_OPTIONS", options));
    try (worker) {
      assertEquals(
          "{\"error\":{\"code\":-32801,\"message\":\"Content modified\"},\"id\":1,\"jsonrpc\":\"2.0\"}",
          worker.request("ae/job/list", null));
    }

    String stderr = Files.readString(temporary.resolve("worker-stderr"));
    assertTrue(stderr.contains("Picked up JAVA_TOOL_OPTIONS: " + options), stderr);
    assertSilentWorker("multiline launcher notice", worker.diagnostics());
  }

  @Test
  void packagedWorkerRejectsDirectStderrInSilentTraces() throws Exception {
    String option = "-Dassembly.workerDiagnosticsProbe=true";
    String actualNotice = "Picked up JAVA_TOOL_OPTIONS: " + option;
    for (String diagnostic : List.of("engine fault IOException: direct stderr", actualNotice)) {
      Path site = Files.createTempDirectory(temporary, "direct-stderr");
      var environment =
          Map.of(
              "JAVA_TOOL_OPTIONS",
              option,
              "JDK_JAVA_OPTIONS",
              "-D" + WorkerDiagnosticsProbe.DIRECT_DIAGNOSTIC + "=\"" + diagnostic + "\"");
      var worker = new PackagedWorker(site, environment);
      try (worker) {
        assertEquals(
            "{\"error\":{\"code\":-32801,\"message\":\"Content modified\"},\"id\":1,\"jsonrpc\":\"2.0\"}",
            worker.request("ae/job/list", null));
      }

      String output = worker.diagnostics();
      AssertionError failure =
          assertThrows(AssertionError.class, () -> assertSilentWorker("unbound-job", output));
      assertTrue(failure.getMessage().contains(diagnostic), failure.getMessage());
    }
  }

  @Test
  @Timeout(60)
  void packagedWorkerReportsFingerprintMismatchBeforeRegistration() throws Exception {
    var mapping = WorkerListFixtures.install(temporary);
    Path jars = temporary.resolve(".ae/components");
    Path changed = jars.resolve(mapping.get("fixture.transport").substring(7) + ".jar");
    Path sibling = jars.resolve(mapping.get("fixture.roads").substring(7) + ".jar");
    Files.copy(sibling, changed, StandardCopyOption.REPLACE_EXISTING);
    var worker = new PackagedWorker(temporary);
    try (worker) {
      worker.retain(
          new Delivery.Retained(
              Optional.of("abc"),
              false,
              Optional.of(
                  new Delivery.Load(mapping, List.of("fixture.transport"), java.util.List.of()))));
      org.junit.jupiter.api.Assertions.assertEquals(
          "{\"id\":1,\"jsonrpc\":\"2.0\",\"result\":{\"jobs\":[]}}",
          worker.request("ae/job/list", null));
    }
    org.junit.jupiter.api.Assertions.assertFalse(
        Files.exists(temporary.resolve("roads-registered")));
    assertWorkerFault("fingerprint mismatch", worker.diagnostics(), FINGERPRINT_FAULT);
  }

  @Test
  @Timeout(240)
  void replaysWorkerListTraces() throws Exception {
    Set<String> expected =
        Set.of(
            "unbound-tool|none|same|tool-list|none|clear|content|none|R-WLIST-1,R-WLIST-2",
            "unbound-job|none|same|job-list|none|clear|content|none|R-WLIST-1,R-WLIST-2",
            "legacy-tool|legacy|same|tool-list|none|clear|content|none|R-WLIST-1,R-WLIST-2",
            "legacy-job|legacy|same|job-list|none|clear|content|none|R-WLIST-1,R-WLIST-2",
            "invalid-unknown-list|legacy|same|tool-list|params|clear|invalid|none|R-WLIST-2,R-WLIST-7",
            "ready-invalid-list|none|same|job-list|ready,params|clear|content|none|R-WLIST-2,R-WLIST-7,R-SERVE-80",
            "ready-job-invalid-tool-list|none|same|tool-list|ready,job,params|clear|content|none|R-WLIST-2,R-WLIST-7,R-SERVE-80,R-SERVE-91",
            "job-invalid-tool-list|legacy|same|tool-list|job,params|clear|job-running|none|R-WLIST-2,R-WLIST-7,R-SERVE-91",
            "empty-tool|empty|same|tool-list|none|clear|empty|load|R-WLIST-3",
            "empty-job|empty|same|job-list|none|clear|empty|load|R-WLIST-3",
            "registered-tool|registered|same|tool-list|none|clear|entries|load|R-WLIST-3",
            "registered-job|registered|same|job-list|none|clear|entries|load|R-WLIST-3",
            "retained-tool|registered|failed|tool-list|none|clear|entries|load|R-WLIST-3,R-WLIST-4",
            "retained-job|registered|failed|job-list|none|clear|entries|load|R-WLIST-3,R-WLIST-4",
            "load-failure|failure|same|tool-list|none|clear|empty|stderr|R-WLIST-4",
            "fingerprint-mismatch|mismatch|same|job-list|none|clear|empty|no-part-stderr|R-WLIST-4",
            "failure-begin|failure|same|begin|none|clear|unknown-tool|stderr|R-WLIST-4,R-SERVE-65",
            "failure-start|failure|same|start|none|clear|unknown-solver|stderr|R-WLIST-4,R-SERVE-65",
            "unknown-begin|legacy|same|begin|none|clear|content|none|R-WLIST-2,R-SERVE-87",
            "unknown-scratch|none|same|scratch|none|clear|content|none|R-WLIST-2,R-SERVE-87",
            "unknown-start|legacy|same|start|none|clear|content|none|R-WLIST-2,R-SERVE-87",
            "absent-begin|empty|same|begin|none|clear|unknown-tool|load|R-SERVE-65,R-SERVE-87",
            "absent-scratch|empty|same|scratch|none|clear|unknown-tool|load|R-SERVE-65,R-SERVE-87",
            "absent-start|empty|same|start|none|clear|unknown-solver|load|R-SERVE-65,R-SERVE-87",
            "boundary-begin|registered|same|begin|none|late|method|load|R-WLIST-5,R-WLIST-6",
            "boundary-scratch|registered|same|scratch|none|late|method|load|R-WLIST-5,R-WLIST-6",
            "boundary-start|registered|same|start|none|late|method|load|R-WLIST-5,R-WLIST-6",
            "readiness-first|registered|same|begin|ready,job,params,blocked,snapshot|late|content|none|R-SERVE-80,R-SERVE-87",
            "job-first|registered|same|scratch|job,params,blocked,snapshot|late|job-running|none|R-SERVE-91,R-SERVE-87",
            "invalid-first|legacy|same|start|params,blocked,snapshot|late|invalid|none|R-WLIST-2,R-SERVE-87",
            "blocked-first|none|same|begin|blocked,snapshot|late|stopped|none|R-WLIST-2,R-SERVE-87",
            "snapshot-first|empty|same|scratch|snapshot|late|content|none|R-SERVE-87");
    Set<String> remaining = new HashSet<>(expected);
    Path fixture = Path.of(System.getProperty("assembly.fixtureRoot"), "worker-lists/traces.txt");
    for (String line : Files.readAllLines(fixture)) {
      org.junit.jupiter.api.Assertions.assertTrue(
          expected.contains(line), "unknown trace: " + line);
      org.junit.jupiter.api.Assertions.assertTrue(
          remaining.contains(line), "duplicate trace: " + line);
      String[] fields = line.split("\\|", -1);
      if (fields[4].contains("ready") || fields[4].contains("job")) {
        if (fields[0].equals("ready-invalid-list")) replayUnboundReadiness(fields);
        replayFrontTrace(fields);
      } else if (fields[2].equals("failed")) {
        replayFailedCompile(fields);
      } else {
        replayWorkerTrace(fields);
      }
      remaining.remove(line);
    }
    org.junit.jupiter.api.Assertions.assertTrue(
        remaining.isEmpty(), "unexecuted traces: " + remaining);
  }

  private void replayFrontTrace(String[] fields) throws Exception {
    Path site = Files.createDirectory(temporary.resolve(fields[0] + "-front"));
    WorkerListFixtures.install(site);
    writeAuthoringSite(site, "\"fixture.transport\"");
    AuthoringListRuntime.frontTrace(
        Path.of(System.getProperty("assembly.engineDir")), site, fields[0]);
    if (fields[0].equals("readiness-first") || fields[0].equals("job-first")) {
      replayFrontWorkerPrecedence(fields);
    }
  }

  private void replayFrontWorkerPrecedence(String[] fields) throws Exception {
    Path site = Files.createDirectory(temporary.resolve(fields[0] + "-worker"));
    var mapping = WorkerListFixtures.install(site);
    var load = new Delivery.Load(mapping, List.of("fixture.transport"), java.util.List.of());
    boolean scratch = fields[3].equals("scratch");
    String method = scratch ? "ae/tool/scratch" : "ae/tool/begin";
    String place =
        scratch
            ? "\"path\":\"missing.ae\",\"kind\":\"missing\",\"name\":\"item\",\"snapshot\":\"other\""
            : "\"target\":{\"path\":\"missing.ae\",\"start\":{\"line\":0,\"character\":0},\"snapshot\":\"other\"}";
    String prefix = "\"component\":\"fixture.transport\",";
    String invalid = "{" + prefix + place + "}";
    String valid = "{" + prefix + "\"tool\":\"track\"," + place + "}";
    var worker = new PackagedWorker(site);
    try (worker) {
      worker.retain(new Delivery.Retained(Optional.of("abc"), true, Optional.of(load)));
      org.junit.jupiter.api.Assertions.assertEquals(
          "{\"error\":{\"code\":-32602,\"message\":\"Invalid params\"},\"id\":1,\"jsonrpc\":\"2.0\"}",
          worker.request(method, invalid));
      org.junit.jupiter.api.Assertions.assertEquals(
          "{\"error\":{\"code\":-32803,\"data\":{\"reason\":\"time_limit\"},\"message\":\"Compile stopped\"},\"id\":1,\"jsonrpc\":\"2.0\"}",
          worker.request(method, valid));
      worker.retain(new Delivery.Retained(Optional.of("abc"), false, Optional.of(load)));
      org.junit.jupiter.api.Assertions.assertEquals(
          "{\"error\":{\"code\":-32801,\"message\":\"Content modified\"},\"id\":1,\"jsonrpc\":\"2.0\"}",
          worker.request(method, valid));
    }
    org.junit.jupiter.api.Assertions.assertFalse(Files.exists(site.resolve("roads-registered")));
    assertSilentWorker(fields[0], worker.diagnostics());
  }

  private void replayUnboundReadiness(String[] fields) throws Exception {
    Path site = Files.createDirectory(temporary.resolve(fields[0]));
    WorkerListFixtures.install(site);
    Files.writeString(site.resolve("site.ae"), "invalid");
    AuthoringListRuntime.unboundReadiness(Path.of(System.getProperty("assembly.engineDir")), site);
  }

  private void replayFailedCompile(String[] fields) throws Exception {
    Path site = Files.createDirectory(temporary.resolve(fields[0]));
    WorkerListFixtures.install(site);
    writeAuthoringSite(site, "\"fixture.transport\"");
    AuthoringListRuntime.failedCompile(
        Path.of(System.getProperty("assembly.engineDir")),
        site,
        () -> Files.writeString(site.resolve("site.ae"), "invalid"));
    org.junit.jupiter.api.Assertions.assertTrue(Files.exists(site.resolve("roads-registered")));
  }

  private void replayWorkerTrace(String[] fields) throws Exception {
    Path site = Files.createDirectory(temporary.resolve(fields[0]));
    var mapping = WorkerListFixtures.install(site);
    if (fields[1].equals("failure")) Files.createDirectory(site.resolve("roads-registered"));
    if (fields[1].equals("mismatch")) {
      Path jars = site.resolve(".ae/components");
      Files.copy(
          jars.resolve(mapping.get("fixture.roads").substring(7) + ".jar"),
          jars.resolve(mapping.get("fixture.transport").substring(7) + ".jar"),
          StandardCopyOption.REPLACE_EXISTING);
    }
    var load =
        switch (fields[1]) {
          case "none", "legacy" -> Optional.<Delivery.Load>empty();
          case "empty" -> Optional.of(boundLoad(site, mapping, List.of()));
          case "registered", "failure", "mismatch" ->
              Optional.of(boundLoad(site, mapping, List.of("fixture.transport")));
          default -> throw new AssertionError("unknown state: " + fields[1]);
        };
    Optional<String> snapshot = fields[1].equals("none") ? Optional.empty() : Optional.of("abc");
    boolean blocked = fields[4].contains("blocked");
    var worker = new PackagedWorker(site);
    try (worker) {
      worker.retain(new Delivery.Retained(snapshot, blocked, load));
      String method =
          switch (fields[3]) {
            case "tool-list" -> "ae/tool/list";
            case "job-list" -> "ae/job/list";
            case "begin" -> "ae/tool/begin";
            case "scratch" -> "ae/tool/scratch";
            case "start" -> "ae/job/start";
            default -> throw new AssertionError("unknown method: " + fields[3]);
          };
      String params = traceParams(fields);
      org.junit.jupiter.api.Assertions.assertEquals(
          runtimeTraceResponse(fields), worker.request(method, params), fields[0]);
    }
    boolean registered = Files.isRegularFile(site.resolve("roads-registered"));
    String diagnostics = worker.diagnostics();
    switch (fields[7]) {
      case "none" -> {
        org.junit.jupiter.api.Assertions.assertFalse(registered, fields[0]);
        assertSilentWorker(fields[0], diagnostics);
      }
      case "load" -> {
        assertTrue(registered, () -> fields[0] + ": " + diagnostics);
        assertSilentWorker(fields[0], diagnostics);
      }
      case "stderr" -> assertWorkerFault(fields[0], diagnostics, REGISTRATION_FAULT);
      case "no-part-stderr" -> {
        org.junit.jupiter.api.Assertions.assertFalse(registered, fields[0]);
        assertWorkerFault(fields[0], diagnostics, FINGERPRINT_FAULT);
      }
      default -> throw new AssertionError("unknown effect: " + fields[7]);
    }
  }

  private static void assertSilentWorker(String trace, String diagnostics) {
    assertTrue(diagnostics.isEmpty(), () -> trace + ": " + diagnostics);
  }

  private static void assertWorkerFault(String trace, String diagnostics, String prefix) {
    assertTrue(
        diagnostics.startsWith(prefix) && diagnostics.lines().count() == 1,
        () -> trace + ": expected one '" + prefix + "' diagnostic, got:\n" + diagnostics);
  }

  private static Delivery.Load boundLoad(Path site, Map<String, String> mapping, List<String> uses)
      throws Exception {
    byte[] lock = Files.readAllBytes(site.resolve("ae.lock"));
    var inputs = new ArrayList<EditorResult.Input>();
    inputs.add(
        new EditorResult.Input("lock", "ae.lock", Optional.of(Fingerprint.of(lock).digits())));
    for (String fingerprint : mapping.values()) {
      String digest = fingerprint.substring("sha256:".length());
      inputs.add(
          new EditorResult.Input("jar", ".ae/components/" + digest + ".jar", Optional.of(digest)));
    }

    var jars = new HashMap<String, EditorResult.Source>();
    for (var entry : mapping.entrySet()) {
      Path jar =
          site.resolve(
              ".ae/components/" + entry.getValue().substring(SHA256_PREFIX_LENGTH) + ".jar");
      jars.put(
          ".ae/components/" + entry.getValue().substring(SHA256_PREFIX_LENGTH) + ".jar",
          new EditorResult.Source(Files.readAllBytes(jar)));
    }
    boolean validJars =
        mapping.entrySet().stream()
            .allMatch(entry ->
                Fingerprint.of(
                        jars.get(
                                ".ae/components/"
                                    + entry.getValue().substring(SHA256_PREFIX_LENGTH)
                                    + ".jar")
                            .bytes())
                    .digits()
                    .equals(entry.getValue().substring(SHA256_PREFIX_LENGTH)));
    var registered =
        validJars
            ? new EditorResult.RegisteredLoad(
                mapping, uses, Optional.of(lock), Optional.of(jars), Optional.of(Map.of()))
            : new EditorResult.RegisteredLoad(mapping, uses, Optional.of(lock));
    if (validJars) {
      writeAuthoringSite(
          site, uses.stream().map(id -> "\"" + id + "\"").collect(Collectors.joining(",")));
      var checkpoint = WorkerListFixtures.checkpoint(site);
      assertTrue(ToolBinding.read(checkpoint).capturedSourcesValid());
      var initialization =
          new JsonObject(
              Map.of(
                  "rootUri",
                  new JsonString(site.toUri().toString()),
                  "capabilities",
                  new JsonObject(Map.of())));
      return new Delivery.Load(
          mapping,
          uses,
          java.util.List.of(),
          Optional.of(checkpoint),
          INITIAL_DOCUMENT_VERSION,
          new Delivery.Current(initialization, List.of()));
    }
    var kinds =
        List.of("earthworks", "infrastructure", "roads", "transport").stream()
            .map(name ->
                new EditorResult.Kind(
                    "fixture." + name,
                    name,
                    Map.of(),
                    List.of(),
                    List.of(),
                    Optional.empty(),
                    Set.of(),
                    Map.of(),
                    Map.of()))
            .toList();
    var constraints =
        new EditorResult.SiteConstraints(
            new EditorResult.Box(
                ORIGIN_COORDINATE,
                ORIGIN_COORDINATE,
                ORIGIN_COORDINATE,
                ORIGIN_COORDINATE,
                ORIGIN_COORDINATE,
                ORIGIN_COORDINATE),
            Map.of(),
            Optional.of(new EditorResult.WorldSelection.Absent()),
            Optional.of(new EditorResult.RegistrySelection.Absent()));
    var authoring =
        new EditorResult.AuthoringCapture(
            Map.of(), Map.of(), Map.of(), Map.of(), Optional.of(constraints));
    var binding =
        new BoundSnapshot(
            "abc",
            Map.of(),
            Map.of(),
            List.of(),
            Optional.of(1),
            Optional.of(new EditorResult.Metadata(kinds, Map.of(), List.of())),
            List.of(),
            Optional.of(inputs),
            new BoundSnapshot.Unknown(),
            Optional.of(registered),
            Optional.of(authoring));

    var initialization =
        new JsonObject(
            Map.of(
                "rootUri",
                new JsonString(site.toUri().toString()),
                "capabilities",
                new JsonObject(Map.of())));
    return new Delivery.Load(
        mapping,
        uses,
        java.util.List.of(),
        Optional.of(CheckpointCodec.write(binding)),
        0,
        new Delivery.Current(initialization, List.of()));
  }

  /// Runnable operations reach their target refusals.
  private static String runtimeTraceResponse(String[] fields) {
    if (fields[0].equals("boundary-begin")) {
      return "{\"error\":{\"code\":-32602,\"message\":\"Unknown element\"},\"id\":1,\"jsonrpc\":\"2.0\"}";
    }
    if (fields[0].equals("boundary-scratch")) {
      return "{\"error\":{\"code\":-32602,\"data\":{\"path\":\"missing.ae\"},\"message\":\"Unknown file\"},\"id\":1,\"jsonrpc\":\"2.0\"}";
    }
    if (fields[0].equals("boundary-start")) {
      return "{\"error\":{\"code\":-32602,\"message\":\"Unknown element\"},\"id\":1,\"jsonrpc\":\"2.0\"}";
    }
    return traceResponse(fields);
  }

  private static String traceParams(String[] fields) {
    if (fields[4].contains("params")) {
      return fields[3].equals("start")
          ? "{\"component\":\"fixture.transport\",\"target\":{\"path\":\"missing.ae\",\"start\":{\"line\":0,\"character\":0},\"snapshot\":\"other\"}}"
          : "{}";
    }
    if (fields[3].endsWith("-list")) return null;
    String component = "\"component\":\"fixture.transport\",";
    String target =
        "\"target\":{\"path\":\"missing.ae\",\"start\":{\"line\":0,\"character\":0}"
            + (fields[4].contains("snapshot") ? ",\"snapshot\":\"other\"" : "")
            + "}";
    return switch (fields[3]) {
      case "begin" -> "{" + component + "\"tool\":\"track\"," + target + "}";
      case "start" -> "{" + component + "\"solver\":\"route\"," + target + "}";
      case "scratch" ->
          "{"
              + component
              + "\"tool\":\"track\",\"path\":\"missing.ae\",\"kind\":\"missing\",\"name\":\"item\""
              + (fields[4].contains("snapshot") ? ",\"snapshot\":\"other\"" : "")
              + "}";
      default -> throw new AssertionError("unknown targeted method: " + fields[3]);
    };
  }

  private static String traceResponse(String[] fields) {
    String body =
        switch (fields[6]) {
          case "content" -> "\"error\":{\"code\":-32801,\"message\":\"Content modified\"}";
          case "invalid" -> "\"error\":{\"code\":-32602,\"message\":\"Invalid params\"}";
          case "stopped" ->
              "\"error\":{\"code\":-32803,\"data\":{\"reason\":\"time_limit\"},\"message\":\"Compile stopped\"}";
          case "method" -> "\"error\":{\"code\":-32601,\"message\":\"Method not found\"}";
          case "unknown-tool" ->
              "\"error\":{\"code\":-32602,\"data\":{\"tool\":\"track\"},\"message\":\"Unknown tool\"}";
          case "unknown-solver" ->
              "\"error\":{\"code\":-32602,\"data\":{\"solver\":\"route\"},\"message\":\"Unknown solver\"}";
          case "empty" ->
              "\"result\":{\"" + (fields[3].equals("tool-list") ? "tools" : "jobs") + "\":[]}";
          case "entries" ->
              fields[3].equals("tool-list")
                  ? "\"result\":{\"tools\":[{\"component\":\"fixture.transport\",\"handles\":[],\"kinds\":[\"rail\"],\"name\":\"track\",\"picks\":[],\"ranges\":[]}]}"
                  : "\"result\":{\"jobs\":[{\"component\":\"fixture.transport\",\"kinds\":[\"rail\"],\"name\":\"route\"}]}";
          default -> throw new AssertionError("unknown response: " + fields[6]);
        };
    return body.startsWith("\"result\"")
        ? "{\"id\":1,\"jsonrpc\":\"2.0\"," + body + "}"
        : "{" + body + ",\"id\":1,\"jsonrpc\":\"2.0\"}";
  }

  /// A packaged worker driven through the front's framed protocol.
  private static final class PackagedWorker implements AutoCloseable {
    private static final byte[] DRAIN_REQUEST =
        "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ae/tool/list\",\"params\":{}}"
            .getBytes(StandardCharsets.UTF_8);
    private static final String DRAIN_RESPONSE =
        "{\"error\":{\"code\":-32602,\"message\":\"Invalid params\"},\"id\":2,\"jsonrpc\":\"2.0\"}";

    private static final Map<String, String> LAUNCHER_NOTICES =
        Map.of(
            "JDK_JAVA_OPTIONS", "NOTE: Picked up JDK_JAVA_OPTIONS: ",
            "JAVA_TOOL_OPTIONS", "Picked up JAVA_TOOL_OPTIONS: ",
            "_JAVA_OPTIONS", "Picked up _JAVA_OPTIONS: ");

    private final Path workerErrors;
    private final Set<String> launcherNotices = new HashSet<>();
    private final Process process;

    PackagedWorker(Path site) throws IOException {
      this(site, Map.of());
    }

    PackagedWorker(Path site, Map<String, String> environment) throws IOException {
      workerErrors = site.resolve("worker-stderr");
      Path engine = Path.of(System.getProperty("assembly.engineDir"));
      Path probeClasses = installProbe(site);
      var launcher =
          new ProcessBuilder(AuthoringListRuntime.workerCommand(engine, probeClasses))
              .directory(site.toFile())
              .redirectError(workerErrors.toFile());
      launcher.environment().putAll(environment);
      for (var notice : LAUNCHER_NOTICES.entrySet()) {
        String value = launcher.environment().get(notice.getKey());
        if (value != null) launcherNotices.add(notice.getValue() + value + System.lineSeparator());
      }

      process = launcher.start();
    }

    /// Skips only real option notices before startup and preserves every byte of worker stderr.
    String diagnostics() throws IOException {
      String output = Files.readString(workerErrors);
      String marker = WorkerDiagnosticsProbe.STARTED + System.lineSeparator();
      int cursor = 0;

      var remaining = new HashSet<>(launcherNotices);
      while (!output.startsWith(marker, cursor)) {
        int start = cursor;
        String notice =
            remaining.stream()
                .filter(expected -> output.startsWith(expected, start))
                .findFirst()
                .orElseThrow(
                    () -> new AssertionError("unexpected worker startup stderr:\n" + output));
        remaining.remove(notice);
        cursor += notice.length();
      }
      return output.substring(cursor + marker.length());
    }

    /// Patches only the diagnostic entry point so fixture components stay off the module path.
    private static Path installProbe(Path site) throws IOException {
      String resource = WorkerDiagnosticsProbe.class.getName().replace('.', '/') + ".class";
      Path classes = Files.createDirectory(site.resolve("worker-probe"));
      Path entry = classes.resolve(resource);
      Files.createDirectories(entry.getParent());
      try (var bytes = WorkerDiagnosticsProbe.class.getResourceAsStream("/" + resource)) {
        Files.copy(Objects.requireNonNull(bytes, resource), entry);
      }
      return classes;
    }

    void retain(Delivery.Retained retained) throws java.io.IOException {
      Frames.writeControl(process.getOutputStream(), Controls.retained(retained));
    }

    String request(String method, String params) throws Exception {
      String message =
          "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\""
              + method
              + "\""
              + (params == null ? "" : ",\"params\":" + params)
              + "}";
      Frames.writeMessage(process.getOutputStream(), message.getBytes(StandardCharsets.UTF_8));
      try (var reads = Executors.newVirtualThreadPerTaskExecutor()) {
        var response = reads.submit(this::readAndDrain);
        try {
          return response.get(30, TimeUnit.SECONDS);
        } catch (TimeoutException failure) {
          process.destroyForcibly();
          throw new java.io.IOException("packaged worker response timed out", failure);
        } catch (InterruptedException failure) {
          process.destroyForcibly();
          Thread.currentThread().interrupt();
          throw failure;
        }
      }
    }

    /// Drains the authoring executor before the client can close the worker's input.
    private String readAndDrain() throws IOException {
      InputStream input = process.getInputStream();
      String response = readReply(input);

      // The invalid tool list runs on the authoring executor without touching the captured load.
      // The input loop asks again only after that call and its reply have finished.
      Frames.writeMessage(process.getOutputStream(), DRAIN_REQUEST);
      assertEquals(DRAIN_RESPONSE, readReply(input));
      Frames.Frame next = Frames.read(input, Long.MAX_VALUE).orElseThrow();
      var control = assertInstanceOf(Frames.Control.class, next);
      assertInstanceOf(Controls.Take.class, Controls.report(control.value()));

      return response;
    }

    private static String readReply(InputStream input) throws IOException {
      while (true) {
        if (Frames.read(input, Long.MAX_VALUE).orElseThrow() instanceof Frames.Message reply) {
          return new String(reply.body(), StandardCharsets.UTF_8);
        }
      }
    }

    @Override
    public void close() throws java.io.IOException {
      process.getOutputStream().close();
      try {
        if (!process.waitFor(10, TimeUnit.SECONDS)) {
          process.destroyForcibly();
          process.waitFor(10, TimeUnit.SECONDS);
          throw new AssertionError("packaged worker did not exit");
        }
      } catch (InterruptedException failure) {
        Thread.currentThread().interrupt();
        process.destroyForcibly();
        throw new java.io.IOException("interrupted while stopping the worker", failure);
      }
      int status = process.exitValue();
      if (status != 0) {
        throw new AssertionError(
            workerErrors.getParent().getFileName()
                + ": packaged worker exited with "
                + status
                + "\n"
                + Files.readString(workerErrors));
      }
    }
  }

  /// A site that uses the given components.
  private void authoringSite(String uses) throws java.io.IOException {
    writeAuthoringSite(temporary, uses);
  }

  private static void writeAuthoringSite(Path site, String uses) throws java.io.IOException {
    Files.writeString(
        site.resolve("site.ae"),
        "site hall {\n  language = 1\n  uses = ["
            + uses
            + "]\n  dimension = \"minecraft:overworld\"\n  bounds = { min = [0, 0, 0] max = [15, 15, 15] }\n}\n");
  }
}
