package org.assemblyengine.cli;

import static org.assemblyengine.cli.ToolGesturesConformanceTest.node;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.management.ThreadMXBean;
import fixture.toolpeers.EnginePart;
import fixture.toolpeers.authoring.SequenceDrawing;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Times real worker requests, including the response frame but excluding Studio and process I/O.
class SequencePreviewTimingConformanceTest {
  @TempDir Path site;

  @Test
  void unrestrictedFiveHundredLines() throws Exception {
    measure(10, 25, "all");
  }

  @Test
  void nearbySixtyLines() throws Exception {
    measure(5, 6, "near");
  }

  private void measure(int rows, int columns, String query) throws Exception {
    String design =
        ToolPeerTimingConformanceTest.lines(rows, columns) + "settings style { rise = 5 }\n";
    var extension =
        new WorkerGestureFixture.Extension(
            "fixture.toolpeers",
            "0.2.19",
            EnginePart.class,
            SequenceDrawing.class,
            "stroke draft { path = [[1,0,1],[2,0,1]] }\n",
            "0.5.25",
            Map.of("lines.ae", design),
            Optional.empty());
    var library = Map.of("data/plain.aekit", ToolPeersConformanceTest.plainKit());
    try (var worker = new WorkerGestureFixture(site, extension, library, "[1300,320,500]")) {
      int count = rows * columns * 2;
      assertEquals(count + 1, worker.binding().facts().elements().size());
      assertEquals("1", node(worker.begin("draw")).path("result").path("session").asString());
      Files.delete(site.resolve("lines.ae"));
      Files.delete(site.resolve("route.ae"));
      System.setProperty("assembly.sequence.timing", query);
      var memory = (ThreadMXBean) ManagementFactory.getThreadMXBean();
      assertTrue(memory.isThreadAllocatedMemoryEnabled());
      var callback = new long[301];
      var framed = new long[301];
      var allocated = new long[301];
      for (int i = 0; i < callback.length; i++) {
        int x = 48 + i % columns * 48;
        int z = 48 + i / columns % rows * 48;
        var request =
            """
            {"session":"1","gesture":{"type":"sequence","points":[[%d,65,%d]],"explicitHeights":[0]}}
            """
                .formatted(x, z);
        long before = memory.getCurrentThreadAllocatedBytes();
        long start = System.nanoTime();
        var response = worker.request("preview-sequence", request);
        framed[i] = System.nanoTime() - start;
        allocated[i] = memory.getCurrentThreadAllocatedBytes() - before;
        callback[i] = Long.parseLong(System.clearProperty("assembly.sequence.callback"));
        assertEquals(
            "join at 65, gap 0, explicit [0]",
            node(response).path("result").path("text").asString());
      }
      assertFalse(Files.exists(site.resolve("route.ae")));
      assertFalse(Files.exists(site.resolve("lines.ae")));
      System.out.println(
          "lines="
              + count
              + " query="
              + query
              + " requests=301 peerLookups=301 settingLookups=301");
      print("callbackNs", callback);
      print("framedWorkerNs", framed);
      print("workerAllocatedBytes", allocated);
    } finally {
      System.clearProperty("assembly.sequence.timing");
      System.clearProperty("assembly.sequence.callback");
    }
  }

  /// The first request is separate from the 300 warm requests. Use nearest-rank percentiles.
  private static void print(String unit, long[] observations) {
    var warm = Arrays.copyOfRange(observations, 1, observations.length);
    Arrays.sort(warm);
    System.out.println(
        unit
            + " first="
            + observations[0]
            + " median="
            + (warm[149] + warm[150]) / 2
            + " p95="
            + warm[284]
            + " worst="
            + warm[299]
            + " total="
            + Arrays.stream(warm).sum());
  }
}
