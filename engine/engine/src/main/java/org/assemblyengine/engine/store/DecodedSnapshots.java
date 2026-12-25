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

  /// The snapshot decoded earlier from the bytes with this digest, by the running operation or by
  /// this process.
  static Optional<StoredSnapshot> kept(String digest) {
    var held = KEPT.isBound() ? KEPT.get().get(digest) : null;
    if (held != null) return Optional.of(held);
    var recent = RECENT.get(digest);
    return recent == null ? Optional.empty() : Optional.ofNullable(recent.get());
  }

  /// The snapshot held for the bytes with this digest: the one kept earlier, or else this one,
  /// which is kept for the reads that come later.
  static StoredSnapshot share(String digest, StoredSnapshot decoded) {
    // The process holds one copy for every operation, and an operation keeps the one it used.
    var held =
        RECENT
            .compute(
                digest,
                (_, recent) ->
                    recent != null && recent.get() != null ? recent : new SoftReference<>(decoded))
            .get();
    var shared = held == null ? decoded : held;
    RECENT.values().removeIf(recent -> recent.get() == null);
    return KEPT.isBound() ? KEPT.get().computeIfAbsent(digest, _ -> shared) : shared;
  }
}
