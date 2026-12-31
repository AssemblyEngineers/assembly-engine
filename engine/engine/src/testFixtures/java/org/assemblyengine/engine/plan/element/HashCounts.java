package org.assemblyengine.engine.plan.element;

import java.util.function.Consumer;

/// Count actual hashes, including repeated calls with equal bytes.
public final class HashCounts {
  private HashCounts() {}

  /// Report each hashed input only while the supplied operation runs.
  public static <T, X extends Throwable> T observe(
      Consumer<byte[]> hashes, ScopedValue.CallableOp<T, X> operation) throws X {
    return ScopedValue.where(DataFingerprints.HASHED, hashes).call(operation);
  }
}
