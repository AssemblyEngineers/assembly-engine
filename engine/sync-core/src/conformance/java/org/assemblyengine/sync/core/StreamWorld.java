package org.assemblyengine.sync.core;

import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import org.assemblyengine.sync.core.game.ChunkRecord;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Info;
import org.assemblyengine.sync.protocol.SnapshotChunk;

/// The server the cases of `engine/conformance/fixtures/streamed-fetch` are answered by, with the
/// chunks a case gives it: what each holds, what its record is, which read breaks, and the game
/// time of each frame. A chunk the case does not mention is full and holds stone and plains.
final class StreamWorld extends FixtureWorld {
  private static final int OVERWORLD_COLUMNS = 16 * 16;
  private static final Content STONE = new Content.Plain("minecraft:stone", Map.of());

  /// What a chunk holds: the runs of its cells and the runs of its biome cells.
  ///
  /// @param palette the contents of the cells
  /// @param runs the runs of the cells
  /// @param biomePalette the biome ids of the biome cells
  /// @param biomeRuns the runs of the biome cells
  record Held(
      List<Content> palette,
      List<SnapshotChunk.Run> runs,
      List<String> biomePalette,
      List<SnapshotChunk.Run> biomeRuns) {}

  private final Map<ChunkPos, ChunkRecord> records;
  private final Map<ChunkPos, Held> held;
  private final Set<ChunkPos> failing;
  private final List<Integer> frameSizes;
  private final List<Long> ticks;
  private int tickCalls;

  /// A world with the records and chunks given, in which reading a chunk of `failing` breaks an
  /// invariant, and in which the game time of the first read of the frame `i`, among frames of the
  /// sizes given in chunks, is `ticks.get(i)`.
  StreamWorld(
      Map<ChunkPos, ChunkRecord> records,
      Map<ChunkPos, Held> held,
      Set<ChunkPos> failing,
      List<Integer> frameSizes,
      List<Long> ticks)
      throws IOException {
    super(
        ConformanceFixtures.registry(),
        Fault.NONE,
        Terrain.READY,
        Files.createTempDirectory("stream-journal"));
    this.records = records;
    this.held = held;
    this.failing = failing;
    this.frameSizes = frameSizes;
    this.ticks = ticks;
  }

  /// Stone and plains throughout a chunk of a dimension of this height.
  static Held plain(int height) {
    return new Held(
        List.of(STONE),
        List.of(new SnapshotChunk.Run(0, (long) OVERWORLD_COLUMNS * height)),
        List.of("minecraft:plains"),
        List.of(new SnapshotChunk.Run(0, 4L * height)));
  }

  @Override
  public long gameTime() {
    // Each chunk is read in a task of its own that asks for the time once, so the call that reads
    // the first chunk of a frame is the one after all the chunks of the frames before it.
    int call = tickCalls++;
    int frame = 0;
    int before = 0;
    while (frame < frameSizes.size() - 1 && call >= before + frameSizes.get(frame)) {
      before += frameSizes.get(frame);
      frame++;
    }
    return frame < ticks.size() ? ticks.get(frame) : ticks.get(ticks.size() - 1) + 1;
  }

  @Override
  public ChunkRecord recordOf(String dimension, ChunkPos chunk) {
    return records.getOrDefault(chunk, ChunkRecord.FULL);
  }

  @Override
  public boolean readChunk(
      String dimension, ChunkPos chunk, Consumer<Content> cells, Consumer<String> biomes) {
    if (failing.contains(chunk)) {
      throw new IllegalStateException("A chunk section holds a state the registry does not list.");
    }

    Held content = held.getOrDefault(chunk, plain(heightOf(dimension)));
    give(content.palette(), content.runs(), cells);
    give(content.biomePalette(), content.biomeRuns(), biomes);
    return true;
  }

  private int heightOf(String dimension) {
    for (Info.Dimension candidate : dimensions()) {
      if (candidate.id().equals(dimension)) {
        return (int) candidate.height();
      }
    }
    throw new IllegalStateException("the server has no dimension " + dimension);
  }

  private static <T> void give(
      List<T> palette, List<SnapshotChunk.Run> runs, Consumer<T> consumer) {
    for (SnapshotChunk.Run run : runs) {
      for (long i = 0; i < run.count(); i++) {
        consumer.accept(palette.get(run.paletteIndex()));
      }
    }
  }
}
