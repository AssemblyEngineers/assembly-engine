package org.assemblyengine.engine.plan.element;

import java.util.Arrays;
import java.util.Comparator;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.function.Function;
import org.assemblyengine.canonical.json.Fingerprint;

/// One review repeatedly captures the same data for the editor inputs, the model and the named
/// element digests. Each capture still supplies its own bytes. Only a complete byte match can reuse
/// a fingerprint, even when a proposal replaces a file at the same path.
public final class DataFingerprints {
  private static final ScopedValue<DataFingerprints> REVIEW = ScopedValue.newInstance();
  static final ScopedValue<Consumer<byte[]>> HASHED = ScopedValue.newInstance();
  private static final int BYTE_LIMIT = 64 * 1024 * 1024;
  private static final int FILE_LIMIT = 4096;
  private final Map<byte[], Fingerprint> captured =
      new TreeMap<>(
          Comparator.<byte[]>comparingInt(bytes -> bytes.length)
              .thenComparing(Arrays::compareUnsigned));
  private final Function<byte[], Fingerprint> hash;
  private int remaining = BYTE_LIMIT;

  DataFingerprints(Function<byte[], Fingerprint> hash) {
    this.hash = hash;
  }

  /// Give the staged compiles one bounded set of retained captures.
  public static <T, X extends Throwable> T sharing(ScopedValue.CallableOp<T, X> operation)
      throws X {
    return new DataFingerprints(
            bytes -> {
              if (HASHED.isBound()) HASHED.get().accept(bytes.clone());
              return Fingerprint.of(bytes);
            })
        .during(operation);
  }

  <T, X extends Throwable> T during(ScopedValue.CallableOp<T, X> operation) throws X {
    return ScopedValue.where(REVIEW, this).call(operation);
  }

  /// Outside a review the caller needs no retained copy.
  public static Fingerprint of(byte[] bytes) {
    return REVIEW.isBound() ? REVIEW.get().fingerprint(bytes) : Fingerprint.of(bytes);
  }

  /// The retained key is private and the fingerprint is computed from that very copy. A caller may
  /// replace or reuse its array without changing the meaning of the key.
  private synchronized Fingerprint fingerprint(byte[] bytes) {
    var saved = captured.get(bytes);
    if (saved != null) return saved;
    if (bytes.length > remaining || captured.size() == FILE_LIMIT) return hash.apply(bytes);
    var copy = bytes.clone();
    var fingerprint = hash.apply(copy);
    captured.put(copy, fingerprint);
    remaining -= copy.length;
    return fingerprint;
  }
}
