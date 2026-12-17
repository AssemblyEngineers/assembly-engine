package org.assemblyengine.engine.command;

/// Whether an apply goes through to the world or stops before it writes.
public enum ApplyMode {
  /// Every step, as far as the end of the transaction.
  APPLY,
  /// Every check before the first write, sending reads only.
  DRY_RUN
}
