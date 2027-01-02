package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.authoring.api.StoreFile;
import org.assemblyengine.authoring.api.StoreName;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.solve.DesignRewrite;
import org.assemblyengine.serve.Delivery;
import org.assemblyengine.serve.ToolBinding;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins that a standalone result applies the acceptance order with the binding its solve holds, so
/// projecting the result never reads the solved checkpoint a second time.
class WorkerResultTest {
  private static final long NO_SESSIONS = 0;
  private static final long NO_SERVE = 0;

  @TempDir Path site;

  @Test
  void projectsAStandaloneResultWithTheBindingOfItsSolve() throws IOException {
    // No binding can be read from this checkpoint, so a projection that read it would fail.
    var retained = retained(new JsonObject(Map.of()));
    var binding =
        new ToolBinding(
            "generation",
            Optional.empty(),
            Map.of(),
            Map.of(),
            Optional.empty(),
            new ToolBinding.Facts(
                List.of(), List.of(), Optional.empty(), Optional.empty(), Optional.empty()));

    JsonObject projected = WorkerResult.response(site, record(), retained, binding);

    assertEquals(
        new JsonObject(Map.of("reason", new JsonString("unknown_element"))),
        projected.members().get("refused"));
    var refused =
        assertThrows(
            IllegalArgumentException.class, () -> WorkerResult.response(site, record(), retained));
    assertEquals("unsupported checkpoint format", refused.getMessage());
  }

  /// The site has no directory for the job, so nothing of either solve can be staged.
  @Test
  void aJobDirectoryThatCannotBeOpenedNamesWhatWasToBeStagedFirst() throws IOException {
    Files.createDirectories(site.resolve(".ae/jobs"));
    var proposed = List.of(solvedFile("solved"), solvedFile("formation"));
    var store = new StoreFile(StoreName.parse("layout"), ByteBuffer.allocate(1));

    for (var expected :
        Map.of("solution", List.<StoreFile>of(), "store", List.of(store)).entrySet()) {
      var refused =
          assertThrows(
              IllegalArgumentException.class,
              () -> WorkerResult.stage(site, "job", proposed, expected.getValue()));
      assertEquals("cannot stage " + expected.getKey(), refused.getMessage());
    }
  }

  private static DesignRewrite.SolvedFile solvedFile(String member) {
    return new DesignRewrite.SolvedFile(
        member, "data/solved/grade." + member, new EditorResult.Source(new byte[] {1}));
  }

  /// A completed solve's record whose acceptance names an element the binding does not hold.
  private static JsonObject record() {
    var acceptance =
        new JsonObject(
            Map.of(
                "path", new JsonString("grade.ae"),
                "element", new JsonString("grade")));
    return new JsonObject(
        Map.of(
            "job",
            new JsonString("job"),
            "edit",
            JsonNull.NULL,
            "refused",
            JsonNull.NULL,
            "acceptance",
            acceptance));
  }

  private Delivery.Retained retained(JsonObject checkpoint) {
    var current =
        new Delivery.Current(
            new JsonObject(Map.of("rootUri", new JsonString(site.toUri().toString()))), List.of());
    var load =
        new Delivery.Load(
            Map.of(),
            List.of(),
            List.of(),
            Optional.of(checkpoint),
            NO_SESSIONS,
            current,
            NO_SERVE);
    return new Delivery.Retained(Optional.of("generation"), false, Optional.of(load));
  }
}
