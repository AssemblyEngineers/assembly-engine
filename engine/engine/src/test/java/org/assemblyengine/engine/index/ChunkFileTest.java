package org.assemblyengine.engine.index;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/// Pins the bytes of a chunk file: the header, each record as the layout of a record lays it out,
/// and nothing after the last record.
class ChunkFileTest {
  private static final IndexRecord TOMBSTONE =
      new IndexRecord(-1, 64, 2, 1, 3, 4, 7, List.of(1, 2));
  private static final IndexRecord LIVE = new IndexRecord(0, 64, 2, 1, 2, 7, 0, List.of());

  @Test
  void writesTheMagicTheCountAndEachRecordBigEndian() {
    byte[] bytes = ChunkFile.write(List.of(TOMBSTONE));

    var expected =
        ByteBuffer.allocate(8 + 52 + 8)
            .putInt(0x41454f31)
            .putInt(1)
            .putLong(-1)
            .putLong(64)
            .putLong(2)
            .putInt(1)
            .putInt(3)
            .putLong(4)
            .putLong(7)
            .putInt(2)
            .putInt(1)
            .putInt(2);

    assertArrayEquals(expected.array(), bytes);
  }

  @Test
  void readsTheRecordsItWrote() {
    List<IndexRecord> records = List.of(TOMBSTONE, LIVE);

    assertEquals(Optional.of(records), ChunkFile.read(ChunkFile.write(records)));
  }

  @Test
  void refusesBytesThatAreNotTheHeaderAndExactlyCountRecords() {
    byte[] bytes = ChunkFile.write(List.of(TOMBSTONE, LIVE));
    byte[] trailing = Arrays.copyOf(bytes, bytes.length + 1);
    byte[] cut = Arrays.copyOf(bytes, bytes.length - 1);
    byte[] magic = bytes.clone();
    magic[3] = 0x32;
    byte[] moreThanHeld = bytes.clone();
    moreThanHeld[7] = 3;
    byte[] negative = bytes.clone();
    negative[4] = (byte) 0x80;

    for (byte[] broken : List.of(trailing, cut, magic, moreThanHeld, negative, new byte[3])) {
      assertEquals(Optional.empty(), ChunkFile.read(broken));
    }
  }
}
