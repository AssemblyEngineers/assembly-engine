package org.assemblyengine.engine.conversion.evidence;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/// Count physical history reads across all the readers used by a single plan.
public final class PhysicalHistoryReads {
  private PhysicalHistoryReads() {}

  /// Count every physical read, including any duplicate from a second reader.
  public static <T> T observe(List<Path> reads, ScopedValue.CallableOp<T, IOException> operation)
      throws IOException {
    return ScopedValue.where(HistoryReads.READ, reads::add).call(operation);
  }
}
