package org.assemblyengine.engine.store;

import java.lang.ref.WeakReference;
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
/// is a concurrent one. Any other read gives the snapshot that something in this process still
/// holds, such as the load an editor session keeps. This class holds none itself outside an
/// operation, so a session that moves on to other terrain does not pay for what it left.
public final class DecodedSnapshots {
  private static final ScopedValue<Map<String, StoredSnapshot>> KEPT = ScopedValue.newInstance();

  // The decoded snapshots in use anywhere in this process.
  private static final Map<String, WeakReference<StoredSnapshot>> IN_USE =
      new ConcurrentHashMap<>();

  private DecodedSnapshots() {}

  /// Runs an operation in which every accepted read of the same stored snapshot bytes gives the
  /// snapshot the first read decoded. The snapshots are kept until the operation returns.
  public static <T, X extends Throwable> T sharing(ScopedValue.CallableOp<T, X> operation)
      throws X {
    return ScopedValue.where(KEPT, new ConcurrentHashMap<String, StoredSnapshot>()).call(operation);
  }

  /// The snapshot decoded earlier from the bytes with this digest, when the running operation or
  /// anything else in this process still holds it.
  static Optional<StoredSnapshot> kept(String digest) {
    var held = KEPT.isBound() ? KEPT.get().get(digest) : null;
    if (held != null) return Optional.of(held);
    var used = IN_USE.get(digest);
    return used == null ? Optional.empty() : Optional.ofNullable(used.get());
  }

  /// The snapshot in use for the bytes with this digest: the one decoded earlier, or else this one,
  /// which the reads that come later share. The running operation keeps it to its end.
  static StoredSnapshot share(String digest, StoredSnapshot decoded) {
    var used =
        IN_USE
            .compute(
                digest,
                (_, earlier) ->
                    earlier == null || earlier.refersTo(null)
                        ? new WeakReference<>(decoded)
                        : earlier)
            .get();
    var shared = used == null ? decoded : used;
    IN_USE.values().removeIf(earlier -> earlier.refersTo(null));
    return KEPT.isBound() ? KEPT.get().computeIfAbsent(digest, _ -> shared) : shared;
  }
}
