package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assumptions.assumeFalse;

import org.junit.jupiter.api.condition.OS;

/// The launcher `bin/ae-java`, which runs `ae` from the jars of this checkout.
final class SourceLauncher {
  private SourceLauncher() {}

  /// Skips the running test where the launcher cannot start.
  static void assumeRunnable() {
    assumeFalse(
        OS.WINDOWS.isCurrentOs(),
        "The source launcher is a shell script, which Windows cannot start.");
  }
}
