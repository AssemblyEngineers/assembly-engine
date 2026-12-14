package org.assemblyengine.engine.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;
import org.assemblyengine.engine.core.EngineIoException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/// Pins the lock files of the snapshot store: which a plan and a fetch create, when, that they are
/// created in place and kept, that a lock file the process may only read still takes a shared lock,
/// that the holds of one process share one lock and a later hold takes it again, and that a plan
/// waits for an exclusive holder in another process but not for a shared one. Whether a lock is
/// held is asked of another process, which sees the operating system's locks as a prune would.
class StoreLocksTest {
  private static final String STORE = ".ae/snapshots";
  private static final List<String> LOCKS = List.of(".fetch.lock", ".plan.lock", ".prune.lock");

  @TempDir Path site;

  @Test
  void aPlanInASiteWithNoStoreTakesNoLockAndCreatesNothing() throws Exception {
    try (StoreLocks.Hold _ = StoreLocks.plan(site)) {
      assertFalse(Files.exists(site.resolve(".ae")));
    }

    assertEquals(List.of(), entries(site));
  }

  @Test
  void aPlanCreatesItsOwnLockFileAloneInAStoreThatLacksIt() throws Exception {
    Files.createDirectories(site.resolve(STORE));
    Files.writeString(site.resolve(STORE).resolve("a.json"), "{}");

    try (StoreLocks.Hold _ = StoreLocks.plan(site)) {
      assertEquals(List.of(".plan.lock", "a.json"), entries(site.resolve(STORE)));
    }

    assertEquals(List.of(".plan.lock", "a.json"), entries(site.resolve(STORE)));
  }

  @Test
  void aPlanOpensTheLockFileTheStoreHoldsInPlaceAndLeavesItAsItWas() throws Exception {
    Path plan = makeLocks().resolve(".plan.lock");
    Files.writeString(plan, "held before");
    Object before = Files.readAttributes(plan, BasicFileAttributes.class).fileKey();

    try (StoreLocks.Hold _ = StoreLocks.plan(site)) {
      assertEquals(LOCKS, entries(site.resolve(STORE)));
    }

    assertEquals("held before", Files.readString(plan));
    assertEquals(before, Files.readAttributes(plan, BasicFileAttributes.class).fileKey());
  }

  @Test
  void aFetchIntoAStoreTakesItsLockAtOnceAndCreatesTheLockFilesTheStoreLacks() throws Exception {
    Files.createDirectories(site.resolve(STORE));
    Path fetch = site.resolve(STORE).resolve(".fetch.lock");
    Files.writeString(fetch, "kept");

    try (StoreLocks.Fetch _ = StoreLocks.fetch(site)) {
      assertEquals(LOCKS, entries(site.resolve(STORE)));
      assertTrue(LockHolder.held(fetch), "the fetch holds its lock");
    }

    assertEquals("kept", Files.readString(fetch));
    assertFalse(LockHolder.held(fetch), "the fetch released its lock");
  }

  @Test
  void aFetchIntoASiteWithNoStoreMakesTheStoreAndItsLockFilesOnlyBeforeItStores() throws Exception {
    Path lock = site.resolve(STORE).resolve(".fetch.lock");
    try (StoreLocks.Fetch fetch = StoreLocks.fetch(site)) {
      assertEquals(List.of(), entries(site));

      fetch.beforeStore();
      assertEquals(LOCKS, entries(site.resolve(STORE)));
      assertTrue(LockHolder.held(lock), "the fetch holds its lock");

      // A second store of the same fetch keeps the one hold.
      fetch.beforeStore();
    }

    assertFalse(LockHolder.held(lock), "the fetch released its lock");
  }

  // A store a group shares can hold lock files that another member may read but not write, and a
  // shared lock needs only reading.
  @Test
  void aPlanAndAFetchTakeTheirLocksOnLockFilesTheyMayOnlyRead() throws Exception {
    assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
    Path store = makeLocks();
    for (String lock : LOCKS) {
      Files.setPosixFilePermissions(
          store.resolve(lock), PosixFilePermissions.fromString("r--r--r--"));
    }
    // A process that may write whatever the mode says shows nothing here.
    assumeFalse(Files.isWritable(store.resolve(".plan.lock")));

    try (StoreLocks.Hold _ = StoreLocks.plan(site);
        StoreLocks.Fetch _ = StoreLocks.fetch(site)) {
      // The probe of another process takes an exclusive lock, which needs writing.
      for (String lock : LOCKS) {
        Files.setPosixFilePermissions(
            store.resolve(lock), PosixFilePermissions.fromString("rw-r--r--"));
      }
      assertTrue(LockHolder.held(store.resolve(".plan.lock")), "the plan holds its lock");
      assertTrue(LockHolder.held(store.resolve(".fetch.lock")), "the fetch holds its lock");
    }
  }

  // The JVM cannot set the umask, so each lock file's mode is compared with that of a file created
  // plainly beside it, which the umask decides.
  @Test
  void aLockFileHasTheModeOfAFileCreatedPlainlyInTheStore() throws Exception {
    assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
    try (StoreLocks.Fetch fetch = StoreLocks.fetch(site)) {
      fetch.beforeStore();
    }

    Path plain = Files.createFile(site.resolve(STORE).resolve("plain"));
    // Under an owner-only umask a plain file looks like a temporary one and shows nothing.
    assumeFalse(
        Files.getPosixFilePermissions(plain).equals(PosixFilePermissions.fromString("rw-------")));
    for (String lock : LOCKS) {
      assertEquals(
          Files.getPosixFilePermissions(plain),
          Files.getPosixFilePermissions(site.resolve(STORE).resolve(lock)),
          lock);
    }
  }

  @Test
  void theHoldsOfOneProcessShareOneLockUntilTheLastEnds() throws Exception {
    Path plan = makeLocks().resolve(".plan.lock");

    StoreLocks.Hold first = StoreLocks.plan(site);
    try (StoreLocks.Hold _ = StoreLocks.plan(site)) {
      assertTrue(LockHolder.held(plan), "two holds");
      first.close();
      assertTrue(LockHolder.held(plan), "one hold left");
    }

    assertFalse(LockHolder.held(plan), "no hold left");
    first.close();
    assertFalse(LockHolder.held(plan), "a hold ended twice");
  }

  // A long-lived process plans again and again: a hold taken after every earlier hold of the file
  // has ended takes the lock anew.
  @Test
  void aHoldTakenAfterTheLastHoldEndedTakesTheLockAgain() throws Exception {
    Path plan = makeLocks().resolve(".plan.lock");

    try (StoreLocks.Hold _ = StoreLocks.plan(site)) {
      assertTrue(LockHolder.held(plan), "the first hold");
    }
    assertFalse(LockHolder.held(plan), "between the holds");

    try (StoreLocks.Hold _ = StoreLocks.plan(site)) {
      assertTrue(LockHolder.held(plan), "the second hold");
    }
    assertFalse(LockHolder.held(plan), "after the holds");
  }

  @Test
  void aPlanWaitsWhileAnotherProcessHoldsTheLockExclusivelyAndTakesItOnceReleased()
      throws Exception {
    Path plan = makeLocks().resolve(".plan.lock");

    try (var holder = LockHolder.exclusive(plan)) {
      CompletableFuture<Void> taken = CompletableFuture.runAsync(this::holdPlanOnce);
      assertThrows(TimeoutException.class, () -> taken.get(500, TimeUnit.MILLISECONDS));

      holder.release();
      taken.get(30, TimeUnit.SECONDS);
    }
  }

  @Test
  void aPlanTakesItsSharedLockBesideAnotherProcessesSharedLock() throws Exception {
    Path plan = makeLocks().resolve(".plan.lock");

    try (var _ = LockHolder.shared(plan)) {
      CompletableFuture.runAsync(this::holdPlanOnce).get(30, TimeUnit.SECONDS);
    }
  }

  @Test
  @Timeout(15)
  void readersAndWritersUseTheSameOperatingSystemLock() throws Exception {
    Path file = site.resolve(".ae/.publish.lock");
    try (StoreLocks.Publication _ = StoreLocks.publish(site)) {
      assertTrue(LockHolder.exclusivelyHeld(file), "a publisher holds an exclusive OS lock");
    }
    Object key = Files.readAttributes(file, BasicFileAttributes.class).fileKey();

    try (var other = LockHolder.shared(file);
        StoreLocks.Publication _ = StoreLocks.readPublication(site)) {
      other.release();
      assertTrue(LockHolder.held(file), "the local reader still holds a shared OS lock");
      assertFalse(LockHolder.exclusivelyHeld(file));
    }
    assertFalse(LockHolder.held(file));
    assertEquals(key, Files.readAttributes(file, BasicFileAttributes.class).fileKey());
  }

  private void holdPlanOnce() {
    try (StoreLocks.Hold _ = StoreLocks.plan(site)) {
      assertTrue(Files.exists(site.resolve(STORE).resolve(".plan.lock")));
    } catch (EngineIoException e) {
      throw new AssertionError(e);
    }
  }

  private Path makeLocks() throws IOException {
    Path store = Files.createDirectories(site.resolve(STORE));
    for (String lock : LOCKS) {
      Files.write(store.resolve(lock), new byte[0]);
    }
    return store;
  }

  private static List<String> entries(Path directory) throws IOException {
    try (Stream<Path> listed = Files.list(directory)) {
      return listed.map(entry -> entry.getFileName().toString()).sorted().toList();
    }
  }
}
