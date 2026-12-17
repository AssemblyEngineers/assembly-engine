package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.plan.element.SolvedData;
import org.assemblyengine.engine.solve.CapturedWorld;
import org.junit.jupiter.api.Test;

/// Pins single-pass replay, the allocation budget per observation and invalid-before-stale refusal.
class WorldObservationReadTest {
  private static final String HEADER =
      "{\"areas\":null,\"bounds\":[[0,0,0],[1,1,1]],\"groups\":[],\"member\":\"solved\",\"protections\":[],\"world\":[";
  private static final int POSITIONS = 16_384;
  private static final int ROWS_PER_POSITION = 2;
  private static final int MAX_BYTES_PER_ROW = 320;
  private static final int BIOME_ROWS = 32_768;

  /// A uniform, known snapshot that counts each projection independently.
  private static class Stone implements CapturedWorld {
    private static final State STONE = new State("minecraft:stone", Map.of());
    private int stateReads;
    private int entityReads;

    @Override
    public String block(int x, int y, int z) {
      throw new AssertionError("block identity is not a separate observed projection");
    }

    @Override
    public Optional<State> state(int x, int y, int z) {
      stateReads++;
      return Optional.of(STONE);
    }

    @Override
    public Optional<Boolean> entity(int x, int y, int z) {
      entityReads++;
      return Optional.of(false);
    }

    @Override
    public Optional<String> biome(int x, int y, int z) {
      throw new AssertionError("a block-only observation must not look up biomes");
    }
  }

  @Test
  void doesNotClassifyASnapshotLookupFailureAsAnInvalidEnvelope() {
    var faulty =
        new Stone() {
          @Override
          public Optional<Boolean> entity(int x, int y, int z) {
            throw new IndexOutOfBoundsException("snapshot lookup failed");
          }
        };

    byte[] frame = repeatedStone(1);
    assertThrows(IndexOutOfBoundsException.class, () -> SolvedData.read(frame, faulty));
  }

  @Test
  void readsEachProjectionOnceWithoutAllocatingATreePerRow() {
    byte[] frame = repeatedStone(POSITIONS);
    var world = new Stone();
    int rows = ROWS_PER_POSITION * POSITIONS;
    assertTrue(SolvedData.read(repeatedStone(256), new Stone()).orElseThrow().worldMatches());
    assertReplayAllocation(frame, world, rows);
    assertEquals(POSITIONS, world.stateReads);
    assertEquals(POSITIONS, world.entityReads);
  }

  /// Makes duplicate, skipped or reordered snapshot lookups visible.
  private static final class Plains extends Stone {
    private int reads;

    @Override
    public Optional<String> biome(int x, int y, int z) {
      assertEquals(reads++, x);
      return Optional.of("minecraft:plains");
    }
  }

  @Test
  void readsEachBiomeOnceWithoutAllocatingATreePerRow() {
    assertTrue(SolvedData.read(repeatedBiome(256), new Plains()).orElseThrow().worldMatches());
    var world = new Plains();
    assertReplayAllocation(repeatedBiome(BIOME_ROWS), world, BIOME_ROWS);
    assertEquals(BIOME_ROWS, world.reads);
  }

  private static void assertReplayAllocation(byte[] frame, CapturedWorld world, int rows) {
    var memory = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
    assertTrue(memory.isThreadAllocatedMemoryEnabled());

    // Counts bytes allocated by this thread, not elapsed time, heap occupancy or GC behavior.
    long before = memory.getCurrentThreadAllocatedBytes();
    var result = SolvedData.read(frame, world).orElseThrow();
    long allocated = memory.getCurrentThreadAllocatedBytes() - before;

    assertTrue(result.worldMatches());
    assertTrue(
        allocated < (long) rows * MAX_BYTES_PER_ROW,
        () -> allocated + " allocated bytes for " + rows + " observations");
  }

  @Test
  void refusesMalformedRowsEvenAfterAStaleWorldRead() {
    String stale = "[\"entity\",[0,0,0],true]";
    assertFalse(SolvedData.read(frame(stale), new Stone()).orElseThrow().worldMatches());
    for (String tail :
        new String[] {
          "[\"state\",[0,0,0],null]",
          "[\"state\",[1,0,0],[\"bad block\",{}]]",
          "[\"entity\",[1,0,0], false]",
          stale
        }) {
      assertTrue(SolvedData.read(frame(stale + "," + tail), new Stone()).isEmpty(), tail);
    }
  }

  private static byte[] repeatedStone(int count) {
    var rows = new StringBuilder();
    for (int x = 0; x < count; x++) {
      if (x > 0) rows.append(',');
      rows.append("[\"entity\",[").append(x).append(",0,0],false],");
      rows.append("[\"state\",[").append(x).append(",0,0],[\"minecraft:stone\",{}]]");
    }
    return frame(rows.toString());
  }

  private static byte[] repeatedBiome(int count) {
    var rows = new StringBuilder();
    for (int x = 0; x < count; x++) {
      if (x > 0) rows.append(',');
      rows.append("[\"biome\",[").append(x).append(",0,0],\"minecraft:plains\"]");
    }
    return frame(rows.toString());
  }

  private static byte[] frame(String rows) {
    return SolvedData.write(
        (HEADER + rows + "]}").getBytes(StandardCharsets.UTF_8), new byte[] {(byte) 0xff});
  }
}
