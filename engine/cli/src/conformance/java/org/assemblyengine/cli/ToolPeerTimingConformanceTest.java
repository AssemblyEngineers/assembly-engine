package org.assemblyengine.cli;

import static org.assemblyengine.cli.ToolGesturesConformanceTest.JSON;
import static org.assemblyengine.cli.ToolGesturesConformanceTest.node;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import fixture.toolpeers.EnginePart;
import fixture.toolpeers.authoring.Drawing;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;

/// Observe cost without a machine-dependent threshold. Each move reaches the real isolated
/// callback. Count distinct restricted element identities and remove the other file after opening.
@Execution(ExecutionMode.SAME_THREAD)
class ToolPeerTimingConformanceTest {
  @TempDir Path site;

  @Test
  void firstReadOfFiveHundredElements() throws Exception {
    try (var worker = grid(10, 25)) {
      System.setProperty("assembly.toolpeers.question", "all");
      open(worker);
      String[] stats = System.getProperty("assembly.toolpeers.all").split(",", -1);
      assertEquals(500, Integer.parseInt(stats[0]));
      System.out.println("lines=500 firstUnrestrictedReadNs=" + stats[1]);
    } finally {
      System.clearProperty("assembly.toolpeers.question");
      System.clearProperty("assembly.toolpeers.all");
      System.clearProperty("assembly.toolpeers.view");
    }
  }

  @Test
  void repeatedMovesOnTheSixtyLineGrid() throws Exception {
    measure(5, 6, 10);
  }

  /// The five-by-six case has the same coordinates as the trial grid without its junctions.
  private static String lines(int rows, int columns) {
    var design = new StringBuilder();
    for (int row = 0; row < rows; row++) {
      for (int col = 0; col < columns; col++) {
        int x = 48 + col * 48;
        int z = 48 + row * 48;
        design.append(
            "line east_%d_%d { path = [[%d,65,%d],[%d,65,%d]] }\n"
                .formatted(row, col, x - 28, z, x + 28, z));
        design.append(
            "line south_%d_%d { path = [[%d,65,%d],[%d,65,%d]] }\n"
                .formatted(row, col, x, z - 28, x, z + 28));
      }
    }
    return design.toString();
  }

  private WorkerGestureFixture grid(int rows, int columns) throws Exception {
    var extension =
        new WorkerGestureFixture.Extension(
            "fixture.toolpeers",
            "0.2.18",
            EnginePart.class,
            Drawing.class,
            "",
            "0.5.25",
            Map.of("lines.ae", lines(rows, columns)),
            Optional.empty());
    var library = Map.of("data/plain.aekit", ToolPeersConformanceTest.plainKit());
    return new WorkerGestureFixture(site, extension, library, "[1300,320,500]");
  }

  private static void open(WorkerGestureFixture worker) throws Exception {
    var opened =
        node(
            worker.request(
                "scratch",
                """
                {"component":"fixture.toolpeers","tool":"draw","kind":"stroke","name":"draft","path":"route.ae"}
                """));
    assertEquals("1", opened.path("result").path("session").asString(), opened.toString());
  }

  private void measure(int rows, int columns, int laps) throws Exception {
    int count = rows * columns * 2;
    try (var worker = grid(rows, columns)) {
      open(worker);
      assertEquals(count, worker.binding().facts().elements().size());
      Files.delete(site.resolve("lines.ae"));
      move(worker, 48, 48);
      var first = System.getProperty("assembly.toolpeers.first");
      for (int lap = 0; lap < laps; lap++) {
        for (int row = 0; row < rows; row++) {
          for (int col = 0; col < columns; col++) {
            move(worker, 48 + col * 48, 48 + row * 48);
          }
        }
      }
      String[] stats = System.getProperty("assembly.toolpeers.moves").split(",", -1);
      assertEquals(1 + laps * rows * columns, Integer.parseInt(stats[0]));
      assertEquals(count, Integer.parseInt(stats[1]));
      assertTrue(Files.notExists(site.resolve("lines.ae")));
      System.out.println(
          "lines="
              + count
              + " firstReadNs="
              + first
              + " queries="
              + stats[0]
              + " distinctPeerViews="
              + stats[1]
              + " repeatedReadNs="
              + stats[2]);
    } finally {
      System.clearProperty("assembly.toolpeers.first");
      System.clearProperty("assembly.toolpeers.moves");
      System.clearProperty("assembly.toolpeers.view");
    }
  }

  private static void move(WorkerGestureFixture worker, int x, int z) throws Exception {
    ToolPeersConformanceTest.move(
        worker,
        JSON.createArrayNode().add(x).add(0).add(z),
        JSON.createArrayNode().add(x).add(65).add(z));
  }
}
