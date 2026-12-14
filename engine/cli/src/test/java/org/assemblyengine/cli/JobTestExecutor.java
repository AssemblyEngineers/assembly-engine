package org.assemblyengine.cli;

import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/// Preserves the worker's serial execution and makes failures from execute visible to the test.
final class JobTestExecutor extends ThreadPoolExecutor {
  private static final int WORKER_COUNT = 1;
  private static final int TIMEOUT_SECONDS = 30;
  private final Queue<FutureTask<Void>> dispatched = new ConcurrentLinkedQueue<>();

  JobTestExecutor() {
    super(WORKER_COUNT, WORKER_COUNT, 0, TimeUnit.SECONDS, new LinkedBlockingQueue<>());
  }

  @Override
  public void execute(Runnable command) {
    var task = new FutureTask<Void>(command, null);
    dispatched.add(task);
    try {
      super.execute(task);
    } catch (RejectedExecutionException rejected) {
      dispatched.remove(task);
      throw rejected;
    }
  }

  boolean isIdle() {
    return dispatched.stream().allMatch(FutureTask::isDone);
  }

  /// The test client stops dispatching requests before waiting for their worker tasks.
  void awaitIdle() throws InterruptedException, ExecutionException, TimeoutException {
    FutureTask<Void> task;
    while ((task = dispatched.peek()) != null) {
      try {
        task.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
      } catch (ExecutionException failure) {
        dispatched.remove();
        throw failure;
      }
      dispatched.remove();
    }
  }

  @Override
  public void close() {
    shutdownNow();
    super.close();
  }
}
