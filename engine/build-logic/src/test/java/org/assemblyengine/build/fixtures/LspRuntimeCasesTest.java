package org.assemblyengine.build.fixtures;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.node.ObjectNode;

/// Exercises runtime input materialization against the accepted fixture corpus.
class LspRuntimeCasesTest {
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));

  @TempDir Path temporary;

  @Test
  void enumeratesAndMaterializesEveryCase() throws IOException {
    var cases = LspRuntimeCases.enumerate(FIXTURES);
    assertFalse(cases.isEmpty());
    for (Path fixture : cases) {
      Path site = temporary.resolve(fixture.getFileName());
      var scenario = LspRuntimeCases.materialize(FIXTURES, fixture, site);
      assertTrue(scenario.path("turns").isArray(), fixture.toString());
      assertFalse(LspRuntimeCases.selector(site.resolve(".ae/snapshots")).isEmpty());
      assertFalse(LspRuntimeCases.selector(site.resolve(".ae/registry")).isEmpty());
      assertFalse(LspRuntimeCases.lines(fixture.resolve("client.jsonl"), site).isEmpty());
      assertFalse(LspRuntimeCases.lines(fixture.resolve("server.jsonl"), site).isEmpty());
      assertFalse(LspRuntimeCases.turns(fixture, site, scenario).isEmpty());
    }
  }

  @Test
  void copiesRawBytesAndPreservesInvalidClientPayload() throws IOException {
    Path raw = FIXTURES.resolve("lsp/invalid-disk-overlay");
    Path rawSite = temporary.resolve("raw");
    LspRuntimeCases.materialize(FIXTURES, raw, rawSite);
    assertArrayEquals(
        new byte[] {(byte) 0xff, (byte) 0xfe}, Files.readAllBytes(rawSite.resolve("floor.ae")));

    Path fixture = FIXTURES.resolve("lsp/resync-surrogate");
    Path site = temporary.resolve("surrogate");
    LspRuntimeCases.materialize(FIXTURES, fixture, site);
    assertTrue(
        LspRuntimeCases.lines(fixture.resolve("client.jsonl"), site).stream()
            .anyMatch(line -> line.contains("\\ud800") && line.contains(site.toUri().getPath())));
  }

  @Test
  void projectsTheWorldHandshakeAndPreservesMalformedWireBytes() throws IOException {
    Path fixture = FIXTURES.resolve("lsp/resync-surrogate");
    Path site = temporary.resolve("world");
    var scenario = LspRuntimeCases.materialize(FIXTURES, fixture, site);
    FixtureWorld.stage(site);
    var transcript = new WorldTranscript();
    var turns = LspRuntimeCases.turns(fixture, site, scenario);
    var initial = transcript.project(temporary, site, site, scenario, turns.getFirst());
    assertTrue(initial.client().getFirst().contains("\"worldFormat\":2"));
    assertTrue(initial.client().getFirst().contains("\"assembly\":\"bay\""));
    var malformed = transcript.project(temporary, site, site, scenario, turns.get(2));
    assertTrue(
        malformed.client().stream()
            .anyMatch(line -> line.contains("\\ud800") && line.contains("/bay/floor.ae")));
  }

  @Test
  void appliesWatchedDiskChangesBeforeTheirMessages() throws IOException {
    Path fixture = FIXTURES.resolve("lsp/watched-inputs");
    Path site = temporary.resolve("watched");
    var scenario = LspRuntimeCases.materialize(FIXTURES, fixture, site);
    LspRuntimeCases.applyDisk(site, scenario.path("turns").get(2).path("disk"));
    assertArrayEquals(new byte[] {'a', '\n'}, Files.readAllBytes(site.resolve("data/new.txt")));
  }

  @Test
  void refusesTurnCountsThatLeaveTranscriptMessagesUnconsumed() throws IOException {
    Path fixture = FIXTURES.resolve("lsp/lifecycle");
    Path site = temporary.resolve("lifecycle");
    var scenario = LspRuntimeCases.materialize(FIXTURES, fixture, site);
    ((ObjectNode) scenario.path("turns").get(0)).put("client", 0);
    assertThrows(IOException.class, () -> LspRuntimeCases.turns(fixture, site, scenario));
  }

  @Test
  void retainsIndependentLegacyControlsAndDefaultsCapturedInputs() throws IOException {
    Path fixture = FIXTURES.resolve("serve/members");
    Path site = temporary.resolve("members");
    var scenario = LspRuntimeCases.materialize(FIXTURES, fixture, site);
    var turns = LspRuntimeCases.turns(fixture, site, scenario);
    assertEquals(
        new LspRuntimeCases.LegacyRetained(false, true, true),
        turns.get(3).legacyRetained().orElseThrow());
    assertEquals(
        new LspRuntimeCases.LegacyRetained(true, false, true),
        turns.get(4).legacyRetained().orElseThrow());
    assertEquals(
        new LspRuntimeCases.LegacyRetained(true, true, false),
        turns.get(7).legacyRetained().orElseThrow());
    ((ObjectNode) scenario.path("turns").get(3).path("legacyRetained"))
        .put("inputsCaptured", "false");
    assertThrows(IOException.class, () -> LspRuntimeCases.turns(fixture, site, scenario));
  }

  @Test
  void detectsUnexpectedSourceAndPlanWrites() throws IOException {
    Path fixture = FIXTURES.resolve("lsp/lifecycle");
    Path site = temporary.resolve("site");
    LspRuntimeCases.materialize(FIXTURES, fixture, site);
    var before = LspRuntimeCases.contents(site);
    byte[] source = Files.readAllBytes(site.resolve("floor.ae"));
    Files.writeString(site.resolve("floor.ae"), "changed");
    assertNotEquals(before, LspRuntimeCases.contents(site));

    Files.write(site.resolve("floor.ae"), source);
    Files.createDirectories(site.resolve(".ae/plans/p-unexpected"));
    Files.writeString(site.resolve(".ae/plans/p-unexpected/plan.json"), "{}");
    assertNotEquals(before, LspRuntimeCases.contents(site));
  }
}
