package org.assemblyengine.serve;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Session ownership and recovery ledger behavior.
class JobLedgerTest {
  private static final int FIRST_AVAILABLE_SESSION_NUMBER = 2;
  private static final int SECOND_AVAILABLE_SESSION_NUMBER = 3;
  private static final int LOCK_HELD_EXIT_STATUS = 0;
  private static final int UNEXPECTED_LOCK_SUCCESS_STATUS = 1;
  private static final int JOB_ID_LENGTH = 64;
  @TempDir Path site;

  @Test
  void ownsDistinctNumbersAndPreservesAbandonedLedgers() throws Exception {
    Path jobs = Files.createDirectories(site.resolve(".ae/jobs"));
    Files.writeString(jobs.resolve("serve-1"), "abandoned\n");
    try (var first = JobLedger.open(site);
        var second = JobLedger.open(site)) {
      assertEquals(FIRST_AVAILABLE_SESSION_NUMBER, first.number());
      assertEquals(SECOND_AVAILABLE_SESSION_NUMBER, second.number());
      String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
      String classes =
          Path.of(LockProbe.class.getProtectionDomain().getCodeSource().getLocation().toURI())
              .toString();
      var probe =
          new ProcessBuilder(
                  java,
                  "-cp",
                  classes,
                  LockProbe.class.getName(),
                  jobs.resolve("serve-2").toString())
              .start();
      assertEquals(LOCK_HELD_EXIT_STATUS, probe.waitFor());
    }
    assertEquals("abandoned\n", Files.readString(jobs.resolve("serve-1")));
    assertFalse(Files.exists(jobs.resolve("serve-2")));
    try (var next = JobLedger.open(site)) {
      assertEquals(FIRST_AVAILABLE_SESSION_NUMBER, next.number());
    }
  }

  /// Checks the lock from a separate process without opening a second channel in the owner.
  public static class LockProbe {
    /// Exits successfully only when the session's lock is held.
    public static void main(String[] arguments) throws Exception {
      try (var channel = FileChannel.open(Path.of(arguments[0]), StandardOpenOption.WRITE)) {
        if (channel.tryLock() != null) System.exit(UNEXPECTED_LOCK_SUCCESS_STATUS);
      }
    }
  }

  @Test
  void recordsBeforeDirectoryAndRemovesEveryRegisteredDirectory() throws Exception {
    String first = "a".repeat(JOB_ID_LENGTH);
    String second = "b".repeat(JOB_ID_LENGTH);
    Path jobs = site.resolve(".ae/jobs");
    try (var ledger = JobLedger.open(site)) {
      ledger.register(first);
      ledger.register(first);
      assertEquals(first + "\n", Files.readString(jobs.resolve("serve-1")));
      assertFalse(Files.exists(jobs.resolve(first)));
      Files.createDirectories(jobs.resolve(first).resolve("nested"));
      Files.writeString(jobs.resolve(first).resolve("nested/data"), "result");
      ledger.register(second);
      Files.createDirectory(jobs.resolve(second));
      ledger.remove(first);
      assertFalse(Files.exists(jobs.resolve(first)));
      assertTrue(Files.exists(jobs.resolve(second)));
      assertThrows(IllegalArgumentException.class, () -> ledger.register("../outside"));
    }
    assertFalse(Files.exists(jobs.resolve(second)));
    assertFalse(Files.exists(jobs.resolve("serve-1")));
  }

  @Test
  void retainsCompletedJobsAndReleasesOwnershipLock() throws Exception {
    String job = "a".repeat(JOB_ID_LENGTH);
    Path jobs = site.resolve(".ae/jobs");
    try (var ledger = JobLedger.open(site)) {
      ledger.register(job);
      Files.createDirectory(jobs.resolve(job));
      Files.writeString(jobs.resolve(job).resolve("result.json"), "result\n");
      ledger.retain();
    }
    assertEquals(job + "\n", Files.readString(jobs.resolve("serve-1")));
    assertEquals("result\n", Files.readString(jobs.resolve(job).resolve("result.json")));
    try (var channel = FileChannel.open(jobs.resolve("serve-1"), StandardOpenOption.WRITE);
        var lock = channel.tryLock()) {
      assertTrue(lock != null && lock.isValid());
    }
    try (var next = JobLedger.open(site)) {
      assertEquals(FIRST_AVAILABLE_SESSION_NUMBER, next.number());
    }
  }
}
