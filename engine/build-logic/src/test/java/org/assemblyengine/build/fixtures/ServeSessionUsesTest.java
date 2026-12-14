package org.assemblyengine.build.fixtures;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.build.findings.Finding;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ServeSessionUsesTest {
  private static final Path REPOSITORY =
      Path.of(System.getProperty("assembly.engineDir")).getParent();
  @TempDir Path temp;

  @Test
  void libraryUsesItsOwnManifest() throws Exception {
    var language = LspFixtures.language(REPOSITORY);
    var site =
        language
            .read(
                "site.ae",
                "site root { uses = [\"fixture.root\"] }\n".getBytes(StandardCharsets.UTF_8))
            .source();
    Path library = temp.resolve(".ae/libraries/abc");
    Files.createDirectories(library);
    Files.writeString(library.resolve("library.json"), "{\"uses\":[\"fixture.library\"]}");

    assertTrue(
        ServeSession.usesComponent(
            ".ae/libraries/abc/design.ae", "fixture.library", Map.of("site.ae", site), temp));
    assertFalse(
        ServeSession.usesComponent(
            ".ae/libraries/abc/design.ae", "fixture.root", Map.of("site.ae", site), temp));
    assertTrue(
        ServeSession.usesComponent("design.ae", "fixture.root", Map.of("site.ae", site), temp));
    assertFalse(
        ServeSession.usesComponent("design.ae", "fixture.library", Map.of("site.ae", site), temp));
  }

  @Test
  void queuedStartPrecedesMalformedBegin() {
    var findings = new ArrayList<Finding>();
    var facts =
        ServeTraces.check(
            "trace",
            List.of(
                "client request 1 ae/job/start 100 component=fixture.gate element=steep snapshot=aaaa solver=profile",
                "client request 2 ae/tool/begin 1",
                "= worker #1 ae/job/start",
                "= client #2 error -32803 Job running start=1"),
            100000,
            Set.of(),
            findings);

    assertTrue(findings.isEmpty(), findings.toString());
    assertTrue(facts.contains("tool-refused-while-start-queued"), facts.toString());
  }
}
