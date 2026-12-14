package org.assemblyengine.engine.index;

import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/// The bytes of a chunk file: the magic `AEO1`, the count of records, and the records, every
/// integer big-endian.
public final class ChunkFile {
  private static final int MAGIC = 0x41454f31;
  private static final int HEADER = 8;
  // x, y, z, role, element, since, until and the count of co-owners.
  private static final int RECORD = 8 + 8 + 8 + 4 + 4 + 8 + 8 + 4;

  private ChunkFile() {}

  /// The bytes of the records, in the order given.
  public static byte[] write(List<IndexRecord> records) {
    long size = HEADER;
    for (IndexRecord record : records) {
      size += RECORD + 4L * record.coOwners().size();
    }

    ByteBuffer out = ByteBuffer.allocate(Math.toIntExact(size)).order(ByteOrder.BIG_ENDIAN);
    out.putInt(MAGIC).putInt(records.size());

    for (IndexRecord record : records) {
      out.putLong(record.x()).putLong(record.y()).putLong(record.z());
      out.putInt(record.role()).putInt(record.element());
      out.putLong(record.since()).putLong(record.until());
      out.putInt(record.coOwners().size());
      record.coOwners().forEach(out::putInt);
    }
    return out.array();
  }

  /// The records the bytes hold, or empty when they are not the header and exactly `count` records
  /// with nothing after the last.
  public static Optional<List<IndexRecord>> read(byte[] bytes) {
    ByteBuffer in = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN);
    try {
      if (in.getInt() != MAGIC) {
        return Optional.empty();
      }
      int count = in.getInt();
      // A count the bytes cannot hold is refused before anything is allocated for it.
      if (count < 0 || (long) count * RECORD > in.remaining()) {
        return Optional.empty();
      }

      var records = new ArrayList<IndexRecord>(count);
      for (int i = 0; i < count; i++) {
        long x = in.getLong();
        long y = in.getLong();
        long z = in.getLong();
        int role = in.getInt();
        int element = in.getInt();
        long since = in.getLong();
        long until = in.getLong();
        int coOwnerCount = in.getInt();

        if (coOwnerCount < 0 || 4L * coOwnerCount > in.remaining()) {
          return Optional.empty();
        }

        var coOwners = new ArrayList<Integer>(coOwnerCount);
        for (int j = 0; j < coOwnerCount; j++) {
          coOwners.add(in.getInt());
        }

        records.add(new IndexRecord(x, y, z, role, element, since, until, coOwners));
      }

      return in.hasRemaining() ? Optional.empty() : Optional.of(List.copyOf(records));
    } catch (BufferUnderflowException _) {
      return Optional.empty();
    }
  }
}
