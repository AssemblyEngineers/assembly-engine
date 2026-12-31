package org.assemblyengine.engine.plan.element;

import java.util.function.Consumer;
import org.assemblyengine.canonical.json.Fingerprint;

/// Count actual hashes, including repeated calls with equal bytes.
public final class HashCounts {
  private HashCounts() {}

  /// Report each hashed input only while the supplied operation runs.
  public static <T, X extends Throwable> T observe(
      Consumer<byte[]> hashes, ScopedValue.CallableOp<T, X> operation) throws X {
    return ScopedValue.where(DataFingerprints.HASHED, hashes).call(operation);
  }

  /// Include uncached streams in the count by digest, without copying their bytes.
  public static <T, X extends Throwable> T observe(
      Consumer<byte[]> hashes,
      Consumer<Fingerprint> streamed,
      ScopedValue.CallableOp<T, X> operation)
      throws X {
    return ScopedValue.where(DataFingerprints.HASHED, hashes)
        .where(DataFingerprints.STREAMED, streamed)
        .call(operation);
  }
}
