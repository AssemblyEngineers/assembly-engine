package org.assemblyengine.engine.store;

import java.lang.ref.SoftReference;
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
/// is a concurrent one. Reads outside such an operation share the snapshots this process still has
/// memory for: an editor session checks the same captured terrain on every compile and answers
/// every request for scene tiles from it.
public final class DecodedSnapshots {
  private static final ScopedValue<Map<String, StoredSnapshot>> KEPT = ScopedValue.newInstance();

  // Held softly, so that decoded terrain is the first thing given up when memory runs short.
  private static final Map<String, SoftReference<StoredSnapshot>> RECENT =
      new ConcurrentHashMap<>();

  private DecodedSnapshots() {}

  /// Runs an operation in which every accepted read of the same stored snapshot bytes gives the
  /// snapshot the first read decoded. The snapshots are kept until the operation returns.
  public static <T, X extends Throwable> T sharing(ScopedValue.CallableOp<T, X> operation)
      throws X {
    return ScopedValue.where(KEPT, new ConcurrentHashMap<String, StoredSnapshot>()).call(operation);
  }

  /// The snapshot decoded earlier from the bytes with this digest, by the running operation or,
  /// outside one, by this process.
  static Optional<StoredSnapshot> kept(String digest) {
    if (KEPT.isBound()) return Optional.ofNullable(KEPT.get().get(digest));
    var recent = RECENT.get(digest);
    return recent == null ? Optional.empty() : Optional.ofNullable(recent.get());
  }

  /// The snapshot held for the bytes with this digest: the one kept earlier, or else this one,
  /// which is kept for the reads that come later.
  static StoredSnapshot share(String digest, StoredSnapshot decoded) {
    if (KEPT.isBound()) return KEPT.get().computeIfAbsent(digest, _ -> decoded);
    var recent = kept(digest);
    if (recent.isPresent()) return recent.orElseThrow();
    RECENT.values().removeIf(held -> held.get() == null);
    RECENT.put(digest, new SoftReference<>(decoded));
    return decoded;
  }
}
