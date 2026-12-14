package org.assemblyengine.build.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

/// Checks classification and saved-edit parity failures at the runtime harness boundary.
class ServeRuntimeConformanceTest {
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final ObjectMapper JSON = new ObjectMapper();
  @TempDir Path temporary;

  @Test
  void requiredSessionsRejectMissingOrEmpty() throws Exception {
    assertEquals(
        ServeRuntimeConformance.SESSIONS,
        ServeRuntimeConformance.sessions(FIXTURES.resolve("serve")));
    Path serve = Files.createDirectory(temporary.resolve("serve"));
    assertThrows(IOException.class, () -> ServeRuntimeConformance.sessions(serve));
    for (String name : ServeRuntimeConformance.SESSIONS) {
      Path session = Files.createDirectory(serve.resolve(name));
      Files.createFile(session.resolve("scenario.json"));
    }
    assertEquals(ServeRuntimeConformance.SESSIONS, ServeRuntimeConformance.sessions(serve));
    Files.delete(serve.resolve("print/scenario.json"));
    assertThrows(IOException.class, () -> ServeRuntimeConformance.sessions(serve));
    Files.createFile(serve.resolve("print/scenario.json"));
    Files.createDirectories(serve.resolve("new-session"));
    Files.createFile(serve.resolve("new-session/client.jsonl"));
    assertThrows(IOException.class, () -> ServeRuntimeConformance.sessions(serve));
  }

  @Test
  void printParityReachesEditedCompile() throws Exception {
    var parity = observedPrint();
    parity.finish(() -> {
      String saved = Files.readString(temporary.resolve("site/decks.ae"));
      assertTrue(saved.contains("grade = 5.0"));
      assertTrue(!saved.contains("grade = 6.25"));
      return JSON.createArrayNode();
    });
  }

  @Test
  void parityRejectsDifferentFindings() throws Exception {
    var parity = observedPrint();
    publishFinding(parity);
    var finding =
        JSON.readTree(
            """
            [{"code":"AE2001","cause":"different","path":"decks.ae","message":"finding"}]
            """);
    IOException failure = assertThrows(IOException.class, () -> parity.finish(() -> finding));
    assertTrue(failure.getMessage().contains("plan findings"));
  }

  @Test
  void parityMatchesGroupedFindings() throws Exception {
    var parity = observedPrint();
    publishFinding(parity);
    var finding =
        JSON.readTree(
            """
            [{"code":"AE2001","cause":"unknown","path":"decks.ae","message":"finding"}]
            """);
    parity.finish(() -> finding);
  }

  @Test
  void diagnosedPathsMustBeClearedByTheNextCompile() throws Exception {
    var parity = observedPrint();
    publishFinding(parity);
    var turn =
        new LspRuntimeCases.Turn(
            List.of(), List.of(), JSON.createObjectNode(), true, Optional.empty());
    IOException failure = assertThrows(IOException.class, () -> parity.accept(turn, List.of()));
    assertTrue(failure.getMessage().contains("previously diagnosed path"));
    String uri = temporary.resolve("site/decks.ae").toUri().toASCIIString();
    String clear =
        """
        {"jsonrpc":"2.0","method":"textDocument/publishDiagnostics","params":{"uri":"%s","version":2,"diagnostics":[]}}
        """
            .formatted(uri);
    parity.accept(turn, List.of(clear));
    parity.finish(JSON::createArrayNode);
  }

  private void publishFinding(ServeRuntimeParity parity) throws Exception {
    String uri = temporary.resolve("site/decks.ae").toUri().toASCIIString();
    String publication =
        """
        {"jsonrpc":"2.0","method":"textDocument/publishDiagnostics","params":{"uri":"%s","version":2,
        "diagnostics":[{"code":"AE2001","data":{"cause":"unknown","name":null,"line":null,
        "column":null,"catalogMessage":"finding","cells":[],"cellsOmitted":0}}]}}
        """
            .formatted(uri);
    var turn =
        new LspRuntimeCases.Turn(
            List.of(), List.of(), JSON.createObjectNode(), true, Optional.empty());
    parity.accept(turn, List.of(publication));
  }

  /// Feeds the selected case's independent messages through the same observer as real replay.
  private ServeRuntimeParity observedPrint() throws Exception {
    Path fixture = FIXTURES.resolve("serve/print-parity");
    Path site = temporary.resolve("site");
    var scenario = LspRuntimeCases.materialize(FIXTURES, fixture, site);
    var parity = new ServeRuntimeParity(site);
    for (LspRuntimeCases.Turn turn : LspRuntimeCases.turns(fixture, site, scenario)) {
      parity.accept(turn, turn.server());
    }
    return parity;
  }
}
