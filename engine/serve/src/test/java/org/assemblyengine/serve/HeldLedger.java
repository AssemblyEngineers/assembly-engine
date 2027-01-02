package org.assemblyengine.serve;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.condition.OS;

/// Looks at the ledger of a session that still holds its lock.
final class HeldLedger {
  private HeldLedger() {}

  /// Windows lets nobody read a file that is locked through another handle. Its length still shows
  /// there, and every job id has the same length, so it tells how many jobs are recorded.
  static void assertRecords(String expected, Path ledger) throws IOException {
    if (OS.WINDOWS.isCurrentOs()) {
      assertEquals(expected.length(), Files.size(ledger));
    } else {
      assertEquals(expected, Files.readString(ledger));
    }
  }
}
