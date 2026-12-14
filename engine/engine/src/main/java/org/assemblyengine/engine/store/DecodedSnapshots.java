package org.assemblyengine.engine.store;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.assemblyengine.world.snapshot.StoredSnapshot;

/// The stored snapshots one operation has decoded, by the digest of their bytes, so that an
/// operation that checks the same captured snapshot several times decodes each file once and every
/// check holds the same snapshot. A digest names one byte string and a byte string decodes to one
/// snapshot, so a kept snapshot is exactly what reading the bytes again would give.
///
/// The operation's thread and any fork it makes in a structured task scope share them, so the map
/// is a concurrent one; a thread started any other way decodes for itself.
public final class DecodedSnapshots {
  private static final ScopedValue<Map<String, StoredSnapshot>> KEPT = ScopedValue.newInstance();

  private DecodedSnapshots() {}

  /// Runs an operation in which every accepted read of the same stored snapshot bytes gives the
  /// snapshot the first read decoded. The snapshots are kept until the operation returns.
  public static <T, X extends Throwable> T sharing(ScopedValue.CallableOp<T, X> operation)
      throws X {
    return ScopedValue.where(KEPT, new ConcurrentHashMap<String, StoredSnapshot>()).call(operation);
  }

  /// The snapshot the running operation decoded earlier from the bytes with this digest.
  static Optional<StoredSnapshot> kept(String digest) {
    return KEPT.isBound() ? Optional.ofNullable(KEPT.get().get(digest)) : Optional.empty();
  }

  /// The snapshot the running operation holds for the bytes with this digest: the one it kept
  /// earlier, or else this one, which it keeps for the reads that come later.
  static StoredSnapshot share(String digest, StoredSnapshot decoded) {
    return KEPT.isBound() ? KEPT.get().computeIfAbsent(digest, _ -> decoded) : decoded;
  }
}
