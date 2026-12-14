package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.serve.Delivery;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Registration reads captured kind facts even when the load has no bound checkpoint.
class WorkerGestureListingTest {
  @TempDir Path site;

  @Test
  void listsHandlesOnlyToolsWithoutABoundCheckpoint() throws Exception {
    try (var worker = new WorkerGestureFixture(site)) {
      String tools =
          new String(CanonicalJson.write(worker.listed(worker.kinds())), StandardCharsets.UTF_8);
      assertTrue(tools.contains("\"name\":\"spatial\""), tools);
      assertTrue(tools.contains("\"name\":\"shape\""), tools);
    }
  }

  @Test
  void rejectsMistypedHandledMembersWithoutABoundCheckpoint() throws Exception {
    try (var worker = new WorkerGestureFixture(site)) {
      var kinds =
          worker.kinds().stream()
              .map(kind ->
                  kind.name().equals("route")
                      ? new Delivery.Kind(
                          kind.component(),
                          kind.name(),
                          Map.of("shape", "INTEGER", "height", "INTEGER"))
                      : kind)
              .toList();
      assertEquals(0, worker.listed(kinds).elements().size());
    }
  }
}
