package org.assemblyengine.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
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

  @Test
  void raisesAnErrorOfACompileThatNothingWaitsOn() throws Exception {
    var error = new StackOverflowError("in a compile");

    assertEquals(
        List.of(error),
        raisedWhileScheduling(
            _ -> {},
            () -> {
              throw error;
            }));
  }

  @Test
  void raisesAnyOtherErrorOfTheCurrentCompile() throws Exception {
    var error = new AssertionError("in a compile");

    assertEquals(
        List.of(error),
        raisedWhileScheduling(
            _ -> {},
            () -> {
              throw error;
            }));
  }

  @Test
  void dropsAnyOtherErrorOfASupersededCompile() throws Exception {
    var timer = Executors.newSingleThreadScheduledExecutor();
    // One worker, so the second compile runs only once the first has thrown and been dealt with.
    var workers = Executors.newSingleThreadExecutor();
    var started = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    try (var raised = new Raised();
        var scheduler = new CompileScheduler(timer, workers, 0, _ -> {}, () -> {})) {
      var old =
          scheduler.schedule(() -> {
            started.countDown();
            while (release.getCount() != 0) {
              try {
                release.await();
              } catch (InterruptedException ignored) {
                // The worker ignores cancellation, so it fails after it was superseded.
              }
            }
            throw new AssertionError("in an old compile");
          });
      assertTrue(started.await(5, TimeUnit.SECONDS));

      var current = scheduler.schedule(() -> result("new"));
      release.countDown();
      current.get(5, TimeUnit.SECONDS);

      assertTrue(old.isCancelled());
      assertEquals(List.of(), List.copyOf(raised.errors));
    } finally {
      release.countDown();
      timer.shutdownNow();
      workers.shutdownNow();
      assertTrue(timer.awaitTermination(5, TimeUnit.SECONDS));
      assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS));
    }
  }

  @Test
  void raisesAnErrorOfPublication() throws Exception {
    var error = new OutOfMemoryError("in publication");
    Consumer<CompileScheduler.CompileResult> publish =
        _ -> {
          throw error;
        };

    assertEquals(List.of(error), raisedWhileScheduling(publish, () -> result("source")));
  }

  @Test
  void raisesAnErrorOfASupersededCompile() throws Exception {
    var error = new OutOfMemoryError("in an old compile");
    var timer = Executors.newSingleThreadScheduledExecutor();
    var workers = Executors.newFixedThreadPool(2);
    var started = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    try (var raised = new Raised();
        var scheduler = new CompileScheduler(timer, workers, 0, _ -> {}, () -> {})) {
      var old =
          scheduler.schedule(() -> {
            started.countDown();
            while (release.getCount() != 0) {
              try {
                release.await();
              } catch (InterruptedException ignored) {
                // The worker ignores cancellation, so it fails after it was superseded.
              }
            }
            throw error;
          });
      assertTrue(started.await(5, TimeUnit.SECONDS));

      scheduler.schedule(() -> result("new")).get(5, TimeUnit.SECONDS);
      release.countDown();

      assertEquals(error, raised.next());
      assertTrue(old.isCancelled());
    } finally {
      release.countDown();
      timer.shutdownNow();
      workers.shutdownNow();
      assertTrue(timer.awaitTermination(5, TimeUnit.SECONDS));
      assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS));
    }
  }

  @Test
  void raisesAnErrorInStartingACompile() throws Exception {
    var error = new OutOfMemoryError("unable to create native thread");
    var timer = Executors.newSingleThreadScheduledExecutor();
    var workers =
        new ThreadPoolExecutor(
            1,
            1,
            0,
            TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(),
            _ -> {
              throw error;
            });
    try (var raised = new Raised();
        var scheduler = new CompileScheduler(timer, workers, 0, _ -> {}, () -> {})) {
      var never = scheduler.schedule(() -> result("never"));

      assertEquals(error, raised.next());
      assertFalse(never.isDone());
    } finally {
      timer.shutdownNow();
      workers.shutdownNow();
      assertTrue(timer.awaitTermination(5, TimeUnit.SECONDS));
    }
  }

  /// What reaches the uncaught exception handler while one compile runs and is published.
  private static List<Throwable> raisedWhileScheduling(
      Consumer<CompileScheduler.CompileResult> publish,
      Callable<CompileScheduler.CompileResult> compile)
      throws Exception {
    var timer = Executors.newSingleThreadScheduledExecutor();
    var workers = Executors.newSingleThreadExecutor();
    try (var raised = new Raised();
        var scheduler = new CompileScheduler(timer, workers, 0, publish, () -> {})) {
      var completion = scheduler.schedule(compile);
      assertThrows(ExecutionException.class, () -> completion.get(5, TimeUnit.SECONDS));
      return List.copyOf(raised.errors);
    } finally {
      timer.shutdownNow();
      workers.shutdownNow();
      assertTrue(timer.awaitTermination(5, TimeUnit.SECONDS));
      assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS));
    }
  }

  /// Stands in for the handler that ends a session's process, keeping what is raised to it.
  private static final class Raised implements AutoCloseable {
    private final Thread.UncaughtExceptionHandler before =
        Thread.getDefaultUncaughtExceptionHandler();
    private final BlockingQueue<Throwable> errors = new LinkedBlockingQueue<>();

    private Raised() {
      Thread.setDefaultUncaughtExceptionHandler((_, thrown) -> errors.add(thrown));
    }

    private Throwable next() throws InterruptedException {
      return errors.poll(5, TimeUnit.SECONDS);
    }

    @Override
    public void close() {
      Thread.setDefaultUncaughtExceptionHandler(before);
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
