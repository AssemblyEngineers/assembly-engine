package org.assemblyengine.engine.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.lang.reflect.Field;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/// Pins the locks of a prune: the three exclusive locks it takes in order and without waiting, the
/// finding for the first it cannot take, a prune that leaves nothing held when it is refused, the
/// files it makes, and a process that already holds a lock file, which a prune never opens a second
/// channel on. Whether a lock is held is asked of another process, as the next prune would see it.
/// A part of the store that a broken prune leaves held makes a later part wait for it, so a test
/// that waits is ended after a minute and fails.
@Timeout(value = 60, unit = TimeUnit.SECONDS)
class StoreLocksPruneTest {
  private static final String STORE = ".ae/snapshots";
  private static final List<String> LOCKS = List.of(".fetch.lock", ".plan.lock", ".prune.lock");

  @TempDir Path site;

  @Test
  void aPruneMakesTheStoreAndItsLockFilesAndHoldsAllThreeUntilClosed() throws Exception {
    try (StoreLocks.Prune _ = taken(StoreLocks.prune(site))) {
      assertEquals(LOCKS, entries(site.resolve(STORE)));
      for (String lock : LOCKS) {
        assertTrue(LockHolder.held(site.resolve(STORE).resolve(lock)), lock + " is held");
      }
    }

    for (String lock : LOCKS) {
      assertFalse(LockHolder.held(site.resolve(STORE).resolve(lock)), lock + " is released");
    }
    assertEquals(LOCKS, entries(site.resolve(STORE)));
  }

  @Test
  void aPruneOpensTheLockFilesTheStoreHoldsInPlaceAndMakesOnlyThoseItLacks() throws Exception {
    Path store = Files.createDirectories(site.resolve(STORE));
    Path fetch = Files.writeString(store.resolve(".fetch.lock"), "kept");
    Object before = Files.readAttributes(fetch, BasicFileAttributes.class).fileKey();

    try (StoreLocks.Prune _ = taken(StoreLocks.prune(site))) {
      assertEquals(LOCKS, entries(store));
    }

    assertEquals("kept", Files.readString(fetch));
    assertEquals(before, Files.readAttributes(fetch, BasicFileAttributes.class).fileKey());
  }

  @Test
  void aLockAnotherProcessHoldsRefusesWithTheCommandThatHoldsIt() throws Exception {
    Path store = makeLocks();

    try (var holders = new Holders()) {
      holders.exclusive(store.resolve(".prune.lock"));
      assertBusy(StoreLocks.prune(site), Cause.PRUNE_RUNNING, "ae prune snapshots", ".prune.lock");
    }
    try (var holders = new Holders()) {
      holders.shared(store.resolve(".fetch.lock"));
      assertBusy(StoreLocks.prune(site), Cause.FETCH_RUNNING, "ae fetch snapshot", ".fetch.lock");
    }
    try (var holders = new Holders()) {
      holders.shared(store.resolve(".plan.lock"));
      assertBusy(StoreLocks.prune(site), Cause.PLAN_RUNNING, "ae plan", ".plan.lock");
    }
  }

  @Test
  void theFirstLockInTheOrderOfPruneFetchPlanThatIsHeldNamesTheFinding() throws Exception {
    Path store = makeLocks();

    try (var holders = new Holders()) {
      holders.exclusive(store.resolve(".prune.lock"));
      holders.shared(store.resolve(".fetch.lock"));
      holders.shared(store.resolve(".plan.lock"));
      assertBusy(StoreLocks.prune(site), Cause.PRUNE_RUNNING, "ae prune snapshots", ".prune.lock");
    }
    try (var holders = new Holders()) {
      holders.shared(store.resolve(".fetch.lock"));
      holders.shared(store.resolve(".plan.lock"));
      assertBusy(StoreLocks.prune(site), Cause.FETCH_RUNNING, "ae fetch snapshot", ".fetch.lock");
    }
  }

  // A prune that took the first lock and met a held one must give the first back, or the next prune
  // would find a prune running that is not there.
  @Test
  void aRefusedPruneHoldsNoLock() throws Exception {
    Path store = makeLocks();

    try (var holders = new Holders()) {
      holders.shared(store.resolve(".plan.lock"));
      assertBusy(StoreLocks.prune(site), Cause.PLAN_RUNNING, "ae plan", ".plan.lock");
      assertFalse(LockHolder.held(store.resolve(".prune.lock")), "the prune lock");
      assertFalse(LockHolder.held(store.resolve(".fetch.lock")), "the fetch lock");
    }
    try (var holders = new Holders()) {
      holders.shared(store.resolve(".fetch.lock"));
      assertBusy(StoreLocks.prune(site), Cause.FETCH_RUNNING, "ae fetch snapshot", ".fetch.lock");
      assertFalse(LockHolder.held(store.resolve(".prune.lock")), "the prune lock");
    }

    try (StoreLocks.Prune _ = taken(StoreLocks.prune(site))) {
      assertTrue(LockHolder.held(store.resolve(".plan.lock")));
    }
  }

  // Closing a second channel on a file this process holds can drop its lock, so a prune that meets
  // a shared hold of its own process must not open the file at all.
  @Test
  void aSharedHoldOfThisProcessIsHeldAndKeepsItsLock() throws Exception {
    Path store = makeLocks();

    try (StoreLocks.Hold _ = StoreLocks.plan(site)) {
      assertBusy(StoreLocks.prune(site), Cause.PLAN_RUNNING, "ae plan", ".plan.lock");
      assertTrue(LockHolder.held(store.resolve(".plan.lock")), "the plan still holds its lock");
    }
    try (StoreLocks.Fetch _ = StoreLocks.fetch(site)) {
      assertBusy(StoreLocks.prune(site), Cause.FETCH_RUNNING, "ae fetch snapshot", ".fetch.lock");
      assertTrue(LockHolder.held(store.resolve(".fetch.lock")), "the fetch still holds its lock");
    }

    assertFalse(LockHolder.held(store.resolve(".plan.lock")), "the plan released its lock");
  }

  @Test
  void aPruneOfThisProcessIsHeldForAnotherAndKeepsItsLocks() throws Exception {
    Path store = makeLocks();

    try (StoreLocks.Prune _ = taken(StoreLocks.prune(site))) {
      assertBusy(StoreLocks.prune(site), Cause.PRUNE_RUNNING, "ae prune snapshots", ".prune.lock");
      for (String lock : LOCKS) {
        assertTrue(LockHolder.held(store.resolve(lock)), lock + " is still held");
      }
    }

    try (StoreLocks.Prune _ = taken(StoreLocks.prune(site))) {
      assertTrue(LockHolder.held(store.resolve(".prune.lock")), "a prune after the first ended");
    }
  }

  @Test
  void aPlanOfThisProcessWaitsWhileItsPruneHoldsTheLockAndTakesItOnceClosed() throws Exception {
    Path store = makeLocks();

    StoreLocks.Prune prune = taken(StoreLocks.prune(site));
    try {
      CompletableFuture<Void> taken = CompletableFuture.runAsync(this::holdPlanOnce);
      assertThrows(TimeoutException.class, () -> taken.get(500, TimeUnit.MILLISECONDS));
      assertTrue(LockHolder.held(store.resolve(".plan.lock")), "the prune keeps its lock");

      prune.close();
      taken.get(30, TimeUnit.SECONDS);
    } finally {
      prune.close();
    }
  }

  @Test
  void aFetchOfThisProcessWaitsWhileItsPruneHoldsTheLockAndTakesItOnceClosed() throws Exception {
    makeLocks();

    StoreLocks.Prune prune = taken(StoreLocks.prune(site));
    try {
      CompletableFuture<Void> taken = CompletableFuture.runAsync(this::holdFetchOnce);
      assertThrows(TimeoutException.class, () -> taken.get(500, TimeUnit.MILLISECONDS));

      prune.close();
      taken.get(30, TimeUnit.SECONDS);
    } finally {
      prune.close();
    }
  }

  // An exclusive lock needs a channel open for writing, which a lock file the process may only read
  // does not give.
  @Test
  void aPruneNeedsLockFilesItMayWrite() throws Exception {
    assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
    Path store = makeLocks();
    for (String lock : LOCKS) {
      Files.setPosixFilePermissions(
          store.resolve(lock), PosixFilePermissions.fromString("r--r--r--"));
    }
    // A process that may write whatever the mode says shows nothing here.
    assumeFalse(Files.isWritable(store.resolve(".prune.lock")));

    assertThrows(EngineIoException.class, () -> StoreLocks.prune(site));
    for (String lock : LOCKS) {
      Files.setPosixFilePermissions(
          store.resolve(lock), PosixFilePermissions.fromString("rw-r--r--"));
      assertFalse(LockHolder.held(store.resolve(lock)), lock + " is held");
    }
  }

  // The plan lock alone is read-only, as `ae plan` leaves it when it creates that lock file alone
  // in a store a group shares: the prune lock and the fetch lock are taken and the plan lock fails,
  // and the two taken must be given back, or a later prune of the process finds one running.
  @Test
  void anIoFailureTakingALaterLockGivesBackTheEarlierOnes() throws Exception {
    assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
    Path store = makeLocks();
    Files.setPosixFilePermissions(
        store.resolve(".plan.lock"), PosixFilePermissions.fromString("r--r--r--"));
    assumeFalse(Files.isWritable(store.resolve(".plan.lock")));

    assertThrows(EngineIoException.class, () -> StoreLocks.prune(site));
    Files.setPosixFilePermissions(
        store.resolve(".plan.lock"), PosixFilePermissions.fromString("rw-r--r--"));

    assertFalse(LockHolder.held(store.resolve(".prune.lock")), "the prune lock");
    assertFalse(LockHolder.held(store.resolve(".fetch.lock")), "the fetch lock");
    try (StoreLocks.Prune _ = taken(StoreLocks.prune(site))) {
      assertTrue(LockHolder.held(store.resolve(".plan.lock")));
    }
  }

  @Test
  void anInterruptEndsTheWaitForAPruneAsAnIoFailureAndKeepsTheInterruptStatus() throws Exception {
    makeLocks();

    try (StoreLocks.Prune _ = taken(StoreLocks.prune(site))) {
      var waiting = new Waiting();
      waiting.untilItWaitsOrEnds();
      assertEquals(Thread.State.WAITING, waiting.thread.getState());

      waiting.thread.interrupt();
      waiting.thread.join(10_000);

      assertFalse(waiting.thread.isAlive(), "the wait ended");
      assertInstanceOf(EngineIoException.class, waiting.failure);
      assertInstanceOf(InterruptedIOException.class, waiting.failure.getCause());
      assertTrue(waiting.interrupted, "the interrupt status is kept");
    }
  }

  // A prune that was closed twice, as the pruner does, must not give back the locks of a prune that
  // took them after the first one ended.
  @Test
  void closingAPruneAgainLeavesTheLocksOfALaterPruneHeld() throws Exception {
    makeLocks();

    StoreLocks.Prune first = taken(StoreLocks.prune(site));
    first.close();
    StoreLocks.Prune second = taken(StoreLocks.prune(site));
    try {
      first.close();
      var waiting = new Waiting();
      waiting.untilItWaitsOrEnds();
      assertEquals(Thread.State.WAITING, waiting.thread.getState());
    } finally {
      second.close();
    }
  }

  // A thread that waits on a monitor may wake with no one having notified it, and another prune of
  // the process may take the locks between a notification and the wake. Either way the wait goes on
  // while a prune holds the lock.
  @Test
  void aWakeWhileThePruneStillHoldsTheLockDoesNotEndTheWait() throws Exception {
    makeLocks();
    Field field = StoreLocks.class.getDeclaredField("SHARED");
    field.setAccessible(true);
    Object monitor = field.get(null);

    StoreLocks.Prune prune = taken(StoreLocks.prune(site));
    try {
      var waiting = new Waiting();
      waiting.untilItWaitsOrEnds();
      synchronized (monitor) {
        monitor.notifyAll();
      }
      waiting.thread.join(500);

      assertTrue(waiting.thread.isAlive(), "still waiting: " + waiting.failure);
    } finally {
      prune.close();
    }
  }

  /// A plan of this process that asks for its lock on a thread of its own, so that a test can see
  /// whether it waits and how its wait ends.
  private final class Waiting {
    final Thread thread = new Thread(this::run);
    volatile Throwable failure;
    volatile boolean interrupted;

    Waiting() {
      thread.start();
    }

    private void run() {
      try (StoreLocks.Hold _ = StoreLocks.plan(site)) {
        assertTrue(Files.exists(site.resolve(STORE).resolve(".plan.lock")));
      } catch (EngineIoException e) {
        failure = e;
        interrupted = Thread.currentThread().isInterrupted();
      } catch (RuntimeException e) {
        failure = e;
      }
    }

    void untilItWaitsOrEnds() throws InterruptedException {
      while (thread.getState() != Thread.State.WAITING
          && thread.getState() != Thread.State.TERMINATED) {
        Thread.sleep(10);
      }
    }
  }

  /// Processes that hold locks, each ended and waited for when this is closed, so that the next
  /// part of a test does not meet a lock of a process that is still dying.
  private static final class Holders implements AutoCloseable {
    private final List<LockHolder> holders = new ArrayList<>();

    void shared(Path file) throws IOException {
      holders.add(LockHolder.shared(file));
    }

    void exclusive(Path file) throws IOException {
      holders.add(LockHolder.exclusive(file));
    }

    @Override
    public void close() throws IOException {
      try {
        for (LockHolder holder : holders) {
          holder.release();
          holder.close();
        }
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new InterruptedIOException(e.getMessage());
      }
    }
  }

  private void holdPlanOnce() {
    try (StoreLocks.Hold _ = StoreLocks.plan(site)) {
      assertTrue(Files.exists(site.resolve(STORE).resolve(".plan.lock")));
    } catch (EngineIoException e) {
      throw new AssertionError(e);
    }
  }

  private void holdFetchOnce() {
    try (StoreLocks.Fetch _ = StoreLocks.fetch(site)) {
      assertTrue(Files.exists(site.resolve(STORE).resolve(".fetch.lock")));
    } catch (EngineIoException e) {
      throw new AssertionError(e);
    }
  }

  private static StoreLocks.Prune taken(Outcome<StoreLocks.Prune> outcome) {
    assertInstanceOf(Outcome.Done.class, outcome);
    return ((Outcome.Done<StoreLocks.Prune>) outcome).value();
  }

  /// Checks that the outcome is the refusal of `AE8023` for the lock file, naming the command that
  /// holds it, and that it is the only finding.
  private static void assertBusy(
      Outcome<StoreLocks.Prune> outcome, Cause cause, String command, String lockFile) {
    assertInstanceOf(Outcome.Refused.class, outcome);
    var refused = (Outcome.Refused<StoreLocks.Prune>) outcome;
    assertEquals(1, refused.findings().size());

    Finding finding = refused.findings().getFirst();
    assertEquals(Code.ENVIRONMENT_BUSY, finding.code());
    assertEquals(cause, finding.cause());
    assertEquals(command, ((Finding.Named) finding).name());
    assertEquals(new Place.WholeFile(STORE + "/" + lockFile), finding.place());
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
