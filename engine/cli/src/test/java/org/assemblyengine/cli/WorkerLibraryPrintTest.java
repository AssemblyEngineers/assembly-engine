package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// A tool's proposal can name a file of a locked library, which the worker's print looks up in the
/// library ids of the binding it was given.
class WorkerLibraryPrintTest {
  private static final WorkerGestureFixture.Extension NAMING =
      new WorkerGestureFixture.Extension(
          "fixture.library",
          "0.2.0",
          fixture.library.engine.Entry.class,
          fixture.library.Tools.class,
          "route a {}\n");

  @TempDir Path site;

  @Test
  void commitsAProposalThatNamesALibrarysFile() throws Exception {
    try (var worker =
        new WorkerGestureFixture(site, NAMING, Map.of("data/beams.txt", "a beam\n"))) {
      var begun = worker.begin("name_file");
      assertTrue(begun.members().containsKey("result"), begun::toString);

      var committed = worker.request("commit", "{\"session\":\"1\"}");

      String sent = new String(CanonicalJson.write(committed), StandardCharsets.UTF_8);
      assertTrue(sent.contains("file = \\\"fixture.halls:beams.txt\\\""), sent);
    }
  }
}
