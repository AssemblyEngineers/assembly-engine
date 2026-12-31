package org.assemblyengine.engine.world;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.assemblyengine.engine.conversion.evidence.LockedInput;
import org.assemblyengine.engine.layout.WorldView;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Simulate a conversion starting after the first check and before directory creation.
class JobOwnershipTest {
  /// The original pathname is vacant after quarantine, but still belongs to the operation.
  @Test
  void refusesReservationAfterQuarantineWithoutLeavingAFile(@TempDir Path root) throws IOException {
    Path jobs = Files.createDirectories(root.resolve(".ae/jobs"));
    Path ledger = Files.createFile(jobs.resolve("serve-1"));
    Path slot = root.resolve("old-1");
    try (var held = LockedInput.lockLedger(ledger)) {
      Files.move(ledger, slot);
      assertThrows(WorldView.Invalid.class, () -> JobOwnership.reserveAfterCheck(root, null));
      assertFalse(Files.exists(ledger));
      assertTrue(Files.exists(slot));
      assertTrue(held.lock.isValid());
    }
  }

  @Test
  void cleansOnlyNewDirectoriesWhenTheFenceAppears(@TempDir Path root) throws IOException {
    Path store = root.resolve(".ae");
    Files.createFile(root.resolve(".ae-conversion"));
    assertThrows(WorldView.Invalid.class, () -> JobOwnership.reserveAfterCheck(root, null));
    assertFalse(Files.exists(store));
    Files.createDirectory(store);
    assertThrows(WorldView.Invalid.class, () -> JobOwnership.reserveAfterCheck(root, null));
    assertTrue(Files.isDirectory(store));
    assertFalse(Files.exists(store.resolve("jobs")));
    Path jobs = Files.createDirectory(store.resolve("jobs"));
    Files.createFile(jobs.resolve("serve-1"));
    assertThrows(WorldView.Invalid.class, () -> JobOwnership.reserveAfterCheck(root, null));
    assertTrue(Files.exists(jobs.resolve("serve-1")));
    assertFalse(Files.exists(jobs.resolve("serve-2")));
  }
}
