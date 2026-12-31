package org.assemblyengine.serve;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.world.WorldConversion;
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

  /// Preview and confirmation must both refuse a live owner, including one in this process.
  @Test
  void refusesLiveSessionWithoutReleasingItsLock() throws Exception {
    Files.writeString(
        site.resolve("site.ae"),
        "site hall { language = 1 dimension = \"minecraft:overworld\" bounds = { min = [0,0,0] max = [1,1,1] } }");
    Path ledger =
        Files.createFile(Files.createDirectories(site.resolve(".ae/jobs")).resolve("serve-1"));
    var preview = WorldConversion.preview(site, "bay");
    String confirmation = ((JsonString) preview.members().get("fingerprint")).value();
    Files.delete(ledger);
    try (var owner = JobLedger.open(site)) {
      assertEquals(1, owner.number());
      assertTrue(WorldConversion.preview(site, "bay").toString().contains("Close ae serve"));
      assertTrue(
          WorldConversion.convert(site, "bay", confirmation).toString().contains("Close ae serve"));
      assertEquals(LOCK_HELD_EXIT_STATUS, probe(ledger));
      assertFalse(Files.exists(site.resolve(".ae/index/lock")));
    }
    assertFalse(Files.exists(ledger));
  }

  /// A new session must not create a job directory while a conversion is in progress.
  @Test
  void refusesStartAtTheConversionFence() throws Exception {
    Path root = Files.createDirectory(site.resolve("hall"));
    Files.createDirectory(site.resolve(".hall.ae-conversion"));
    assertThrows(java.io.IOException.class, () -> JobLedger.open(root));
    assertFalse(Files.exists(root.resolve(".ae")));
  }

  /// A separate owner exercises the kernel lock rather than JVM descriptor coordination.
  @Test
  void refusesAnExternalOwnerAndAllowsRetryAfterExit() throws Exception {
    Files.writeString(
        site.resolve("site.ae"),
        "site hall { language = 1 dimension = \"minecraft:overworld\" bounds = { min = [0,0,0] max = [1,1,1] } }");
    Path ledger =
        Files.createFile(Files.createDirectories(site.resolve(".ae/jobs")).resolve("serve-1"));
    var owner = process(ledger, "hold");
    try {
      assertEquals(1, owner.getInputStream().read());
      assertTrue(WorldConversion.preview(site, "bay").toString().contains("Close ae serve"));
    } finally {
      owner.getOutputStream().close();
      assertEquals(0, owner.waitFor());
    }
    var preview = WorldConversion.preview(site, "bay");
    String confirmation = ((JsonString) preview.members().get("fingerprint")).value();
    assertEquals(
        new JsonString("converted"),
        WorldConversion.convert(site, "bay", confirmation).members().get("status"));
  }

  @Test
  void ownsDistinctNumbersAndPreservesAbandonedLedgers() throws Exception {
    Path jobs = Files.createDirectories(site.resolve(".ae/jobs"));
    Files.writeString(jobs.resolve("serve-1"), "abandoned\n");
    try (var first = JobLedger.open(site);
        var second = JobLedger.open(site)) {
      assertEquals(FIRST_AVAILABLE_SESSION_NUMBER, first.number());
      assertEquals(SECOND_AVAILABLE_SESSION_NUMBER, second.number());
      assertEquals(LOCK_HELD_EXIT_STATUS, probe(jobs.resolve("serve-2")));
    }
    assertEquals("abandoned\n", Files.readString(jobs.resolve("serve-1")));
    assertFalse(Files.exists(jobs.resolve("serve-2")));
    try (var next = JobLedger.open(site)) {
      assertEquals(FIRST_AVAILABLE_SESSION_NUMBER, next.number());
    }
  }

  private static int probe(Path ledger) throws Exception {
    return process(ledger, "probe").waitFor();
  }

  private static Process process(Path ledger, String mode) throws Exception {
    String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
    String classes =
        Path.of(LockProbe.class.getProtectionDomain().getCodeSource().getLocation().toURI())
            .toString();
    return new ProcessBuilder(
            java, "-cp", classes, LockProbe.class.getName(), ledger.toString(), mode)
        .start();
  }

  /// Checks the lock from a separate process without opening a second channel in the owner.
  public static class LockProbe {
    /// Exits successfully only when the session's lock is held.
    public static void main(String[] arguments) throws Exception {
      try (var channel = FileChannel.open(Path.of(arguments[0]), StandardOpenOption.WRITE)) {
        if (arguments[1].equals("hold")) {
          try (var lock = channel.lock()) {
            if (!lock.isValid()) throw new IllegalStateException("Missing session lock.");
            System.out.write(1);
            System.out.flush();
            System.in.read();
          }
          return;
        }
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
