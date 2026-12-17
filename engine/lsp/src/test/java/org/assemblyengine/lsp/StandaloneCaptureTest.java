package org.assemblyengine.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.workspace.CheckpointCodec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Captures the compile and its retained binding as one publication.
class StandaloneCaptureTest {
  private static final Path FIXTURE =
      Path.of(System.getProperty("assembly.fixtureRoot"), "plan-directory", "one-box");

  @TempDir Path site;

  @Test
  void retainsTheSavedCompileAndItsCheckpoint() throws Exception {
    Files.copy(FIXTURE.resolve("site.ae"), site.resolve("site.ae"));
    Files.copy(FIXTURE.resolve("floor.ae"), site.resolve("floor.ae"));

    var capture = StandaloneCapture.compile(site, EditorInputs.NONE);
    var bound = CheckpointCodec.read(capture.checkpoint().orElseThrow());
    assertTrue(bound.hasCapturedIdentity());
    assertEquals(capture.result().bound().orElseThrow().elements().size(), bound.elements().size());
    assertEquals(capture.result().sources().keySet(), bound.sources().keySet());
  }

  @Test
  void returnsFindingsWhenTheSiteCannotBind() throws Exception {
    var capture = StandaloneCapture.compile(site, EditorInputs.NONE);
    assertTrue(capture.checkpoint().isEmpty());
    assertTrue(
        capture.result().findings().stream()
            .anyMatch(finding -> finding.standing() != Finding.Standing.WARNING));
  }
}
