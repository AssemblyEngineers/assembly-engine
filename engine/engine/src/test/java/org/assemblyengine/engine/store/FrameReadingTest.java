package org.assemblyengine.engine.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.nio.charset.StandardCharsets;
import java.util.StringJoiner;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.reader.Reading;
import org.junit.jupiter.api.Test;

/// Pins what a frame of a stream must hold beyond a stored snapshot: biomes on each `ok` chunk,
/// which a file stored before biomes need not, and no more chunks than the mod answers with, which
/// a stored snapshot is not held to.
class FrameReadingTest {
  private static final String AIR = "{\"block\":\"minecraft:air\",\"properties\":{}}";
  private static final String BIOMES =
      "\"biomes\":{\"palette\":[\"minecraft:plains\"],\"runs\":[0,64]},";

  @Test
  void anOkChunkWithoutBiomesIsAStoredSnapshotButNotAFrame() {
    byte[] file = okChunk(false);

    assertInstanceOf(Reading.Accepted.class, StoreReader.readFrame(okChunk(true)));
    assertCause(Cause.INVALID_MEMBERS, StoreReader.readFrame(file));
    assertInstanceOf(
        Reading.Accepted.class, StoreReader.readTile(StoreReader.digest(file) + ".json", file));
  }

  @Test
  void aFrameHoldsAtMost2112ChunksAndAStoredSnapshotAnyNumber() {
    byte[] limit = unsafeChunks(48, 44);
    byte[] over = unsafeChunks(48, 45);

    assertInstanceOf(Reading.Accepted.class, StoreReader.readFrame(limit));
    assertCause(Cause.INVALID_MEMBERS, StoreReader.readFrame(over));
    assertInstanceOf(
        Reading.Accepted.class, StoreReader.readTile(StoreReader.digest(over) + ".json", over));
  }

  @Test
  void aFrameWithNoNameIsJudgedByItsBytesAlone() {
    byte[] frame = okChunk(true);
    frame[0] = ' ';

    assertCause(Cause.NOT_CANONICAL, StoreReader.readFrame(frame));
  }

  private static byte[] okChunk(boolean biomes) {
    String text =
        "{\"box\":{\"count_x\":1,\"count_z\":1,\"cx\":0,\"cz\":0},\"chunks\":[{"
            + (biomes ? BIOMES : "")
            + "\"chunk\":[0,0],\"palette\":["
            + AIR
            + "],\"runs\":[0,4096],\"status\":\"ok\"}],\"dimension\":\"minecraft:overworld\","
            + "\"height\":16,\"min_y\":0,\"tick\":1}";
    return text.getBytes(StandardCharsets.UTF_8);
  }

  /// A frame of a box of unsafe chunks, which hold no cells and so no biomes.
  private static byte[] unsafeChunks(int countX, int countZ) {
    var chunks = new StringJoiner(",", "[", "]");
    for (int z = 0; z < countZ; z++) {
      for (int x = 0; x < countX; x++) {
        chunks.add("{\"chunk\":[" + x + "," + z + "],\"status\":\"unsafe\"}");
      }
    }
    String text =
        "{\"box\":{\"count_x\":"
            + countX
            + ",\"count_z\":"
            + countZ
            + ",\"cx\":0,\"cz\":0},\"chunks\":"
            + chunks
            + ",\"dimension\":\"minecraft:overworld\",\"height\":16,\"min_y\":0,\"tick\":1}";
    return text.getBytes(StandardCharsets.UTF_8);
  }

  private static void assertCause(Cause cause, Reading<?> reading) {
    Reading.Refused<?> refused = assertInstanceOf(Reading.Refused.class, reading);
    assertEquals(cause, refused.refusal().cause());
  }
}
