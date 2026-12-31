package org.assemblyengine.engine.solve;

import java.util.function.Consumer;
import org.assemblyengine.canonical.json.JsonArray;

/// Count the questions answered from a binding during one guarded acceptance.
public final class ReplayCounts {
  private ReplayCounts() {}

  /// Report only fresh answers, excluding cache hits.
  public static <T, X extends Throwable> T observe(
      Consumer<JsonArray> questions, ScopedValue.CallableOp<T, X> operation) throws X {
    return ScopedValue.where(ValueQueries.REPLAYED, questions).call(operation);
  }
}
