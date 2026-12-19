package org.assemblyengine.build.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

/// Checks that the initial identity follows site inputs rather than process state.
class LspRuntimeInitialSnapshotTest {
  private static final Path ENGINE = Path.of(System.getProperty("assembly.engineDir"));
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));

  @TempDir Path temporary;

  @Test
  void derivesStableIdentityAndDetectsChangedInputs() throws Exception {
    Path fixture = FIXTURES.resolve("lsp/lifecycle");
    Path site = temporary.resolve("site");
    LspRuntimeCases.materialize(FIXTURES, fixture, site);
    String original = LspRuntimeInitialSnapshot.of(ENGINE.getParent(), site);
    assertTrue(original.matches("[0-9a-f]{64}"));
    assertEquals(original, LspRuntimeInitialSnapshot.of(ENGINE.getParent(), site));

    Files.createDirectory(site.resolve("data"));
    Files.writeString(site.resolve("data/new.txt"), "changed");
    assertNotEquals(original, LspRuntimeInitialSnapshot.of(ENGINE.getParent(), site));
  }

  @Test
  void agreesWithAnIndependentlyValidatedInitialGolden() throws Exception {
    Path fixture = FIXTURES.resolve("lsp/mixed-overlap");
    Path site = temporary.resolve("mixed");
    LspRuntimeCases.materialize(FIXTURES, fixture, site);
    String response = LspRuntimeCases.lines(fixture.resolve("server.jsonl"), site).get(3);
    String expected =
        new ObjectMapper().readTree(response).path("result").path("snapshot").asString();
    assertEquals(expected, LspRuntimeInitialSnapshot.of(ENGINE.getParent(), site));
  }

  @Test
  void agreesWithAnOpenBufferGoldenAndDistinguishesVersionsAndDiskAbsence() throws Exception {
    Path fixture = FIXTURES.resolve("lsp/stale-recovery");
    Path site = temporary.resolve("open");
    LspRuntimeCases.materialize(FIXTURES, fixture, site);

    var json = new ObjectMapper();
    var opened =
        json.readTree(LspRuntimeCases.lines(fixture.resolve("client.jsonl"), site).get(2))
            .path("params")
            .path("textDocument");
    var buffer =
        new LspRuntimeInitialSnapshot.Buffer(
            opened.path("text").asString(), opened.path("version").asInt());
    String expected =
        json.readTree(LspRuntimeCases.lines(fixture.resolve("server.jsonl"), site).get(1))
            .path("result")
            .path("snapshot")
            .asString();
    assertEquals(
        expected,
        LspRuntimeInitialSnapshot.of(ENGINE.getParent(), site, Map.of("floor.ae", buffer)));

    var newer = new LspRuntimeInitialSnapshot.Buffer(buffer.text(), buffer.version() + 1);
    assertNotEquals(
        expected,
        LspRuntimeInitialSnapshot.of(ENGINE.getParent(), site, Map.of("floor.ae", newer)));
    Files.delete(site.resolve("floor.ae"));
    assertNotEquals(
        expected,
        LspRuntimeInitialSnapshot.of(ENGINE.getParent(), site, Map.of("floor.ae", buffer)));
  }
}
