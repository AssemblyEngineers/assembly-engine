package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryType;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.ownership.ElementWrites;
import org.assemblyengine.engine.ownership.OriginalHistory;
import org.assemblyengine.engine.plan.compose.WriteCell;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.solve.OriginalBlocks;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// A deep history with its only relevant write at the very start. The current world is air.
class OriginalHistoryCostTest {
  private static final int CELLS = 10_000;
  private static final int RECEIPTS = 1_000;
  private static final int WIDTH = 100;
  private static final BlockState STONE = new BlockState("minecraft:stone", Map.of());

  @TempDir Path root;

  @Test
  void aBatchAndIndividualQuestionsShareOneScanPerCapture() throws IOException {
    var site = new OriginalSite(root);
    var positions =
        IntStream.range(0, CELLS)
            .mapToObj(number -> new Position(number % WIDTH, 64, number / WIDTH))
            .toList();
    var cleared =
        positions.stream()
            .map(at -> new WriteCell(at, PlanData.STONE, PlanData.AIR, Optional.empty(), List.of()))
            .toList();
    var first = site.plan(OriginalSite.DIMENSION, cleared, List.of(), List.of(), 0);
    site.apply(first.request(OptionalInt.empty()).orElseThrow(), Map.of(), CELLS);
    for (int i = 1; i < RECEIPTS; i++) {
      var at = new Position(i, 64, WIDTH);
      var write = PlanData.write(at, PlanData.AIR, PlanData.DIRT, "grade");
      var plan = site.plan(OriginalSite.DIMENSION, List.of(write), List.of(), List.of(), 0);
      site.apply(plan.request(OptionalInt.empty()).orElseThrow(), Map.of(), 1);
    }
    long bytes = 0;
    try (var files = Files.walk(root)) {
      for (var file : files.filter(Files::isRegularFile).toList()) bytes += Files.size(file);
    }
    measure(positions, bytes, Mode.BATCH);
    measure(positions, bytes, Mode.SINGLE);
  }

  /// The same positions in one batch or in separate queries.
  private enum Mode {
    BATCH,
    SINGLE
  }

  /// Report the elapsed time and the sum of peak heap pool usages, an upper bound for peak heap.
  private void measure(List<Position> positions, long bytes, Mode mode) {
    var reads = new Reads(ElementWrites.Reads.of(root), new AtomicInteger());
    var heap =
        ManagementFactory.getMemoryPoolMXBeans().stream()
            .filter(pool -> pool.getType() == MemoryType.HEAP)
            .toList();
    heap.forEach(pool -> pool.resetPeakUsage());
    long began = System.nanoTime();
    var history =
        OriginalHistory.open(
            root, reads, OriginalSite.DIMENSION, RECEIPTS + 1L, _ -> Optional.of(PlanData.AIR));
    var query = new OriginalBlocks(history);
    if (mode == Mode.BATCH) {
      var states = query.observe(positions);
      assertEquals(CELLS, states.size());
      for (var at : positions) assertEquals(STONE, states.get(at));
    } else {
      for (var at : positions) assertEquals(Map.of(at, STONE), query.observe(List.of(at)));
    }
    assertEquals(RECEIPTS, history.prefix().orElseThrow().receipts());
    assertEquals(CELLS, OriginalBlocks.read(query.observation()).rows().size());
    assertEquals(1, reads.scans().get());
    long elapsed = System.nanoTime() - began;
    long peak = heap.stream().mapToLong(pool -> pool.getPeakUsage().getUsed()).sum();
    System.out.println(mode + " bytes=" + bytes + " nanos=" + elapsed + " peakHeapBytes=" + peak);
  }

  /// Count entries to the checked receipt scan throughout this capture.
  private record Reads(ElementWrites.Reads delegate, AtomicInteger scans)
      implements ElementWrites.Reads {
    @Override
    public Optional<List<StoredReceipt>> receipts() throws EngineIoException {
      scans.incrementAndGet();
      return delegate.receipts();
    }

    @Override
    public Optional<IndexView> index(List<StoredReceipt> receipts, String dimension)
        throws EngineIoException {
      return delegate.index(receipts, dimension);
    }
  }
}
