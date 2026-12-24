package org.assemblyengine.build.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.assemblyengine.build.findings.Finding;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import tools.jackson.databind.ObjectMapper;

class ServeReferenceReplayTest {
  private static final Path REPOSITORY =
      Path.of(System.getProperty("assembly.engineDir")).getParent();
  private static final String SERVE_FIXTURES = "engine/conformance/fixtures/serve";
  private static final long QUEUE_BOUND = 64L * 1024 * 1024;
  private static final Set<String> NEEDS_COMPILE =
      Set.of(
          "ae/elements",
          "ae/elementCells",
          "ae/status",
          "ae/workspace/members",
          "ae/workspace/settings",
          "ae/workspace/print",
          "textDocument/codeAction",
          "textDocument/definition",
          "textDocument/references",
          "textDocument/documentSymbol",
          "ae/tool/begin",
          "ae/tool/scratch",
          "ae/job/start");

  @TestFactory
  Stream<DynamicTest> sessionRefusalsAndEdits() throws IOException {
    var contracts = sessionContracts();
    return Stream.of(
            new Coverage("before-bound", Set.of("targeted-order-params-unbound")),
            new Coverage(
                "no-authoring",
                Set.of("unknown-tool-begin", "unknown-tool-scratch", "unknown-solver")),
            new Coverage("members", Set.of("print-incomplete-captured-inputs")),
            new Coverage(
                "print-refusals",
                Set.of("print-order-content-target", "print-order-library-value")),
            new Coverage(
                "print-comments",
                Set.of(
                    "print-replace-three-nested-comments",
                    "print-remove-last-commented",
                    "print-add-comments-only")),
            new Coverage("print-parity", Set.of("edit-applied")),
            new Coverage("settings-groups", Set.of("print-settings", "print-refused-block")),
            new Coverage(
                "settings-protections",
                Set.of(
                    "settings-protections-empty",
                    "settings-protections-one",
                    "settings-protections-many",
                    "settings-protections-unknown",
                    "settings-protections-older-binding",
                    "settings-invalid-params",
                    "settings-other-snapshot",
                    "stale-retained")),
            new Coverage(
                "kits",
                Set.of(
                    "kit-read",
                    "kit-findings",
                    "paint-edits",
                    "paint-new-letter",
                    "paint-unchanged",
                    "paint-refused Unknown section",
                    "paint-refused Unreadable kit",
                    "position-utf16-differs",
                    "section-shown",
                    "section-refused Unknown section",
                    "section-refused Unreadable kit")),
            new Coverage("kits-any-state", Set.of("kit-read", "paint-new-letter", "section-shown")))
        .map(sample -> dynamicTest(sample.name(), () -> replaySession(sample, contracts)));
  }

  @TestFactory
  Stream<DynamicTest> readerAndCompileTransitions() {
    return Stream.of(
            new Coverage(
                "reader-refuses",
                Set.of("worker-request-before-initialize", "worker-request-while-resyncing")),
            new Coverage(
                "reader-job-priority",
                Set.of(
                    "readiness-pending-before-queued-start",
                        "readiness-accepted-before-running-job",
                    "tool-refused-while-start-queued", "move-dropped-while-job-runs")),
            new Coverage(
                "compile-overflow",
                Set.of("overflow-resync", "partial-wait-restored", "retained-across-restart")),
            new Coverage(
                "compile-time-limit",
                Set.of(
                    "target-refused-while-blocked",
                    "tolerant-while-blocked",
                    "unblocked-by-change")),
            new Coverage("kits-compile-stopped", Set.of("tolerant-while-blocked")),
            new Coverage("change-during-stuck", Set.of("scheduled-after-change-during-stuck")),
            new Coverage(
                "compile-exited",
                Set.of(
                    "exited-waits-for-request",
                    "compile-restarted-on-demand",
                    "late-response-dropped")),
            new Coverage(
                "restart-notifications",
                Set.of(
                    "notification-dropped-after-stop",
                    "carried resynchronize",
                    "partial-wait-restored")),
            new Coverage(
                "machine-failure", Set.of("compile-exited", "worker-exited", "front-failed")))
        .map(sample -> dynamicTest(sample.name(), () -> replayTrace(sample)));
  }

  private static ServeSession.Contracts sessionContracts() throws IOException {
    var member = new ObjectMapper().createObjectNode().put("protocol", 1);
    member.putArray("namespaces").add("job").add("tool").add("workspace");
    return new ServeSession.Contracts(
        LspFixtures.language(REPOSITORY),
        LspFixtures.capabilities(LspFixtures.Encoding.UTF32).path("capabilities"),
        member,
        schema("serve-settings-params.schema.json"),
        Map.of(
            "ae/workspace/members", schema("serve-members.schema.json"),
            "ae/workspace/settings", schema("serve-settings.schema.json"),
            "ae/workspace/print", schema("serve-print.schema.json"),
            "ae/workspace/kit", schema("serve-kit.schema.json"),
            "ae/workspace/paint", schema("serve-paint.schema.json")));
  }

  private static ContractSchemas.Loaded schema(String name) throws IOException {
    var reading = ContractSchemas.load(REPOSITORY, name);
    assertEquals(List.of(), reading.findings());
    return reading.loaded().orElseThrow();
  }

  private static void replaySession(Coverage sample, ServeSession.Contracts contracts)
      throws IOException {
    String path = SERVE_FIXTURES + "/" + sample.name();
    var repository =
        new ServeSession.Repository(REPOSITORY, path, FixtureRoots.resolve(REPOSITORY, path));
    var findings = new ArrayList<Finding>();
    Set<String> observed = ServeSession.check(repository, contracts, findings);
    assertEquals(List.of(), findings);
    assertTrue(observed.containsAll(sample.facts()), observed::toString);
  }

  private static void replayTrace(Coverage sample) throws IOException {
    String path = SERVE_FIXTURES + "/" + sample.name() + "/trace.txt";
    var findings = new ArrayList<Finding>();
    Set<String> observed =
        ServeTraces.check(
            path,
            Files.readAllLines(FixtureRoots.resolve(REPOSITORY, path)),
            QUEUE_BOUND,
            NEEDS_COMPILE,
            findings);
    assertEquals(List.of(), findings);
    assertTrue(observed.containsAll(sample.facts()), observed::toString);
  }

  private record Coverage(String name, Set<String> facts) {}
}
