package org.assemblyengine.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.assemblyengine.engine.editor.EditorResult;
import org.junit.jupiter.api.Test;

/// Tests that superseded compiles cannot publish after a newer result, and that only a published
/// result is delivered, after its publication and outside the scheduler's monitor.
class CompileSchedulerTest {
  @Test
  void ignoresAnOldWorkerEvenWhenItIgnoresInterruption() throws Exception {
    var timer = Executors.newSingleThreadScheduledExecutor();
    var workers = Executors.newFixedThreadPool(2);
    var published = new CopyOnWriteArrayList<CompileScheduler.CompileResult>();
    var started = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var finished = new CountDownLatch(1);
    var oldResult = result("old");
    var newResult = result("new");
    try (var scheduler = new CompileScheduler(timer, workers, 0, published::add, () -> {})) {
      var old =
          scheduler.schedule(() -> {
            started.countDown();
            try {
              while (release.getCount() != 0) {
                try {
                  release.await();
                } catch (InterruptedException ignored) {
                  // The worker deliberately ignores cancellation to exercise supersession.
                }
              }
              return oldResult;
            } finally {
              finished.countDown();
            }
          });
      assertTrue(started.await(5, TimeUnit.SECONDS));

      var current = scheduler.schedule(() -> newResult);
      assertEquals(newResult, current.get(5, TimeUnit.SECONDS));
      release.countDown();
      assertTrue(finished.await(5, TimeUnit.SECONDS));

      assertTrue(old.isCancelled());
      assertEquals(List.of(newResult), published);
    } finally {
      release.countDown();
      timer.shutdownNow();
      workers.shutdownNow();
      assertTrue(timer.awaitTermination(5, TimeUnit.SECONDS));
      assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS));
    }
  }

  @Test
  void deliversOnlyAPublishedResultAfterReleasingTheMonitor() throws Exception {
    var timer = Executors.newSingleThreadScheduledExecutor();
    var workers = Executors.newFixedThreadPool(2);
    var events = new CopyOnWriteArrayList<String>();
    var scheduler = new AtomicReference<CompileScheduler>();
    var started = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var finished = new CountDownLatch(1);
    var delivered = new CountDownLatch(1);
    try (var compiles =
        new CompileScheduler(
            timer,
            workers,
            0,
            result ->
                events.add(
                    "publish "
                        + result.versions().keySet()
                        + " locked "
                        + Thread.holdsLock(scheduler.get())),
            () -> {
              events.add("deliver locked " + Thread.holdsLock(scheduler.get()));
              delivered.countDown();
            })) {
      scheduler.set(compiles);
      var old =
          compiles.schedule(() -> {
            started.countDown();
            try {
              while (release.getCount() != 0) {
                try {
                  release.await();
                } catch (InterruptedException ignored) {
                  // The worker deliberately ignores cancellation, so it finishes superseded.
                }
              }
              return result("old");
            } finally {
              finished.countDown();
            }
          });
      assertTrue(started.await(5, TimeUnit.SECONDS));

      compiles.schedule(() -> result("new")).get(5, TimeUnit.SECONDS);
      assertTrue(delivered.await(5, TimeUnit.SECONDS));
      release.countDown();
      assertTrue(finished.await(5, TimeUnit.SECONDS));

      assertTrue(old.isCancelled());
      assertEquals(List.of("publish [new] locked true", "deliver locked false"), events);
    } finally {
      release.countDown();
      timer.shutdownNow();
      workers.shutdownNow();
      assertTrue(timer.awaitTermination(5, TimeUnit.SECONDS));
      assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS));
    }
  }

  @Test
  void aWaiterThatGivesUpLeavesItsCompileRunning() throws Exception {
    var timer = Executors.newSingleThreadScheduledExecutor();
    var workers = Executors.newSingleThreadExecutor();
    var started = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var published = new CopyOnWriteArrayList<CompileScheduler.CompileResult>();
    var current = result("current");
    try (var scheduler = new CompileScheduler(timer, workers, 0, published::add, () -> {})) {
      var compile =
          scheduler.schedule(() -> {
            started.countDown();
            assertTrue(release.await(5, TimeUnit.SECONDS));
            return current;
          });
      var waiter = compile.thenApply(result -> result);
      assertTrue(started.await(5, TimeUnit.SECONDS));

      assertTrue(waiter.cancel(false));
      assertFalse(compile.isDone());
      release.countDown();

      assertEquals(current, compile.get(5, TimeUnit.SECONDS));
      assertEquals(List.of(current), published);
    } finally {
      release.countDown();
      timer.shutdownNow();
      workers.shutdownNow();
      assertTrue(timer.awaitTermination(5, TimeUnit.SECONDS));
      assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS));
    }
  }

  @Test
  void reportsPublicationFailuresToWaiters() throws Exception {
    var timer = Executors.newSingleThreadScheduledExecutor();
    var workers = Executors.newSingleThreadExecutor();
    try (var scheduler =
        new CompileScheduler(
            timer,
            workers,
            0,
            _ -> {
              throw new IllegalStateException("publication failed");
            },
            () -> {})) {
      var completion = scheduler.schedule(() -> result("source"));

      var failure =
          assertThrows(ExecutionException.class, () -> completion.get(5, TimeUnit.SECONDS));
      assertEquals("publication failed", failure.getCause().getMessage());
    } finally {
      timer.shutdownNow();
      workers.shutdownNow();
      assertTrue(timer.awaitTermination(5, TimeUnit.SECONDS));
      assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS));
    }
  }

  /// A result with one empty source at the path, open at version 1.
  private static CompileScheduler.CompileResult result(String path) {
    var result =
        new EditorResult(
            List.of(),
            Map.of(path, new EditorResult.Source(new byte[0])),
            List.of(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            new EditorResult.Status(
                new EditorResult.Stored.Unselected(),
                new EditorResult.Stored.Unselected(),
                List.of()));
    return new CompileScheduler.CompileResult(result, Map.of(path, 1), 0);
  }
}
