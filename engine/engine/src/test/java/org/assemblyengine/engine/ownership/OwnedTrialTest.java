package org.assemblyengine.engine.ownership;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Function;
import org.assemblyengine.engine.index.IndexSites;
import org.assemblyengine.engine.solve.WholeOwnership;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.world.snapshot.SnapshotView;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Compare one point with a whole answer, each from a fresh reader. Run with :engine:test --tests
/// "*OwnedTrialTest" -PwholeOwnershipCost=1000000.
class OwnedTrialTest {
  private static final String DIMENSION = "minecraft:overworld";
  private static final Content AIR = new Content.Plain("minecraft:air", Map.of());
  private static final Content STONE = new Content.Plain("minecraft:stone", Map.of());
  private static final Content LOG = new Content.Plain("minecraft:oak_log", Map.of("axis", "y"));
  @TempDir Path root;

  @Test
  void compare() throws Exception {
    compare(false);
  }

  @Test
  void mixed() throws Exception {
    compare(true);
  }

  /// Construct the same store once for each paired process.
  private void compare(boolean mixed) throws Exception {
    var java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
    var child =
        new ProcessBuilder(java, "--add-modules", "ALL-DEFAULT", "-XshowSettings:vm", "-version")
            .redirectErrorStream(true)
            .start();
    System.out.println(new String(child.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
    assertEquals(0, child.waitFor());
    int size = Integer.getInteger("wholeOwnershipCost", 1000000);
    assertTrue(size == 1000000 || size == 2000000);
    for (int start = 0; start < size; start += 100000) make(start, mixed);
    for (String heap :
        size == 1000000 && !mixed ? List.of("-Xmx2g", "-Xmx4g") : List.of("-Xmx2g")) {
      var reader =
          new ProcessBuilder(
                  java,
                  heap,
                  "--add-modules",
                  "ALL-DEFAULT",
                  "-cp",
                  System.getProperty("java.class.path"),
                  Reader.class.getName(),
                  root.toString(),
                  Integer.toString(size),
                  Boolean.toString(mixed))
              .redirectErrorStream(true)
              .start();
      System.out.println(
          heap + " " + new String(reader.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
      assertEquals(0, reader.waitFor());
    }
  }

  /// Only the reader runs in a constrained worker. Fixture construction uses a separate heap.
  static final class Reader {
    private Reader() {}

    /// Record the shared store's control, answer and replay measurements.
    public static void main(String[] args) throws Exception {
      var root = Path.of(args[0]);
      int size = Integer.parseInt(args[1]);
      Function<org.assemblyengine.extension.api.space.Position, Optional<Content>> capture =
          Boolean.parseBoolean(args[2]) ? capture(size)::read : _ -> Optional.of(STONE);
      measure(
          "one",
          () -> {
            var at = new org.assemblyengine.extension.api.space.Position(0, 0, 0);
            assertEquals(
                Map.of(at, "target"), store(root, capture).writers(List.of(at)).orElseThrow());
          });
      var answer = new AtomicReference<WholeOwnership.Saved>();
      measure(
          "whole",
          () -> {
            var result = store(root, capture).whole("target");
            assertEquals(size, result.positions().size());
            answer.set(result.saved());
          });
      measure(
          "replay",
          () -> assertTrue(store(root, capture).matchesWhole("target", answer.get(), () -> "")));
    }
  }

  /// Ten merged receipts keep each request well inside the protocol's body limit.
  private void make(int start, boolean mixed) throws Exception {
    var units = new ArrayList<List<Cell>>();
    for (int index = start; index < start + 100000; index++) {
      var at = new Position(index % 100, index / 10000, index / 100 % 100);
      units.add(List.of(new Cell(at, AIR, mixed && at.x() % 2 != 0 ? LOG : STONE)));
    }
    String id = "p-%016d".formatted(start);
    var receipt =
        IndexSites.done(
            root,
            id,
            number -> new TransactionRequest(id + ":" + number, DIMENSION, 1200, Map.of(), units));
    var request = new TransactionRequest(id + ":" + receipt.id(), DIMENSION, 1200, Map.of(), units);
    IndexSites.merge(root, receipt, IndexSites.plan(id, request, "target"));
  }

  /// Sample total heap use instead of adding independent pool peaks.
  private static void measure(String label, Runnable run) throws InterruptedException {
    var memory = ManagementFactory.getMemoryMXBean();
    memory.gc();
    long before = memory.getHeapMemoryUsage().getUsed();
    var peak = new AtomicLong(before);
    var stop = new AtomicBoolean();
    var sampler =
        Thread.ofPlatform()
            .start(() -> {
              while (!stop.get()) {
                peak.accumulateAndGet(memory.getHeapMemoryUsage().getUsed(), Math::max);
                LockSupport.parkNanos(1000000);
              }
            });
    long start = System.nanoTime();
    try {
      run.run();
    } finally {
      stop.set(true);
      sampler.join();
    }
    long elapsed = (System.nanoTime() - start) / 1000000;
    long after = memory.getHeapMemoryUsage().getUsed();
    System.out.println(
        label
            + " elapsed ms "
            + elapsed
            + " baseline "
            + before
            + " peak "
            + Math.max(peak.get(), after)
            + " end "
            + after);
  }

  /// Encode and read the protocol snapshot, with alternating states in every row and air outside
  /// the element. The captured world stays live during each heap measurement.
  private static SnapshotView capture(int size) {
    int layers = size / 10000;
    int height = (layers + 15) / 16 * 16;
    var chunks = new ArrayList<SnapshotChunk>();
    for (int cz = 0; cz < 7; cz++) {
      for (int cx = 0; cx < 7; cx++) {
        chunks.add(chunk(cx, cz, layers, height));
      }
    }
    var snapshot = new Snapshot(DIMENSION, 1200, 0, height, new Snapshot.Area(0, 0, 7, 7), chunks);
    var read = (Parsed.Accepted<Snapshot>) Snapshot.read(snapshot.toBytes());
    return new SnapshotView(StoredSnapshot.of(read.value()));
  }

  /// The last chunks cover just four occupied columns or rows, with the rest of the capture air.
  private static SnapshotChunk chunk(int cx, int cz, int layers, int height) {
    var runs = new ArrayList<SnapshotChunk.Run>();
    int previous = -1;
    int count = 0;
    for (int i = 0; i < 256 * height; i++) {
      int x = cx * 16 + i % 16;
      int z = cz * 16 + i / 16 % 16;
      int state = x < 100 && z < 100 && i / 256 < layers ? x % 2 : 2;
      if (state != previous && count > 0) {
        runs.add(new SnapshotChunk.Run(previous, count));
        count = 0;
      }
      previous = state;
      count++;
    }
    runs.add(new SnapshotChunk.Run(previous, count));
    var palette =
        runs.getLast().paletteIndex() == 2 ? List.of(STONE, LOG, AIR) : List.of(STONE, LOG);
    return new SnapshotChunk.Ok(new ChunkPos(cx, cz), palette, runs);
  }

  /// Each measurement starts without an index, receipts or request cache.
  private static ElementWrites store(
      Path root,
      Function<org.assemblyengine.extension.api.space.Position, Optional<Content>> capture) {
    return new ElementWrites(
        root, ElementWrites.Reads.of(root), DIMENSION, capture, Set.of("target"), _ -> true);
  }
}
