package org.assemblyengine.engine.language;

import java.io.IOException;
import java.util.List;

/// Observe actual header and design reads, including any repeated reads within a locked plan.
public final class PhysicalReads {
  private PhysicalReads() {}

  /// Record the paths read synchronously by the operation.
  public static <T> T observe(List<String> reads, ScopedValue.CallableOp<T, IOException> operation)
      throws IOException {
    return ScopedValue.where(SiteDirectory.READ, reads::add).call(operation);
  }
}
